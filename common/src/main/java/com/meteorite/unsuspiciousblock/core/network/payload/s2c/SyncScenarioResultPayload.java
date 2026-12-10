package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 回显已签发调用、规范输入与票据的单次场景测量。 */
public record SyncScenarioResultPayload(long requestId, boolean simulation, LootInvocationRef ref,
                                        String inputKey,
                                        ScenarioMeasurementDelta delta) implements CustomPacketPayload {
    /** 服务端推送同代观测增量使用的保留票据。 */
    public static final long OBSERVATION_UPDATE = 0L;


    public static final Type<SyncScenarioResultPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_scenario_result_v14"));

    @Override
    public @NotNull Type<SyncScenarioResultPayload> type() {
        return TYPE;
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncScenarioResultPayload> STREAM_CODEC =
            StreamCodec.of(SyncScenarioResultPayload::encode, SyncScenarioResultPayload::decode);

    private static void encode(RegistryFriendlyByteBuf buf, SyncScenarioResultPayload payload) {
        buf.writeVarLong(payload.requestId());
        buf.writeBoolean(payload.simulation());
        LootInvocationCodec.REFERENCE.encode(buf, payload.ref());
        buf.writeUtf(payload.inputKey());
        CatalogStreamCodec.writeDelta(buf, payload.delta(), payload.ref().address());
    }

    private static SyncScenarioResultPayload decode(RegistryFriendlyByteBuf buf) {
        long requestId = buf.readVarLong();
        boolean simulation = buf.readBoolean();
        var ref = LootInvocationCodec.REFERENCE.decode(buf);
        String inputKey = buf.readUtf();
        return new SyncScenarioResultPayload(requestId, simulation, ref, inputKey,
                CatalogStreamCodec.readDelta(buf));
    }
}
