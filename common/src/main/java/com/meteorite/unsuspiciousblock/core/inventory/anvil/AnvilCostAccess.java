package com.meteorite.unsuspiciousblock.core.inventory.anvil;

/** 由铁砧菜单持有本次会话的费用快照。 */
public interface AnvilCostAccess {
    /** 取得菜单实例对应的费用状态。 */
    AnvilCostSession unsuspiciousblock$anvilCosts();
}
