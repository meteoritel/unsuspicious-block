package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.TableDetailData;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 回显详情请求身份，正文沿用目录摘要所覆盖的规范字节。 */
public record SyncTableDetailPayload(long ticket, long generation, ResourceLocation table, String hash,
                                     byte[] body) implements CustomPacketPayload {
    public static final Type<SyncTableDetailPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_table_detail_v1"));
    // 为单包头部、频道与原版载荷上限预留空间。
    public static final int MAX_BODY_BYTES = 1_000_000;
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncTableDetailPayload> STREAM_CODEC =
            StreamCodec.of((buf, value) -> {
                buf.writeVarLong(value.ticket());
                buf.writeVarLong(value.generation());
                buf.writeResourceLocation(value.table());
                CatalogStreamCodec.writeDigest(buf, value.hash());
                buf.writeByteArray(value.body());
            }, buf -> new SyncTableDetailPayload(buf.readVarLong(), buf.readVarLong(), buf.readResourceLocation(),
                    CatalogStreamCodec.readDigest(buf), buf.readByteArray(MAX_BODY_BYTES)));

    /** 供双方用同一个版本化路由注册详情应答。 */
    @Override
    public @NotNull Type<SyncTableDetailPayload> type() {
        return TYPE;
    }

    /** 在提交详情前校验内容摘要、解码边界及表身份。 */
    public TableDetailData decodeDetail(RegistryAccess registries) {
        if (!hash.equals(CatalogIdentity.digest(body, 0))) throw new DecoderException("Table detail digest mismatch");
        var buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(body), registries);
        try {
            var detail = CatalogStreamCodec.readDetail(buf);
            if (buf.isReadable() || !detail.definition().id().equals(table)) throw new DecoderException("Invalid table detail body");
            return detail;
        } finally {
            buf.release();
        }
    }
}
