package com.meteorite.unsuspiciousblock.core.network.payload.c2s;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.ScenarioSelection;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 读取调用说明，打开当前页时一并受理其场景。 */
public record RequestLootInvocationPayload(long requestId, LootInvocationRef ref,
                                           @Nullable InitialScenario initialScenario) implements CustomPacketPayload {
    private static final int MAX_BYTES = 30 * 1024;
    public static final Type<RequestLootInvocationPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "request_loot_invocation_v3"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RequestLootInvocationPayload> STREAM_CODEC =
            StreamCodec.of(RequestLootInvocationPayload::write, RequestLootInvocationPayload::read);

    /** 缺省偏好时打开调用的默认场景。 */
    public record InitialScenario(@Nullable ScenarioSelection preference) {}

    /** 偏好超出上行预算时，先取签发说明，再由客户端修复选择。 */
    public static RequestLootInvocationPayload open(long requestId, LootInvocationRef ref,
                                                    @Nullable ScenarioSelection preference) {
        var request = new RequestLootInvocationPayload(requestId, ref, new InitialScenario(preference));
        if (preference == null) return request;
        if (preference.fitsCollectionLimits()) {
            var buffer = new FriendlyByteBuf(Unpooled.buffer(256, MAX_BYTES));
            try {
                write(buffer, request);
                return request;
            } catch (EncoderException | IndexOutOfBoundsException oversized) {
                // 旧存档的选择需先按当代签发范围裁剪。
            } finally {
                buffer.release();
            }
        }
        return new RequestLootInvocationPayload(requestId, ref, null);
    }

    private static void write(FriendlyByteBuf buffer, RequestLootInvocationPayload payload) {
        buffer.writeVarLong(payload.requestId());
        LootInvocationCodec.REFERENCE.encode(buffer, payload.ref());
        var initial = payload.initialScenario();
        buffer.writeBoolean(initial != null);
        if (initial == null) return;
        var preference = initial.preference();
        buffer.writeBoolean(preference != null);
        if (preference != null) preference.writeChoice(buffer);
    }

    private static RequestLootInvocationPayload read(RegistryFriendlyByteBuf buffer) {
        long requestId = buffer.readVarLong();
        var ref = LootInvocationCodec.REFERENCE.decode(buffer);
        InitialScenario initial = null;
        if (buffer.readBoolean()) {
            initial = new InitialScenario(buffer.readBoolean() ? ScenarioSelection.readChoice(buffer, ref) : null);
        }
        if (requestId < 1 || buffer.isReadable()) throw new DecoderException("Invalid loot invocation request");
        return new RequestLootInvocationPayload(requestId, ref, initial);
    }

    @Override
    public @NotNull Type<RequestLootInvocationPayload> type() {
        return TYPE;
    }
}
