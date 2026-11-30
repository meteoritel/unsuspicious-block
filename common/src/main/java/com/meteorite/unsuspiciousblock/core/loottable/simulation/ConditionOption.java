package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;

import java.util.Objects;

/**
 * 战利品表中可由玩家自由勾选的单个原子场景条件。
 *
 * @param id        条件的确定性语义身份键（{@code ConditionIdentity.key()}）
 * @param condition 条件静态分析描述（含本地化文本与保真度元数据）
 */
public record ConditionOption(String id, LootConditionInfo condition) {
    private static final String NEGATED_SUFFIX = "/outside";

    /** 返回此条件的显式反向选项 ID。 */
    public static String negativeId(String id) {
        return id + NEGATED_SUFFIX;
    }

    /** 同一地点条件的肯定和否定选项互斥。 */
    public static String oppositeId(String id) {
        return id.endsWith(NEGATED_SUFFIX) ? id.substring(0, id.length() - NEGATED_SUFFIX.length()) : negativeId(id);
    }

    /** 当前选项是否显式选择条件为假。 */
    public boolean inverted() {
        return id.endsWith(NEGATED_SUFFIX);
    }

    public ConditionOption {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("条件选项 id 不可为空");
        }
        Objects.requireNonNull(condition, "condition");
    }
}
