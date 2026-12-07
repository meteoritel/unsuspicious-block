package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalTransferOutbox;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalCatalogData;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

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

    static CatalogReadSnapshot freeze(long generation, long revision, List<CatalogTableDto> tables,
                                       CatalogStructure structure, RegistryAccess registries,
                                       Map<ResourceLocation, List<ResourceLocation>> itemVariants) {
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(8192, Kind.CATALOG.maxBytes()), registries);
        try {
            JournalCatalogData.STREAM_CODEC.encode(buffer, new JournalCatalogData(tables, structure, itemVariants));
            byte[] body = new byte[buffer.readableBytes()];
            buffer.readBytes(body);
            CatalogIdentity identity = new CatalogIdentity(generation, revision, CatalogIdentity.digest(body, 0));
            buffer.clear();
            identity.write(buffer);
            if (body.length > buffer.maxWritableBytes()) {
                Constants.LOG.warn("{}Catalog generation {} revision {} is {} bytes; capacity is {} bytes",
                        Constants.LOG_TAG, generation, revision, body.length, buffer.maxWritableBytes());
                return new CatalogReadSnapshot(identity, null);
            }
            int identityBytes = buffer.writerIndex();
            buffer.writeBytes(body);
            byte[] wire = new byte[buffer.readableBytes()];
            buffer.readBytes(wire);
            Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                    .log("{}Frozen archaeology catalog: generation={} revision={} bytes={} identity={} body={} sha256={}",
                            Constants.LOG_TAG, generation, revision, wire.length, identityBytes, body.length, identity.hash());
            return new CatalogReadSnapshot(identity, wire);
        } catch (IndexOutOfBoundsException exception) {
            Constants.LOG.warn("{}Catalog generation {} revision {} exceeds the encoding capacity of {} bytes",
                    Constants.LOG_TAG, generation, revision, Kind.CATALOG.maxBytes(), exception);
            return new CatalogReadSnapshot(new CatalogIdentity(generation, revision, "0".repeat(64)), null);
        } finally {
            buffer.release();
        }
    }

    /** 同一连接的新请求替换在途目录，共享本版已冻结的字节。 */
    public void enqueue(JournalTransferOutbox outbox, long ticket) {
        outbox.clear();
        outbox.offer(Kind.CATALOG, identity.revision(), ticket, wire);
        Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                .log("{}Queued archaeology catalog: ticket={} generation={} revision={} bytes={}",
                        Constants.LOG_TAG, ticket, identity.generation(), identity.revision(), wireBytes());
    }

    /** 完整匹配公告身份和内容摘要后才解析目录。 */
    public static JournalCatalogData decode(byte[] bytes, CatalogIdentity expected, RegistryAccess registries,
                                            Runnable digestVerified) {
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), registries);
        try {
            CatalogIdentity actual = CatalogIdentity.read(buffer);
            if (!actual.equals(expected) || !actual.hash().equals(CatalogIdentity.digest(bytes, buffer.readerIndex()))) {
                throw new DecoderException("Archaeology catalog identity or content digest mismatch");
            }
            digestVerified.run();
            JournalCatalogData data = JournalCatalogData.STREAM_CODEC.decode(buffer);
            if (buffer.isReadable()) throw new DecoderException("Unexpected trailing bytes in the archaeology catalog");
            return data;
        } finally {
            buffer.release();
        }
    }
}
