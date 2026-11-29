package com.meteorite.unsuspiciousblock.core.loottable.catalog;

/**
 * 「未知」的成因——{@link Probability.Unknown} 区分规则与计算状态，
 * 只有把原因分开，tooltip 才能如实说明"为什么这里是一个问号"（决策 36）。
 * <p>
 * 分工：{@link #UNCOVERED} 与静态可适用性有关；{@link #UNPARSED} 与规则本身不可用有关；
 * 其余是纯粹的"计算状态"（尚未请求 / 计算失败），与静态结构无关。
 */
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
    WORLD_FACT
}
