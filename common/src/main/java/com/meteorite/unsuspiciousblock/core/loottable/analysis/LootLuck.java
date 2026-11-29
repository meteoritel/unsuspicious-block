package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import net.minecraft.util.Mth;

/** 原版战利品池共享的幸运数值规则。 */
public final class LootLuck {
    private LootLuck() {}

    /** 返回进入候选竞争的有效权重。 */
    public static int weight(int weight, int quality, float luck) {
        return Math.max(0, Mth.floor(weight + quality * luck));
    }

    /** 返回奖励抽数，负值会抵消基础抽数。 */
    public static int bonusRolls(float bonus, float luck) {
        return Mth.floor(bonus * luck);
    }

    /** 返回原版实际执行的抽取次数。 */
    public static int rolls(int base, int bonus) {
        return Math.max(0, base + bonus);
    }
}
