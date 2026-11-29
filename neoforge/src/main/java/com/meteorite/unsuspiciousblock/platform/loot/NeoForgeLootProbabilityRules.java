package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.AddTableLootModifier;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 在 NeoForge 侧把已知修改器翻译为通用求值操作。 */
public final class NeoForgeLootProbabilityRules {
    private NeoForgeLootProbabilityRules() {}

    /** 按 NeoForge 管理器实际遍历的顺序读取规则。 */
    public static List<LootModifierRule> capture(MinecraftServer server) {
        List<LootModifierRule> rules = new ArrayList<>();
        active().forEach((id, modifier) -> {
            boolean baseConditions = LootModifierCompiler.usesBaseConditions(modifier);
            List<LootItemCondition> conditions = baseConditions
                    ? List.of(((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions()) : List.of();
            LootModifierRule builtIn = builtInRule(server, id, modifier, conditions);
            if (builtIn != null) {
                rules.add(builtIn);
                return;
            }
            var compiled = LootModifierCompiler.compile(server, id, modifier, baseConditions, conditions);
            if (compiled != null && (compiled.isEmpty() || compiled.stream().anyMatch(rule ->
                    rule.paths().stream().anyMatch(path -> path.operation() != Operation.UNKNOWN)))) {
                rules.addAll(compiled);
                return;
            }
            var integration = LootModifierCode.find(modifier.getClass()) == null ? null
                    : NeoForgeLootIntegrations.capture(server, id, modifier, conditions);
            if (integration != null) rules.addAll(integration);
            else if (compiled != null) rules.addAll(compiled);
            else rules.add(new LootModifierRule(id, conditions, Operation.UNKNOWN, 1, List.of(), null));
        });
        return List.copyOf(rules);
    }

    private static Map<ResourceLocation, IGlobalLootModifier> active() {
        return ((ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager())
                .unsuspiciousblock$rules();
    }

    private static @Nullable LootModifierRule builtInRule(MinecraftServer server, ResourceLocation id,
            IGlobalLootModifier modifier, List<LootItemCondition> conditions) {
        Class<?> type = modifier.getClass();
        if (type == AddItemLootModifier.class) return ((AddItemLootModifier) modifier).probabilityRule(id);
        if (type == InjectItemLootModifier.class) return ((InjectItemLootModifier) modifier).probabilityRule(id);
        if (type == AddTableLootModifier.class) {
            return new LootModifierRule(id, conditions, Operation.APPEND_SPLIT_TABLE, 1, List.of(),
                    ((AddTableLootModifier) modifier).table().location());
        }
        if (type == FishingLootModifier.class) {
            List<LootItemCondition> gates = new ArrayList<>(conditions);
            gates.add(RuntimeLootLinks.MUD_DREDGING_GATE.condition(server.registryAccess()));
            return new LootModifierRule(id, gates, Operation.APPEND_FRESH_RAW_TABLE, 1, List.of(),
                    RuntimeLootLinks.MUD_DREDGING_TABLE);
        }
        return null;
    }

    /** 读取已知第三方条件的当前配置值。 */
    public static @Nullable Double configurationChance(LootItemCondition condition) {
        return LootModifierCompiler.configurationChance(condition);
    }

    /** 从 NeoForge 原生条件读取查询表 ID。 */
    public static @Nullable ResourceLocation tableCondition(LootItemCondition condition) {
        if (condition.getClass() != LootTableIdCondition.class) return null;
        var encoded = LootTableIdCondition.CODEC.codec().encodeStart(JsonOps.INSTANCE, (LootTableIdCondition) condition)
                .getOrThrow();
        return ResourceLocation.parse(encoded.getAsJsonObject().get("loot_table_id").getAsString());
    }
}
