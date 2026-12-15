package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement.Role;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/** 仅向订阅连接发送适用条目。空列表撤销旧修订，服务端求值语义与原始令牌不出站。 */
public record SyncPersonalScenarioPayload(long subscription, LootInvocationRef ref, String inputKey,
                                          long revision, String digest, List<Entry> entries) implements CustomPacketPayload {
    public static final Type<SyncPersonalScenarioPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_personal_scenario_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncPersonalScenarioPayload> STREAM_CODEC =
            StreamCodec.of(SyncPersonalScenarioPayload::encode, SyncPersonalScenarioPayload::decode);
    public static final int MAX_ENTRIES = 128;

    public SyncPersonalScenarioPayload {
        entries = List.copyOf(entries);
    }

    /** 只公开已确认佩戴且角色匹配的状态。 */
    public enum Status { ACTIVE, INACTIVE, UNREADABLE }

    /** 名称与范围采用翻译键，生效时附加数值。 */
    public record Entry(ResourceLocation modifier, Role role, String nameKey, String scopeKey,
                        Status status, String value) {}

    /** 至少一个适用规则具有独立的列表语义。 */
    public boolean canCalculate() {
        return entries.stream().anyMatch(entry -> entry.status() == Status.ACTIVE);
    }

    private static void encode(RegistryFriendlyByteBuf buf, SyncPersonalScenarioPayload payload) {
        buf.writeVarLong(payload.subscription());
        LootInvocationCodec.REFERENCE.encode(buf, payload.ref());
        buf.writeUtf(payload.inputKey());
        buf.writeVarLong(payload.revision());
        buf.writeUtf(payload.digest());
        buf.writeVarInt(payload.entries().size());
        for (var entry : payload.entries()) {
            buf.writeResourceLocation(entry.modifier());
            buf.writeEnum(entry.role());
            buf.writeUtf(entry.nameKey(), PersonalLootRule.MAX_TEXT);
            buf.writeUtf(entry.scopeKey(), PersonalLootRule.MAX_TEXT);
            buf.writeEnum(entry.status());
            buf.writeUtf(entry.value(), PersonalLootRule.MAX_TEXT);
        }
    }

    private static SyncPersonalScenarioPayload decode(RegistryFriendlyByteBuf buf) {
        long subscription = buf.readVarLong();
        var ref = LootInvocationCodec.REFERENCE.decode(buf);
        String inputKey = buf.readUtf();
        long revision = buf.readVarLong();
        String digest = buf.readUtf();
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_ENTRIES || revision <= 0) {
            throw new DecoderException("Invalid personal loot snapshot");
        }
        var entries = new ArrayList<Entry>(count);
        for (int index = 0; index < count; index++) {
            entries.add(new Entry(buf.readResourceLocation(), buf.readEnum(Role.class),
                    buf.readUtf(PersonalLootRule.MAX_TEXT), buf.readUtf(PersonalLootRule.MAX_TEXT),
                    buf.readEnum(Status.class), buf.readUtf(PersonalLootRule.MAX_TEXT)));
        }
        return new SyncPersonalScenarioPayload(subscription, ref, inputKey, revision, digest, entries);
    }

    @Override
    public @NotNull Type<SyncPersonalScenarioPayload> type() {
        return TYPE;
    }
}
