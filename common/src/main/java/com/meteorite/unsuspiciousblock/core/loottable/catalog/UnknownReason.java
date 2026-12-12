package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import org.jetbrains.annotations.Nullable;

/** 阻碍当前场景得出单点概率的成因。 */
public enum UnknownReason {
    /** 未被任何代表场景覆盖：可能需要预置列表之外的条件或输入。 */
    UNCOVERED,
    /** 规则无法解析：条件或函数引用了该表 paramSet 不允许的参数。 */
    UNPARSED,
    /** 当前输入尚无测量，可处于未请求或排队计算状态。 */
    NOT_SIMULATED,
    /** 计算失败（模拟抛异常或注册表中没有该表）；不自动重试，等下次数据包重载。 */
    SIMULATION_FAILED,
    /** 当前规则含有可达的未建模操作。 */
    UNSUPPORTED_EXECUTION,
    /** 求值工作量超过上限。 */
    BUDGET_EXHAUSTED,
    /** 概率依赖尚未取得的世界事实。 */
    WORLD_FACT,
    /** 地图的结构搜索结果依赖未指定的地点事实。 */
    EXPLORATION_MAP,
    /** 等级附魔的随机选择尚未解析到当前物品签名。 */
    ENCHANTMENT_LEVELS,
    /** 已知随机路径只提供触发率上界。 */
    BOUNDED_TRIGGER,
    /** 当前签发的世界条件没有相容环境。 */
    NO_REACHABLE_ENVIRONMENT,
    /** 同一场景的可达地点有不同的概率边界。 */
    ENVIRONMENT_RANGE,
    /** 已建模的装备路径仍取决于玩家状态或技能触发率。 */
    PLAYER_STATE,
    /** 可达的未建模修改器可能改变当前目标。 */
    UNMODELED_MODIFIER,
    /** 只观察到了修改器当步新增，尚无终点证据。 */
    STEP_ONLY,
    /** 条件试探需要未绑定的输入或受限世界访问。 */
    MISSING_INPUT;

    private boolean isRandomCause() {
        return this == ENCHANTMENT_LEVELS || this == BOUNDED_TRIGGER;
    }

    /** 合并求值缺口。存在事实或执行缺口时，优先报告该缺口。 */
    public static @Nullable UnknownReason limitingCause(@Nullable UnknownReason first, @Nullable UnknownReason second) {
        if (first == null) return second;
        if (second == null) return first;
        if (second == UNMODELED_MODIFIER) return second;
        return first.isRandomCause() ? second : first;
    }
}
