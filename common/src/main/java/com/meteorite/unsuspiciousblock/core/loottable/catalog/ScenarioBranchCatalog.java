package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTypeDescriptor;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.MergeMode;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.OpaqueMutationKind;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 展示分支与完整候选在同一派生过程中绑定，引用只在所属内容版本内有效。
 */
public final class ScenarioBranchCatalog {
    private ScenarioBranchCatalog() {
    }

    /**
     * 完整路径见证；物品签名与子表入口分别保留身份。
     */
    public record Candidate(String itemSignature, String kind, String target, String pathId, LootAcquisitionPath path,
                            String branchReference) {
    }

    /**
     * 展示去重只合并候选集合，不能扩大到目标的其他路径。
     */
    public record Plan(List<ScenarioBranch> branches, Map<String, List<Candidate>> candidates) {
        public Plan {
            branches = List.copyOf(branches);
            candidates = Collections.unmodifiableMap(new LinkedHashMap<>(candidates));
        }

        /** 以可访问的子调用为准，父表获取路径与场景目标共用同一展示位置。 */
        public List<ScenarioBranch> visibleBranches(Set<ResourceLocation> visibleChildren) {
            return branches.stream().filter(branch -> !branch.kind().equals("table")
                    || visibleChildren.contains(ResourceLocation.parse(branch.target()))).toList();
        }
    }

    /** 派生来自拍平路径的物品分支和来自入口的保留子表分支。 */
    public static Plan plan(TableDefinition table, @Nullable ExpandedTable expansion, Map<String, String> names,
                            String scope, Set<ResourceLocation> retainedChildren, List<ChildEntrance> entrances) {
        Map<ScenarioBranch, List<Candidate>> grouped = new LinkedHashMap<>();
        var nativeItems = expansion == null ? table.items() : expansion.nativeItems();
        int pathId = 1;
        for (var item : nativeItems) {
            for (var path : item.acquisitionPaths()) {
                if (path.luckImpossible() || retained(path, retainedChildren)) continue;
                String source = path.inlineSource() == null ? "" : path.inlineSource();
                addPath(grouped, item.signature().toStoredKey(), path,
                        names.getOrDefault(source, source), "", source, pathId++);
            }
        }
        if (expansion != null) {
            for (var contribution : expansion.contributions()) {
                for (var candidate : contribution.paths()) {
                    var path = candidate.path();
                    if (path.luckImpossible() || retained(path, retainedChildren)) continue;
                    boolean replaces = contribution.mode() == MergeMode.REPLACE_ALWAYS
                            || contribution.mode() == MergeMode.REPLACE_IF_NONEMPTY
                            || contribution.mode() == OpaqueMutationKind.REPLACE_OR_CLEAR;
                    addPath(grouped, candidate.signature().toStoredKey(), path,
                            names.getOrDefault(contribution.source(), contribution.source()),
                            replaces ? "replace" : "append", contribution.source(), pathId++);
                }
            }
        }
        for (var child : entrances) {
            if (child.luck().impossible()) continue;
            String source = child.modifierSource() == null ? "" : child.modifierSource();
            var path = new LootAcquisitionPath(child.id(), null, List.of(), child.conditions(),
                    LootConditionHandler.UncertaintyLevel.NONE, child.luckAffected(), child.luck(), List.of())
                    .withModifierSource(child.modifierSource());
            addPath(grouped, "", path, names.getOrDefault(source, source), "", source, pathId++);
        }
        for (var item : table.items()) {
            if (item.origins().contains(LootOriginKind.UNKNOWN_RUNTIME)) grouped.putIfAbsent(new ScenarioBranch(
                    "item", item.signature().toStoredKey(), List.of(), List.of(), LuckGate.NONE, true, "observed", ""), new ArrayList<>());
        }
        List<ScenarioBranch> branches = new ArrayList<>();
        Map<String, List<Candidate>> candidates = new LinkedHashMap<>();
        int ordinal = 1;
        for (var entry : grouped.entrySet()) {
            String reference = scope + ordinal++;
            boolean supported = !entry.getValue().isEmpty() && !entry.getKey().kind().equals("tag");
            branches.add(entry.getKey().withReference(reference, supported));
            if (!entry.getValue().isEmpty()) candidates.put(reference, entry.getValue().stream().map(candidate ->
                    new Candidate(candidate.itemSignature(), candidate.kind(), candidate.target(), candidate.pathId(),
                            candidate.path(), reference)).toList());
        }
        return new Plan(branches, candidates);
    }

    private static void addPath(Map<ScenarioBranch, List<Candidate>> grouped, String signature,
                                LootAcquisitionPath path, String source, String mode, String sourceKey, int pathId) {
        boolean tag = path.sourceItemTag() != null && path.inlineSource() == null;
        ResourceLocation child = signature.isEmpty() ? path.sourceChildTable() : null;
        String kind = child != null ? "table" : tag ? "tag" : "item";
        String target = child != null ? child.toString()
                : tag ? path.sourceItemTag().toString() : signature;
        List<LootConditionInfo> conditions = new ArrayList<>();
        List<LootConditionInfo> extras = new ArrayList<>();
        split(path.allConditions(), conditions, extras);
        var branch = new ScenarioBranch(kind, target, conditions, extras,
                path.luckGate() == null ? LuckGate.NONE : path.luckGate(),
                conditions.stream().anyMatch(ScenarioBranchCatalog::uncertain)
                        || path.functionUncertainty() == LootConditionHandler.UncertaintyLevel.RUNTIME,
                source, mode, "", false, sourceKey);
        grouped.computeIfAbsent(branch, ignored -> new ArrayList<>()).add(new Candidate(signature,
                child != null ? "table" : "item", child != null ? target : signature, Integer.toString(pathId), path, ""));
    }

    private static boolean retained(LootAcquisitionPath path, Set<ResourceLocation> retainedChildren) {
        return path.sourceChildTable() != null && retainedChildren.contains(path.sourceChildTable());
    }

    private static void split(List<LootConditionInfo> source, List<LootConditionInfo> main,
                              List<LootConditionInfo> extras) {
        for (var condition : source) {
            if (ConditionTree.kind(condition) == ConditionTree.Kind.ALL) {
                split(ConditionTree.logicChildren(condition), main, extras);
            } else if (LootConditionHandlers.supports(condition.conditionType(),
                    ConditionTypeDescriptor.Capability.SECONDARY)
                    || condition.semantics() instanceof ConditionSemantics.Chance) {
                if (!extras.contains(condition)) {
                    extras.add(condition);
                }
            } else if (!main.contains(condition)) {
                main.add(condition);
            }
        }
    }

    private static boolean uncertain(LootConditionInfo condition) {
        if (condition.metadata().containsKey(LootConditionHandlers.FIDELITY_METADATA_KEY)) {
            return true;
        }
        if (condition.semantics() instanceof ConditionSemantics.Chance) {
            return false;
        }
        if (condition.semantics() instanceof ConditionSemantics.Controlled) {
            return false;
        }
        return LootConditionHandlers.descriptor(condition.conditionType()) == null
                || ConditionTree.logicChildren(condition).stream().anyMatch(ScenarioBranchCatalog::uncertain);
    }
}
