package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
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
import java.util.List;
import java.util.Map;

/** 在 NeoForge 侧把已知修改器翻译为通用求值操作。 */
public final class NeoForgeLootProbabilityRules {
    private NeoForgeLootProbabilityRules() {}

    /** 按 NeoForge 管理器实际遍历的顺序读取规则。 */
    public static List<LootModifierRule> capture(MinecraftServer server) {
        List<LootModifierRule> rules = new ArrayList<>();
        var declarations = new NeoForgeLootRuleDeclarations(server);
        active().forEach((id, modifier) -> {
            var declaration = declarations.bind(id, modifier);
            if (declaration != null) {
                rules.add(declaration);
                return;
            }
            LootModifierRule builtIn = builtInRule(server, id, modifier);
            if (builtIn != null) {
                rules.add(builtIn);
                return;
            }
            LootModifierCompiler.compile(server, id, modifier).ifPresent(rules::add);
        });
        return List.copyOf(rules);
    }

    private static Map<ResourceLocation, IGlobalLootModifier> active() {
        return ((ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager())
                .unsuspiciousblock$rules();
    }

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
