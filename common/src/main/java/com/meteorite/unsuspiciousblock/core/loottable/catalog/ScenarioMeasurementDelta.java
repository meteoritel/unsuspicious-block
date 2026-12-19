package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.ArrayList;

/** 一个已签发输入的动态读数，按稳定静态键与目录详情叠加。 */
public record ScenarioMeasurementDelta(EvaluationStatus evaluationStatus, boolean possibleUnlisted, boolean excludedEntries,
                                       boolean missingProbeSite,
                                       Map<LootResultSignature, ItemReading> items,
                                       Map<ResourceLocation, ChildReading> children, Map<String, Probability> sourceGroups,
                                       Map<ResourceLocation, Probability> identities, Map<String, List<ObservationCause>> causes,
                                       Map<String, ConfirmedRemoval> removals) {
    public ScenarioMeasurementDelta {
        items = Map.copyOf(items);
        if (!removals.isEmpty()) {
            var visible = new LinkedHashMap<String, ConfirmedRemoval>();
            for (var entry : items.entrySet()) {
                String key = entry.getKey().toStoredKey();
                if (removals.containsKey(key) && entry.getValue().probability() instanceof Probability.Exact(double chance)
                        && chance == 0) visible.put(key, removals.get(key));
            }
            removals = Map.copyOf(visible);
        } else {
            removals = Map.of();
        }
        children = Map.copyOf(children);
        sourceGroups = Map.copyOf(sourceGroups);
        identities = Map.copyOf(identities);
        var frozenCauses = new LinkedHashMap<String, List<ObservationCause>>();
        causes.forEach((key, reasons) -> frozenCauses.put(key, List.copyOf(reasons)));
        causes = Map.copyOf(frozenCauses);
    }

    /** 已知签名复用静态详情；首次发现可携带轻量名称与提示。 */
    public record ItemReading(Probability probability, List<PathHint> hints, boolean direct,
                              List<ResourceLocation> childSources, List<String> inlineSources,
                              @Nullable Discovery discovery, boolean enchanted) {
        public ItemReading {
            hints = List.copyOf(hints);
            childSources = List.copyOf(childSources);
            inlineSources = List.copyOf(inlineSources);
        }

        @Nullable Component tooltipHint(@Nullable Component catalogHint) {
            return enchanted ? Component.translatable(LootTableCatalog.ENCHANTED_HINT_KEY) : catalogHint;
        }
    }

    /** 给静态表外的运行时签名提供显示信息。 */
    public record Discovery(@Nullable Component customName, @Nullable Component tooltipHint) {}

    /** 子表入口和具体调用地址的读数共用同一签发范围。 */
    public record ChildReading(Probability probability, List<PathHint> hints, Map<LootInvocationAddress, Probability> calls) {
        public ChildReading {
            hints = List.copyOf(hints);
            calls = Map.copyOf(calls);
        }
    }

    /** 交付前剔除不可见调用，隐藏入口的产物沿父表展示。 */
    public ScenarioMeasurementDelta visibleCalls(Descriptor descriptor) {
        var visible = new LinkedHashMap<ResourceLocation, Set<LootInvocationAddress>>();
        descriptor.children().forEach(group -> visible.put(group.tableId(),
                group.calls().stream().map(LootInvocationRef::address).collect(Collectors.toSet())));
        var permittedChildren = new LinkedHashMap<ResourceLocation, ChildReading>();
        children.forEach((id, child) -> {
            var calls = visible.get(id);
            if (calls == null) return;
            var readings = new LinkedHashMap<>(child.calls());
            readings.keySet().retainAll(calls);
            permittedChildren.put(id, new ChildReading(child.probability(), child.hints(), readings));
        });
        var permittedItems = new LinkedHashMap<LootResultSignature, ItemReading>();
        items.forEach((signature, item) -> {
            var sources = item.childSources().stream().filter(visible::containsKey).toList();
            permittedItems.put(signature, new ItemReading(item.probability(), item.hints(),
                    item.direct() || sources.size() != item.childSources().size(), sources, item.inlineSources(),
                    item.discovery(), item.enchanted()));
        });
        var permittedCauses = new LinkedHashMap<>(causes);
        children.keySet().stream().filter(id -> !visible.containsKey(id)).forEach(id -> permittedCauses.remove(id.toString()));
        return new ScenarioMeasurementDelta(evaluationStatus, possibleUnlisted, excludedEntries, missingProbeSite, permittedItems,
                permittedChildren, sourceGroups, identities, permittedCauses, removals);
    }

    /** 返回仅更新计算状态后的副本，供客户端将已接收预览升格为终态。 */
    public ScenarioMeasurementDelta withEvaluationStatus(EvaluationStatus status) {
        return status == this.evaluationStatus ? this : new ScenarioMeasurementDelta(
                status, possibleUnlisted, excludedEntries, missingProbeSite, items, children, sourceGroups, identities, causes, removals);
    }

    /** 站点缺失只影响本次请求的联动提示，共享测量继续保留原始结果。 */
    public ScenarioMeasurementDelta withoutProbeSite() {
        return new ScenarioMeasurementDelta(evaluationStatus, possibleUnlisted, excludedEntries, true,
                items, children, sourceGroups, identities, causes, removals);
    }

    /** 比较两份测量的实际内容是否完全一致（忽略计算状态字段）。 */
    public boolean hasSameContent(ScenarioMeasurementDelta other) {
        return possibleUnlisted == other.possibleUnlisted
                && missingProbeSite == other.missingProbeSite
                && excludedEntries == other.excludedEntries
                && items.equals(other.items)
                && children.equals(other.children)
                && sourceGroups.equals(other.sourceGroups)
                && identities.equals(other.identities)
                && causes.equals(other.causes)
                && removals.equals(other.removals);
    }

    /** 汇总主展示证据，覆盖与参考来源对联合测量采用相同口径。 */
    public List<Probability> displayProbabilities() {
        List<Probability> readings = new ArrayList<>();
        items.values().forEach(item -> readings.add(item.probability().primaryReading()));
        children.values().forEach(child -> readings.add(child.probability().primaryReading()));
        sourceGroups.values().forEach(group -> readings.add(group.primaryReading()));
        identities.values().forEach(identity -> readings.add(identity.primaryReading()));
        return readings;
    }

    /** 目录概率概览使用发布的测量覆盖范围。 */
    public String coverage(boolean candidatesComplete) {
        if (evaluationStatus != EvaluationStatus.COMPLETE) return "";
        var probabilities = displayProbabilities();
        boolean candidatesUnknown = excludedEntries || possibleUnlisted || !candidatesComplete;
        if (probabilities.isEmpty()) return candidatesUnknown ? "unknown" : "empty";
        boolean numeric = probabilities.stream().anyMatch(value -> value.upperBound() >= 0 || value instanceof Probability.Baseline);
        if (!numeric) return "unknown";
        boolean incomplete = probabilities.stream().anyMatch(value -> value.upperBound() < 0 || value instanceof Probability.Interval);
        return incomplete || candidatesUnknown ? "partial" : "full";
    }
}
