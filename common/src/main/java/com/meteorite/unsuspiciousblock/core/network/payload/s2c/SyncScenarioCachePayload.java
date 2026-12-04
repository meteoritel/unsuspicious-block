package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 回显调用引用和规范输入的缓存可用性答复。 */
public record SyncScenarioCachePayload(long requestId,
                                       LootInvocationRef ref,
                                       String inputKey,
                                       CacheOutcome outcome) implements CustomPacketPayload {
    /** 缓存查询的线路结果，顺序用于编码。 */
    public enum CacheOutcome { HIT, MISS, BUSY, STALE_HASH, REJECTED_INPUT }

    public static final Type<SyncScenarioCachePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_scenario_cache_v3"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncScenarioCachePayload> STREAM_CODEC =
            StreamCodec.of((buffer, payload) -> {
                buffer.writeVarLong(payload.requestId());
                LootInvocationCodec.REFERENCE.encode(buffer, payload.ref());
                buffer.writeUtf(payload.inputKey());
                buffer.writeEnum(payload.outcome());
            }, buffer -> new SyncScenarioCachePayload(buffer.readVarLong(), LootInvocationCodec.REFERENCE.decode(buffer),
                    buffer.readUtf(),
                    buffer.readEnum(CacheOutcome.class)));

    @Override
    public @NotNull Type<SyncScenarioCachePayload> type() {
        return TYPE;
    }
}
