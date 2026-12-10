package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 回显已签发调用、规范输入与票据的单次场景测量。 */
public record SyncScenarioResultPayload(long requestId, boolean simulation, LootInvocationRef ref,
                                        String inputKey,
                                        byte[] wire) implements CustomPacketPayload {
    /** 服务端推送同代观测增量使用的保留票据。 */
    public static final long OBSERVATION_UPDATE = 0L;
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int MAX_WIRE_BYTES = JournalWireCompression.maxWireBytes(MAX_BODY_BYTES);

    public static final Type<SyncScenarioResultPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_scenario_result_v15"));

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
        buf.writeByteArray(payload.wire());
    }

    private static SyncScenarioResultPayload decode(RegistryFriendlyByteBuf buf) {
        long requestId = buf.readVarLong();
        boolean simulation = buf.readBoolean();
        var ref = LootInvocationCodec.REFERENCE.decode(buf);
        String inputKey = buf.readUtf();
        byte[] wire = buf.readByteArray(MAX_WIRE_BYTES);
        if (requestId < OBSERVATION_UPDATE || simulation && requestId == OBSERVATION_UPDATE
                || inputKey.isEmpty() || wire.length == 0 || buf.isReadable()) {
            throw new DecoderException("Invalid archaeology scenario result");
        }
        return new SyncScenarioResultPayload(requestId, simulation, ref, inputKey, wire);
    }

    /** 在服务端使用连接注册表编码一次，供同可见范围的订阅者共享。 */
    public static byte[] encodeMeasurement(LootInvocationRef ref, ScenarioMeasurementDelta delta, RegistryAccess registries) {
        return JournalWireCompression.encode(MAX_BODY_BYTES, output ->
                JournalWireCompression.writeRegistry(output, registries,
                        buffer -> CatalogStreamCodec.writeDelta(buffer, delta, ref.address()))).bytes();
    }

    /** 票据有效后在客户端连接的注册表上下文中解码完整测量。 */
    public ScenarioMeasurementDelta decodeMeasurement(RegistryAccess registries) {
        byte[] content = JournalWireCompression.decode(wire, MAX_BODY_BYTES);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(content), registries);
        try {
            var delta = CatalogStreamCodec.readDelta(buffer);
            if (buffer.isReadable()) throw new DecoderException("Unexpected trailing bytes in archaeology scenario measurement");
            return delta;
        } finally {
            buffer.release();
        }
    }
}
