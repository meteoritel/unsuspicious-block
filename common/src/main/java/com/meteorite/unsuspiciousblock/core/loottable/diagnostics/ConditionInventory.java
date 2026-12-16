package com.meteorite.unsuspiciousblock.core.loottable.diagnostics;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions.Declaration;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionAdmission;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootPredicateReferences;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.functions.FilteredFunction;
import net.minecraft.world.level.storage.loot.functions.FunctionReference;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.SequenceFunction;
import net.minecraft.world.level.storage.loot.predicates.CompositeLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.ConditionReference;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

/** 发布目录时记录不可变的结构位置。导出阶段不再访问原生条件。 */
public record ConditionInventory(List<Entry> entries, List<Declaration> declarations, boolean truncated,
                                 Map<LootItemCondition, List<Entry>> trialSites) {
    private static final int MAX_ENTRIES = 100_000;
    private static final int MAX_NESTING = 48;

    /** 只保存结构和诊断，不携带组件、实参或玩家状态。 */
    public record Entry(String table, String position, String type, String digest, boolean stable,
                        String origin, String residual, String scope, String reason, String description,
                        boolean cacheable, boolean dynamic, String admission, String replay,
                        List<LootModifierDiagnostics.Binding> bindings) {}

    /** 冻结表内位置及修改器位置，原始索引在任何分支过滤之前确定。 */
    public static ConditionInventory capture(LootTableSourceSnapshot sources, LootRuleSet rules,
                                             Iterable<ResourceLocation> tables) {
        var entries = new ArrayList<Entry>();
        var sites = new IdentityHashMap<LootItemCondition, List<Entry>>();
        var modifiers = rules.capturedRules();
        boolean truncated = false;
        for (var table : tables) {
            var scan = new Scan(sources, rules, sources.predicateReferences(), table, entries, sites);
            scan.table(sources.shape(table), "", 0);
            for (var modifier : modifiers) {
                if (modifier.domain().scope().includes(table)) {
                    scan.modifier(modifier);
                }
            }
            if (entries.size() >= MAX_ENTRIES) {
                truncated = true;
                break;
            }
        }
        sites.replaceAll((condition, positions) -> List.copyOf(positions));
        return new ConditionInventory(List.copyOf(entries), rules.declarations(), truncated, Collections.unmodifiableMap(sites));
    }

    private record Scan(LootTableSourceSnapshot sources, LootRuleSet rules, LootPredicateReferences predicates,
                        ResourceLocation table, List<Entry> entries, Map<LootItemCondition, List<Entry>> sites) {
        private void table(TableShape shape, String path, int depth) {
            if (depth > MAX_NESTING || !shape.known()) {
                return;
            }
            functions(shape.table().functions, path, depth);
            for (int i = 0; i < shape.pools().size(); i++) {
                var pool = shape.pools().get(i);
                String position = path + "/pools/" + i;
                conditions(pool.pool().conditions, position);
                functions(pool.pool().functions, position, depth);
                entries(pool.entries(), position, depth);
            }
        }

        private void entries(List<EntryShape> children, String path, int depth) {
            if (depth > MAX_NESTING) {
                return;
            }
            for (int i = 0; i < children.size(); i++) {
                var entry = children.get(i);
                String position = path + "/entries/" + i;
                conditions(entry.entry().conditions, position);
                functions(entry.functions(), position, depth);
                entries(entry.children(), position, depth + 1);
                if (entry.inline() != null) {
                    table(entry.inline(), position + "/inline", depth + 1);
                }
            }
        }

        private void functions(List<LootItemFunction> functions, String path, int depth) {
            if (depth > MAX_NESTING) {
                return;
            }
            for (int i = 0; i < functions.size(); i++) {
                var function = functions.get(i);
                String position = path + "/functions/" + i;
                if (function instanceof LootItemConditionalFunction conditional) {
                    conditions(conditional.predicates, position);
                }
                switch (function) {
                    case SequenceFunction sequence -> functions(sequence.functions, position, depth + 1);
                    case FilteredFunction filtered -> functions(List.of(filtered.modifier), position, depth + 1);
                    case FunctionReference reference -> sources.function(reference.name).ifPresent(target ->
                            functions(List.of(target), position + "/" + reference.name.location(), depth + 1));
                    default -> { }
                }
            }
        }

        private void modifier(LootModifierRule rule) {
            String root = "modifier:" + rule.id();
            if (rule.domain().provenance().tier() == RuleProvenance.Tier.OPAQUE_FALLBACK) {
                entries.add(new Entry(table.toString(), root, "glm", "", false, rule.owner(),
                        "opaque", rule.domain().scope().toString(), "passive_only", "none", false, false,
                        "not_applicable", "no_isolation", List.of()));
            }
            conditions(rule.conditions(), root);
            var branches = rule.domain().branches().branches();
            for (int i = 0; i < branches.size(); i++) {
                var branch = branches.get(i);
                String path = root + "/branches/" + i;
                conditions(branch.conditions(), path);
                if (branch.effect() instanceof RuleEffect.WeightedSelect select) {
                    for (int j = 0; j < select.choices().size(); j++) {
                        conditions(select.choices().get(j).conditions(), path + "/choices/" + j);
                    }
                }
            }
        }

        private void conditions(List<LootItemCondition> conditions, String path) {
            for (int i = 0; i < conditions.size(); i++) {
                condition(conditions.get(i), path + "/conditions/" + i, 0);
            }
        }

        private void condition(LootItemCondition condition, String path, int depth) {
            if (entries.size() >= MAX_ENTRIES || depth > MAX_NESTING) {
                return;
            }
            var type = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
            var identity = sources.conditionIdentity(condition);
            var semantic = rules.resolvedCondition(condition);
            boolean handler = LootConditionHandlers.get(type) != null;
            String reason = handler ? "handler" : "unmodeled";
            if (semantic != null) {
                reason = semantic.reason();
            }
            switch (condition) {
                case ConditionReference(var key) -> reason = predicates.inspect(key.location(), target ->
                        condition(target, path + "/reference/" + key.location(), depth + 1));
                case CompositeLootItemCondition composite -> {
                    for (int i = 0; i < composite.terms.size(); i++) {
                        condition(composite.terms.get(i), path + "/terms/" + i, depth + 1);
                    }
                }
                case InvertedLootItemCondition(var term) -> condition(term, path + "/term", depth + 1);
                default -> { }
            }
            String description = handler ? "handler" : "fallback";
            if (semantic != null && semantic.description() != null) {
                description = semantic.origin();
            }
            var entry = new Entry(table.toString(), path, String.valueOf(type),
                    identity.semantic() ? identity.key() : "", identity.semantic(),
                    semantic == null ? description : semantic.origin(),
                    semantic == null ? reason : semantic.residual().name(),
                    semantic == null ? "unrestricted" : semantic.scope().toString(),
                    reason, description, semantic != null && semantic.cacheable(),
                    semantic != null && semantic.stateToken() != null, admission(condition), "not_applicable",
                    rules.conditionBindings(condition));
            entries.add(entry);
            if (identity.semantic() && rules.admission(condition) instanceof ConditionAdmission.Allowed) {
                sites.computeIfAbsent(condition, ignored -> new ArrayList<>()).add(entry);
            }
        }

        private String admission(LootItemCondition condition) {
            return switch (rules.admission(condition)) {
                case ConditionAdmission.Blocked reason -> reason.name();
                case ConditionAdmission.Allowed allowed -> "trusted:" + allowed.source() + "@" + allowed.version();
            };
        }
    }
}
