package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.CompositeLootItemCondition;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.loot.AddTableLootModifier;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 在 NeoForge 侧把已知修改器翻译为通用求值操作。 */
public final class NeoForgeLootProbabilityRules {
    private static final String ARCHAION_TYPE = "archaion:add_loot_table";
    private static final String ARCHAION_CLASS = "com.ratrod.archaion.loot.AddLootTableModifier";
    private static final String ARCHAION_VERSION = "1.21.1-1.4.4";

    private NeoForgeLootProbabilityRules() {}

    /** 按 NeoForge 管理器实际遍历的顺序读取规则。 */
    public static List<LootModifierRule> capture(MinecraftServer server) {
        List<LootModifierRule> rules = new ArrayList<>();
        active().forEach((id, modifier) -> rules.add(rule(server, id, modifier)));
        return List.copyOf(rules);
    }

    /** 返回启用实例及实现类的实际运行顺序，供概率缓存绑定。 */
    public static List<String> orderedIdentity() {
        return active().entrySet().stream()
                .map(entry -> entry.getKey() + "|" + entry.getValue().getClass().getName())
                .toList();
    }

    private static Map<ResourceLocation, IGlobalLootModifier> active() {
        return ((ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager())
                .unsuspiciousblock$rules();
    }

    /** 为能静态限定根表的 raw 子表追加建立目录引用。 */
    public static List<InjectionEdge> tableEdges(MinecraftServer server) {
        List<InjectionEdge> edges = new ArrayList<>();
        for (LootModifierRule rule : capture(server)) {
            if (rule.child() == null || rule.child().equals(RuntimeLootLinks.MUD_DREDGING_TABLE)
                    && rule.id().getNamespace().equals(Constants.MOD_ID)) continue;
            var sources = restrictedTables(rule.conditions());
            if (sources == null) continue;
            for (ResourceLocation source : sources) {
                if (!source.equals(rule.child())) {
                    edges.add(new InjectionEdge(source, rule.child(), null, rule.id().getNamespace(), "append"));
                }
            }
        }
        return List.copyOf(edges);
    }

    private static @Nullable Set<ResourceLocation> restrictedTables(List<LootItemCondition> conditions) {
        Set<ResourceLocation> sources = null;
        for (LootItemCondition condition : conditions) {
            Set<ResourceLocation> restricted = restrictedTables(condition);
            if (restricted == null) continue;
            if (sources == null) sources = new LinkedHashSet<>(restricted);
            else sources.retainAll(restricted);
        }
        return sources;
    }

    private static @Nullable Set<ResourceLocation> restrictedTables(LootItemCondition condition) {
        ResourceLocation table = tableCondition(condition);
        if (table != null) return Set.of(table);
        if (condition.getClass() == AllOfCondition.class) {
            return restrictedTables(((CompositeLootItemCondition) condition).terms);
        }
        if (condition.getClass() == AnyOfCondition.class) {
            Set<ResourceLocation> union = new LinkedHashSet<>();
            for (LootItemCondition term : ((CompositeLootItemCondition) condition).terms) {
                Set<ResourceLocation> subset = restrictedTables(term);
                if (subset == null) return null;
                union.addAll(subset);
            }
            return union;
        }
        return null;
    }

    private static LootModifierRule rule(MinecraftServer server, ResourceLocation id, IGlobalLootModifier modifier) {
        Class<?> type = modifier.getClass();
        if (type == AddItemLootModifier.class) return ((AddItemLootModifier) modifier).probabilityRule(id);
        if (type == InjectItemLootModifier.class) return ((InjectItemLootModifier) modifier).probabilityRule(id);
        List<LootItemCondition> conditions = modifier instanceof LootModifier
                ? List.of(((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions()) : List.of();
        if (type == AddTableLootModifier.class) {
            return new LootModifierRule(id, conditions, Operation.APPEND_SPLIT_TABLE, 1, List.of(),
                    ((AddTableLootModifier) modifier).table().location());
        }
        if (type == FishingLootModifier.class) {
            List<LootItemCondition> gates = new ArrayList<>(conditions);
            gates.add(RuntimeLootLinks.MUD_DREDGING_GATE.condition(server.registryAccess()));
            return new LootModifierRule(id, gates, Operation.APPEND_RAW_TABLE, 1, List.of(),
                    RuntimeLootLinks.MUD_DREDGING_TABLE);
        }
        if (type.getName().equals(ARCHAION_CLASS) && ModList.get().getModContainerById("archaion")
                .filter(mod -> mod.getModInfo().getVersion().toString().equals(ARCHAION_VERSION)).isPresent()) {
            ResourceLocation target = archaionTarget(server, id);
            if (target != null) return new LootModifierRule(id, conditions, Operation.APPEND_RAW_TABLE, 1, List.of(), target);
        }
        return new LootModifierRule(id, conditions, Operation.UNKNOWN, 1, List.of(), null);
    }

    private static @Nullable ResourceLocation archaionTarget(MinecraftServer server, ResourceLocation id) {
        var resource = server.getResourceManager().getResource(id.withPath(path -> "loot_modifiers/" + path + ".json"));
        if (resource.isEmpty()) return null;
        try (var reader = resource.get().openAsReader()) {
            var data = JsonParser.parseReader(reader).getAsJsonObject();
            return data.has("type") && ARCHAION_TYPE.equals(data.get("type").getAsString()) && data.has("loot_table")
                    ? ResourceLocation.tryParse(data.get("loot_table").getAsString()) : null;
        } catch (IOException exception) {
            Constants.LOG.warn(Constants.LOG_TAG + "读取修改器 {} 的子表失败", id, exception);
            return null;
        }
    }

    /** 从 NeoForge 原生条件读取查询表 ID。 */
    public static @Nullable ResourceLocation tableCondition(LootItemCondition condition) {
        if (condition.getClass() != LootTableIdCondition.class) return null;
        var encoded = LootTableIdCondition.CODEC.codec().encodeStart(JsonOps.INSTANCE, (LootTableIdCondition) condition)
                .getOrThrow();
        return ResourceLocation.parse(encoded.getAsJsonObject().get("loot_table_id").getAsString());
    }
}
