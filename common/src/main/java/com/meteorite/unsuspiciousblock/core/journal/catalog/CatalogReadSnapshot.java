package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalTransferOutbox;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression.SizeLimitException;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalCatalogData;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.jetbrains.annotations.Nullable;

import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 每版目录只冻结一次可交付的线路字节，发送队列共享该快照。 */
public final class CatalogReadSnapshot {
    private final CatalogIdentity identity;
    private final byte @Nullable [] wire;

    private CatalogReadSnapshot(CatalogIdentity identity, byte @Nullable [] wire) {
        this.identity = identity;
        this.wire = wire;
    }

    /** 用同一身份关联公告、发送与内容校验。 */
    public CatalogIdentity identity() { return identity; }

    int wireBytes() {
        return wire == null ? 0 : wire.length;
    }

    static CatalogReadSnapshot freeze(long generation, CatalogIndexData index, RegistryAccess registries) {
        long revision = 0;
        MessageDigest digest = sha256();
        try {
            var encoded = JournalWireCompression.encode(Kind.CATALOG.maxBytes(), output ->
                    JournalWireCompression.writeRegistry(new DigestOutputStream(output, digest), registries,
                            buffer -> JournalCatalogData.STREAM_CODEC.encode(buffer, index)));
            var identity = new CatalogIdentity(generation, revision, HexFormat.of().formatHex(digest.digest()));
            if (Constants.LOOT_PROFILE_ENABLED) {
                Constants.LOG.info("{}Frozen archaeology catalog: generation={} revision={} bytes={} body={} sha256={}",
                        Constants.LOG_TAG, generation, revision, encoded.bytes().length, encoded.originalBytes(), identity.hash());
            }
            return new CatalogReadSnapshot(identity, encoded.bytes());
        } catch (SizeLimitException exception) {
            Constants.LOG.warn("{}Catalog generation {} revision {} exceeds the encoding capacity of {} bytes",
                    Constants.LOG_TAG, generation, revision, Kind.CATALOG.maxBytes(), exception);
            return new CatalogReadSnapshot(new CatalogIdentity(generation, revision, "0".repeat(64)), null);
        }
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /** 同一连接的新请求替换在途目录，共享本版已冻结的字节。 */
    public void enqueue(JournalTransferOutbox outbox, long ticket) {
        outbox.clear();
        outbox.offer(Kind.CATALOG, identity.revision(), ticket, wire);
        if (Constants.LOOT_PROFILE_ENABLED) {
            Constants.LOG.info("{}Queued archaeology catalog: ticket={} generation={} revision={} bytes={}",
                    Constants.LOG_TAG, ticket, identity.generation(), identity.revision(), wireBytes());
        }
    }

    /** 分片正文由请求票据绑定公告，解压后与公告摘要核对。 */
    public static CatalogIndexData decode(byte[] bytes, CatalogIdentity expected, RegistryAccess registries,
                                            @Nullable Runnable digestVerified) {
        return decodeCanonical(JournalWireCompression.decode(bytes, Kind.CATALOG.maxBytes()), expected, registries,
                digestVerified);
    }

    /** 规范正文的读法独立于压缩封装，网络与本地缓存共用摘要校验。 */
    public static CatalogIndexData decodeCanonical(byte[] body, CatalogIdentity expected, RegistryAccess registries,
                                                    @Nullable Runnable digestVerified) {
        if (!expected.hash().equals(CatalogIdentity.digest(body, 0))) {
            throw new DecoderException("Archaeology catalog content digest mismatch");
        }
        if (digestVerified != null) {
            digestVerified.run();
        }
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(body), registries);
        try {
            var data = JournalCatalogData.STREAM_CODEC.decode(buffer);
            if (buffer.isReadable()) throw new DecoderException("Unexpected trailing bytes in the archaeology catalog");
            return data;
        } finally {
            buffer.release();
        }
    }
}
