package com.meteorite.unsuspiciousblock.core.network.payload;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationScenarioPlanner;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioControls;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 请求和候选共用的原始选择值；参数规范化与签发校验留在受理入口。
 */
public record ScenarioSelection(LootInvocationRef ref,
                                List<String> enabledConditions,
                                List<String> disabledMods,
                                float luck,
                                ResourceLocation toolId,
                                Map<ResourceLocation, Integer> toolEnchantments, Environment environment) {
    private static final int MAX_ENCHANTMENTS = 256;

    public ScenarioSelection {
        enabledConditions = List.copyOf(enabledConditions);
        disabledMods = List.copyOf(disabledMods);
        toolEnchantments = Map.copyOf(toolEnchantments);
    }

    /** 将本地选择附加到调用引用。 */
    public ScenarioSelection(LootInvocationRef ref, SimulationInput input) {
        this(ref, input.enabledConditions(), input.disabledMods(), input.params().luck(), input.params().toolId(),
                input.params().toolEnchantments(), input.environment());
    }

    /** 校验原始参数的数值域，签发范围由调用约束校验。 */
    public SimulationInput input() {
        return new SimulationInput(enabledConditions, disabledMods, new ScenarioParams(luck, toolId, toolEnchantments), environment);
    }

    /** 磁盘偏好跨数据版本读取，发送前按当前集合预算判断是否可随首开提交。 */
    public boolean fitsCollectionLimits() {
        return enabledConditions.size() <= SimulationScenarioPlanner.MAX_CONDITIONS
                && disabledMods.size() <= ScenarioControls.MAX_MODS && toolEnchantments.size() <= MAX_ENCHANTMENTS;
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, ScenarioSelection> STREAM_CODEC =
            StreamCodec.of(ScenarioSelection::encode, ScenarioSelection::decode);

    private static void encode(RegistryFriendlyByteBuf buf, ScenarioSelection payload) {
        LootInvocationCodec.REFERENCE.encode(buf, payload.ref());
        payload.writeChoice(buf);
    }

    /** 外层已经编码调用引用时，只写入场景选择。 */
    public void writeChoice(FriendlyByteBuf buf) {
        buf.writeVarInt(enabledConditions.size());
        for (String conditionId : enabledConditions) {
            buf.writeUtf(conditionId);
        }
        buf.writeVarInt(disabledMods.size());
        disabledMods.forEach(buf::writeUtf);
        buf.writeEnum(environment);
        buf.writeFloat(luck);
        buf.writeResourceLocation(toolId);
        buf.writeVarInt(toolEnchantments.size());
        toolEnchantments.forEach((enchantmentId, level) -> {
            buf.writeResourceLocation(enchantmentId);
            buf.writeVarInt(level);
        });
    }

    private static ScenarioSelection decode(RegistryFriendlyByteBuf buf) {
        return readChoice(buf, LootInvocationCodec.REFERENCE.decode(buf));
    }

    /** 读取一份有界的选择并绑定外层提供的调用引用。 */
    public static ScenarioSelection readChoice(FriendlyByteBuf buf, LootInvocationRef ref) {
        int conditionCount = SimulationInputCodec.count(buf, SimulationScenarioPlanner.MAX_CONDITIONS);
        List<String> enabledConditions = new ArrayList<>(conditionCount);
        for (int i = 0; i < conditionCount; i++) {
            enabledConditions.add(buf.readUtf());
        }
        int modCount = SimulationInputCodec.count(buf, ScenarioControls.MAX_MODS);
        List<String> disabledMods = new ArrayList<>(modCount);
        for (int i = 0; i < modCount; i++) disabledMods.add(buf.readUtf());
        var environment = buf.readEnum(Environment.class);
        float luck = buf.readFloat();
        ResourceLocation toolId = buf.readResourceLocation();
        int enchantmentCount = SimulationInputCodec.count(buf, MAX_ENCHANTMENTS);
        Map<ResourceLocation, Integer> toolEnchantments = new LinkedHashMap<>(enchantmentCount);
        for (int i = 0; i < enchantmentCount; i++) {
            toolEnchantments.put(buf.readResourceLocation(), buf.readVarInt());
        }
        return new ScenarioSelection(ref, enabledConditions, disabledMods,
                luck, toolId, toolEnchantments, environment);
    }
}
