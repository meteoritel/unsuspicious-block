package com.meteorite.unsuspiciousblock.core.network.payload.c2s;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** 获取当前目录签发的调用说明。 */
public record RequestLootInvocationPayload(long requestId, LootInvocationRef ref) implements CustomPacketPayload {
    public static final Type<RequestLootInvocationPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "request_loot_invocation"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RequestLootInvocationPayload> STREAM_CODEC =
            StreamCodec.of((buffer, payload) -> {
                buffer.writeVarLong(payload.requestId());
                LootInvocationCodec.REFERENCE.encode(buffer, payload.ref());
            }, buffer -> new RequestLootInvocationPayload(buffer.readVarLong(), LootInvocationCodec.REFERENCE.decode(buffer)));

    @Override
    public Type<RequestLootInvocationPayload> type() {
        return TYPE;
    }
}
