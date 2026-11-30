package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 单输入缓存可用性答复，绑定查询序号、代次、表哈希与规范输入键。 */
public record SyncScenarioCachePayload(long requestId,
                                       long generation,
                                       ResourceLocation tableId,
                                       String tableHash,
                                       String inputKey,
                                       CacheOutcome outcome) implements CustomPacketPayload {
    /** 缓存查询的线路结果，顺序用于编码。 */
    public enum CacheOutcome { HIT, MISS, BUSY, STALE_HASH, REJECTED_INPUT }

    public static final Type<SyncScenarioCachePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_scenario_cache_v2"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncScenarioCachePayload> STREAM_CODEC =
            StreamCodec.of((buffer, payload) -> {
                buffer.writeVarLong(payload.requestId());
                buffer.writeVarLong(payload.generation());
                buffer.writeResourceLocation(payload.tableId());
                buffer.writeUtf(payload.tableHash());
                buffer.writeUtf(payload.inputKey());
                buffer.writeEnum(payload.outcome());
            }, buffer -> new SyncScenarioCachePayload(buffer.readVarLong(), buffer.readVarLong(),
                    buffer.readResourceLocation(), buffer.readUtf(), buffer.readUtf(),
                    buffer.readEnum(CacheOutcome.class)));

    @Override
    public @NotNull Type<SyncScenarioCachePayload> type() {
        return TYPE;
    }
}
