package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;

import java.util.Objects;
import java.util.Collection;
import java.util.Set;

/**
 * 战利品表中可由玩家自由勾选的单个原子场景条件。
 *
 * @param id        条件的确定性语义身份键（{@code ConditionIdentity.key()}）
 * @param condition 条件静态分析描述（含本地化文本与保真度元数据）
 */
public record ConditionOption(String id, LootConditionInfo condition, Set<String> owners) {
    /** 原表或不可分离规则的归属，始终参与计算。 */
    public static final String TABLE = "";
    private static final String NEGATED_SUFFIX = "/outside";

    /** 返回此条件的显式反向选项 ID。 */
    public static String negativeId(String id) {
        return id + NEGATED_SUFFIX;
    }

    /** 同一地点条件的肯定和否定选项互斥。 */
    public static String oppositeId(String id) {
        return id.endsWith(NEGATED_SUFFIX) ? id.substring(0, id.length() - NEGATED_SUFFIX.length()) : negativeId(id);
    }

    /** 地点条件限定代表环境中的维度、群系或相关坐标事实。 */
    public boolean location() {
        return condition.semantics() instanceof Controlled(var control) && control == Controlled.Control.LOCATION;
    }

    /** 当前选项是否显式选择条件为假。 */
    public boolean inverted() {
        return id.endsWith(NEGATED_SUFFIX);
    }

    /** 共享条件在任一归属仍参与计算时保持有效。 */
    public boolean active(Collection<String> disabledMods) {
        return !disabledMods.containsAll(owners);
    }

    /** 返回当前场景在该前提下的赋值。 */
    public Boolean outcome(Collection<String> enabled) {
        return ((Controlled) condition.semantics()).outcome(enabled.contains(id), enabled.contains(negativeId(id)));
    }

    /** 返回场景赋值，具体场景中的独立前提默认关闭。 */
    public Boolean outcome(Collection<String> enabled, Environment environment) {
        return scenarioOutcome((Controlled) condition.semantics(), enabled.contains(id),
                enabled.contains(negativeId(id)), environment);
    }

    static Boolean scenarioOutcome(Controlled controlled, boolean positive, boolean negative, Environment environment) {
        Boolean outcome = controlled.outcome(positive, negative);
        return outcome == null && environment == Environment.CONCRETE ? Boolean.FALSE : outcome;
    }

    /** 切换复选框，三态前提按默认、满足、不满足轮换。 */
    public void cycle(Set<String> enabled) {
        var controlled = (Controlled) condition.semantics();
        if (!controlled.explicit()) {
            if (!enabled.add(id)) enabled.remove(id);
            return;
        }
        String negative = negativeId(id);
        if (enabled.remove(negative)) return;
        if (enabled.remove(id) || Boolean.TRUE.equals(controlled.outcome(false, false))) enabled.add(negative);
        else enabled.add(id);
    }

    public ConditionOption {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Condition option ID must not be blank");
        }
        Objects.requireNonNull(condition, "condition");
        owners = Set.copyOf(owners);
        if (owners.isEmpty()) throw new IllegalArgumentException("A scenario condition must have an owner");
    }
}
