package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * 单次模拟输入，包含环境口径、已勾选条件、排除模组与工具/幸运/附魔参数。
 */
public record SimulationInput(List<String> enabledConditions, List<String> disabledMods, ScenarioParams params,
                              Environment environment) {
    /** 汇总场景按选择限定范围，自然场景使用生成地，具体场景绑定代表世界与前提。 */
    public enum Environment { ALL, NATURAL, CONCRETE }

    /** 未指定环境口径时，仅由勾选条件限定范围。 */
    public SimulationInput(List<String> enabledConditions, List<String> disabledMods, ScenarioParams params) {
        this(enabledConditions, disabledMods, params, Environment.ALL);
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

    /** 生成稳定的场景段落，自然生成地另加后缀以区分预设。 */
    public String scenarioKey() {
        String segment = SimulationInputKey.scenarioSegment(enabledConditions, disabledMods);
        return switch (environment) {
            case ALL -> segment;
            case NATURAL -> segment + "+natural";
            case CONCRETE -> segment + "+concrete";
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
