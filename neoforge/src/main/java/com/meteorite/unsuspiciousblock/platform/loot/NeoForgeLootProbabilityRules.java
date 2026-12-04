package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.AddTableLootModifier;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 在 NeoForge 侧把已知修改器翻译为通用求值操作。 */
public final class NeoForgeLootProbabilityRules {
    private NeoForgeLootProbabilityRules() {}

    /** 按 NeoForge 管理器实际遍历的顺序读取规则。 */
    public static LootRuleCapture capture(MinecraftServer server) {
        var declarations = new NeoForgeLootRuleDeclarations(server);
        var compiled = active().stream().map(entry -> capture(server, declarations, entry)).toList();
        return capture(server, declarations, compiled);
    }

    private static LootRuleCapture capture(MinecraftServer server, NeoForgeLootRuleDeclarations declarations,
                                           List<CapturedModifier> compiled) {
        var rules = compiled.stream().flatMap(entry -> entry.rule().stream()).toList();
        return new LootRuleCapture(rules, () -> compiled.stream().anyMatch(entry -> entry.inputs().changed()), previous -> {
            List<CapturedModifier> next = null;
            for (int index = 0; index < compiled.size(); index++) {
                CapturedModifier entry = compiled.get(index);
                if (!entry.inputs().changed()) continue;
                if (next == null) next = new ArrayList<>(compiled);
                next.set(index, capture(server, declarations, entry.active()));
            }
            return next == null ? previous : capture(server, declarations, List.copyOf(next));
        });
    }

    private static CapturedModifier capture(MinecraftServer server, NeoForgeLootRuleDeclarations declarations,
                                            ActiveModifier active) {
        var inputs = new LootModifierInputs();
        LootModifierRule builtIn = builtInRule(server, active.id(), active.modifier());
        var rule = builtIn != null ? Optional.of(builtIn)
                : LootModifierCompiler.compile(server, active.id(), active.modifier(), inputs)
                        .map(compiled -> declarations.complete(compiled, active.modifier()));
        return new CapturedModifier(active, rule, inputs);
    }

    private static List<ActiveModifier> active() {
        var manager = LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        Map<IGlobalLootModifier, ArrayDeque<ResourceLocation>> ids = new IdentityHashMap<>();
        ((ActiveLootModifierAccess) manager).unsuspiciousblock$rules().forEach((id, modifier) ->
                ids.computeIfAbsent(modifier, ignored -> new ArrayDeque<>()).addLast(id));
        List<ActiveModifier> ordered = new ArrayList<>();
        for (IGlobalLootModifier modifier : manager.getAllLootMods()) {
            var keys = ids.get(modifier);
            ResourceLocation id = keys == null ? null : keys.pollFirst();
            if (id == null) {
                id = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unidentified_glm/" + ordered.size());
                Constants.LOG.warn("{}NeoForge did not provide a GLM resource ID for {}", Constants.LOG_TAG, modifier.getClass().getName());
            }
            ordered.add(new ActiveModifier(id, modifier));
        }
        return ordered;
    }

    private record ActiveModifier(ResourceLocation id, IGlobalLootModifier modifier) {}

    private record CapturedModifier(ActiveModifier active, Optional<LootModifierRule> rule, LootModifierInputs inputs) {}

    private static @Nullable LootModifierRule builtInRule(MinecraftServer server, ResourceLocation id,
            IGlobalLootModifier modifier) {
        Class<?> type = modifier.getClass();
        if (type == AddItemLootModifier.class) return ((AddItemLootModifier) modifier).probabilityRule(id);
        if (type == InjectItemLootModifier.class) return ((InjectItemLootModifier) modifier).probabilityRule(id);
        if (type == AddTableLootModifier.class) {
            var conditions = ((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions();
            return new LootModifierRule(id, List.of(conditions), Operation.APPEND_SPLIT_TABLE, 1, List.of(),
                    ((AddTableLootModifier) modifier).table().location());
        }
        if (type == FishingLootModifier.class) {
            var conditions = ((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions();
            var gates = new ArrayList<>(List.of(conditions));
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
