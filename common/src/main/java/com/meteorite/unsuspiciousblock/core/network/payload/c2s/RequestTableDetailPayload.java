package com.meteorite.unsuspiciousblock.core.network.payload.c2s;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogStreamCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 打开表时按索引公布的代次与详情摘要请求静态内容。 */
public record RequestTableDetailPayload(long ticket, long generation, ResourceLocation table, String hash) implements CustomPacketPayload {
    public static final Type<RequestTableDetailPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "request_table_detail_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RequestTableDetailPayload> STREAM_CODEC =
            StreamCodec.of((buf, value) -> {
                buf.writeVarLong(value.ticket());
                buf.writeVarLong(value.generation());
                buf.writeResourceLocation(value.table());
                CatalogStreamCodec.writeDigest(buf, value.hash());
            }, buf -> new RequestTableDetailPayload(buf.readVarLong(), buf.readVarLong(), buf.readResourceLocation(),
                    CatalogStreamCodec.readDigest(buf)));

    /** 供双方用同一个版本化路由注册请求。 */
    @Override
    public @NotNull Type<RequestTableDetailPayload> type() {
        return TYPE;
    }
}
