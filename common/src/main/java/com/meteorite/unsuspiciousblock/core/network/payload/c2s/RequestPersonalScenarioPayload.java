package com.meteorite.unsuspiciousblock.core.network.payload.c2s;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.network.payload.ScenarioSelection;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 个人场景只接受公开场景选择和服务端签发的修订号。 */
public record RequestPersonalScenarioPayload(Command command) implements CustomPacketPayload {
    public static final Type<RequestPersonalScenarioPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "request_personal_scenario_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RequestPersonalScenarioPayload> STREAM_CODEC =
            StreamCodec.of(RequestPersonalScenarioPayload::encode, RequestPersonalScenarioPayload::decode);

    private enum Kind { WATCH, CALCULATE, CLOSE }

    /** 订阅、测量与撤销独立编码。 */
    public sealed interface Command permits Watch, Calculate, Close {}

    /** 当前可见调用和已提交输入。 */
    public record Watch(long subscription, ScenarioSelection selection) implements Command {}

    /** 只请求连接当前修订的结果。 */
    public record Calculate(long requestId, long revision) implements Command {}

    /** 离开调用后停止追踪。 */
    public record Close(long subscription) implements Command {}

    private static void encode(RegistryFriendlyByteBuf buf, RequestPersonalScenarioPayload payload) {
        switch (payload.command()) {
            case Watch(var subscription, var selection) -> {
                buf.writeEnum(Kind.WATCH);
                buf.writeVarLong(subscription);
                ScenarioSelection.STREAM_CODEC.encode(buf, selection);
            }
            case Calculate(var request, var revision) -> {
                buf.writeEnum(Kind.CALCULATE);
                buf.writeVarLong(request);
                buf.writeVarLong(revision);
            }
            case Close(var subscription) -> {
                buf.writeEnum(Kind.CLOSE);
                buf.writeVarLong(subscription);
            }
        }
    }

    private static RequestPersonalScenarioPayload decode(RegistryFriendlyByteBuf buf) {
        Kind kind = buf.readEnum(Kind.class);
        long id = buf.readVarLong();
        if (id <= 0) {
            throw new DecoderException("Invalid personal scenario ticket");
        }
        return new RequestPersonalScenarioPayload(switch (kind) {
            case WATCH -> new Watch(id, ScenarioSelection.STREAM_CODEC.decode(buf));
            case CALCULATE -> new Calculate(id, buf.readVarLong());
            case CLOSE -> new Close(id);
        });
    }

    @Override
    public @NotNull Type<RequestPersonalScenarioPayload> type() {
        return TYPE;
    }
}
