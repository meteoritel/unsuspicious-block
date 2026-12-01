package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.List;
import java.util.function.UnaryOperator;

/** 同一资源代的有序规则与服务端线程的输入刷新入口。 */
public final class LootRuleCapture {
    private final List<LootModifierRule> rules;
    private final UnaryOperator<LootRuleCapture> refresh;

    public LootRuleCapture(List<LootModifierRule> rules) {
        this(rules, UnaryOperator.identity());
    }

    public LootRuleCapture(List<LootModifierRule> rules, UnaryOperator<LootRuleCapture> refresh) {
        this.rules = List.copyOf(rules);
        this.refresh = refresh;
    }

    public List<LootModifierRule> rules() {
        return rules;
    }

    /** 仅在服务端线程调用。输入未变化时返回原捕获结果。 */
    public LootRuleCapture refresh() {
        return refresh.apply(this);
    }
}
