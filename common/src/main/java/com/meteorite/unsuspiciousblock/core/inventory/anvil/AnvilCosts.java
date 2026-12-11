package com.meteorite.unsuspiciousblock.core.inventory.anvil;

/** 实际铁砧结算中的经验等级费用和分项。 */
public record AnvilCosts(int total, long priorWork, int rename, int repair, int enchantments) {
    /** 总价限制一类的结算调整，以带符号等级表示。 */
    public long adjustment() {
        return total - (priorWork + rename + repair + enchantments);
    }
}
