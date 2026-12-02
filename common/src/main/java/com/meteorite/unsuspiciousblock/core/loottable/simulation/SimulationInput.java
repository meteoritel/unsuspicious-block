package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * 单次模拟输入：已勾选的环境条件 ID 列表（空表代表基准场景）与工具/幸运/附魔参数。
 */
public record SimulationInput(List<String> enabledConditions, List<String> disabledMods, ScenarioParams params,
                              Environment environment) {
    /** 区分汇总、手工场景及表签发的生成环境。 */
    public enum Environment { ALL, SPECIFIC, NATURAL }

    /** 兼容现有基准和手工场景入口。 */
    public SimulationInput(List<String> enabledConditions, List<String> disabledMods, ScenarioParams params) {
        this(enabledConditions, disabledMods, params,
                enabledConditions.isEmpty() ? Environment.ALL : Environment.SPECIFIC);
    }

    public SimulationInput {
        Objects.requireNonNull(enabledConditions, "enabledConditions");
        Objects.requireNonNull(params, "params");
        Objects.requireNonNull(environment, "environment");
        enabledConditions = canonicalize(enabledConditions);
        disabledMods = canonicalize(disabledMods);
    }

    /** 使用全部已签发模组。 */
    public SimulationInput(List<String> enabledConditions, ScenarioParams params) {
        this(enabledConditions, List.of(), params);
    }

    /** 是否为无条件覆盖且全开模组的场景。 */
    public boolean isBaseline() {
        return environment == Environment.ALL && enabledConditions.isEmpty() && disabledMods.isEmpty();
    }

    /** 该输入对应的稳定场景段落（{@code baseline} 或 {@code cond:<16位hex>}）。 */
    public String scenarioKey() {
        String segment = SimulationInputKey.scenarioSegment(enabledConditions, disabledMods);
        return switch (environment) {
            case ALL -> segment;
            case SPECIFIC -> segment + "+specific";
            case NATURAL -> segment + "+natural";
        };
    }

    /** 缓存与网络共用的完整规范输入键。 */
    public String key() {
        return SimulationInputKey.of(this);
    }

    /** 规范化已勾选条件：去重、过滤空白并按字典序排列。 */
    public static List<String> canonicalize(List<String> conditions) {
        if (conditions.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>(conditions.size());
        for (String condition : conditions) {
            if (condition != null && !condition.isBlank()) {
                unique.add(condition);
            }
        }
        return unique.stream().sorted(Comparator.naturalOrder()).toList();
    }
}
