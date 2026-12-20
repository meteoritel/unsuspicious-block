package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 路径条件的交集与合并，统一使用条件携带的语义或出处身份。 */
public final class CatalogProjection {
    private static final int MIN_SOURCE_GROUP_SIZE = 2;
    private CatalogProjection() {}

    /** 返回每条路径均需要的条件。 */
    public static List<LootConditionInfo> commonConditions(List<List<LootConditionInfo>> paths) {
        if (paths.isEmpty()) return List.of();
        Map<ConditionIdentity, LootConditionInfo> common = indexConditions(paths.getFirst());
        for (var path : paths.subList(1, paths.size())) common.keySet().retainAll(indexConditions(path).keySet());
        if (common.size() == paths.getFirst().size()) return NormalizedRulePool.freeze(paths.getFirst());
        return List.copyOf(common.values());
    }

    /** 由宿主的静态候选决定其他模组来源分组：同模组注入含 2 件及以上产物时成组，单件保持平铺；场景变化只影响概率。 */
    public static Map<String, Probability> sourceGroups(List<ItemDefinition> items) {
        Map<String, Set<LootResultSignature>> members = new LinkedHashMap<>();
        for (ItemDefinition item : items) {
            String injection = item.signature().similarInjectionSource();
            if (injection != null) {
                addSourceMember(members, injection, item.signature());
                continue;
            }
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                if (path.inlineSource() != null) {
                    addSourceMember(members, path.inlineSource(), item.signature());
                }
            }
        }
        Map<String, Probability> result = new LinkedHashMap<>();
        members.forEach((source, signatures) -> {
            if (signatures.size() >= MIN_SOURCE_GROUP_SIZE) {
                result.put(source, Probability.unknown(UnknownReason.NOT_SIMULATED));
            }
        });
        return Map.copyOf(result);
    }

    private static void addSourceMember(Map<String, Set<LootResultSignature>> members, String source,
                                        LootResultSignature signature) {
        if (CatalogTopology.modifierSource(source) != null) {
            members.computeIfAbsent(source, ignored -> new LinkedHashSet<>()).add(signature);
        }
    }

    /** 保留首次出现的条件身份，以注入边的说明为准。 */
    public static List<LootConditionInfo> mergeConditions(List<LootConditionInfo> first,
                                                          List<LootConditionInfo> second) {
        Map<ConditionIdentity, LootConditionInfo> merged = indexConditions(first);
        second.forEach(condition -> merged.putIfAbsent(condition.identity(), condition));
        return List.copyOf(merged.values());
    }

    private static Map<ConditionIdentity, LootConditionInfo> indexConditions(List<LootConditionInfo> conditions) {
        Map<ConditionIdentity, LootConditionInfo> result = new LinkedHashMap<>();
        conditions.forEach(condition -> result.putIfAbsent(condition.identity(), condition));
        return result;
    }

}
