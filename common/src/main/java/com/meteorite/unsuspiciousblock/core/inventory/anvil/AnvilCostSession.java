package com.meteorite.unsuspiciousblock.core.inventory.anvil;

import com.meteorite.unsuspiciousblock.core.inventory.CarriedItems;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncAnvilCostsPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncAnvilCostsPayload.Quote;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AnvilMenu;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/** 以铁砧菜单实例为生命周期，持有结算快照与最近一次已发送状态。 */
public final class AnvilCostSession {
    private @Nullable Quote current;
    private @Nullable Quote sent;

    /** 新一轮服务端结算开始，提前返回的路径也会清除旧报价。 */
    public void clear() {
        current = null;
    }

    /** 保存服务端计费已经完成的本次结果及对应输入。 */
    public void capture(AnvilMenu menu, AnvilCosts costs) {
        current = new Quote(
                menu.getSlot(AnvilMenu.INPUT_SLOT).getItem().copy(),
                menu.getSlot(AnvilMenu.ADDITIONAL_SLOT).getItem().copy(),
                menu.getSlot(AnvilMenu.RESULT_SLOT).getItem().copy(),
                costs
        );
    }

    /** 将同一个菜单的下行快照应用到客户端菜单实例。 */
    public void receive(@Nullable Quote quote) {
        current = quote;
    }

    /** 给当前客户端槽位提供经匹配的费用。 */
    public @Nullable AnvilCosts costsFor(AnvilMenu menu) {
        if (current == null) {
            return null;
        }
        int total = current.costs().total();
        int menuCost = menu.getCost();
        // 1.21.1 的菜单 DataSlot 跨网络时使用有符号短整数。
        boolean sameTotal = menuCost == total || menuCost == (short) total;
        return sameTotal && current.matchesSlots(menu) ? current.costs() : null;
    }

    /** 原生菜单广播之后，将可揭示的报价及其撤销同步给菜单持有者。 */
    public void sync(ServerPlayer player, AnvilMenu menu) {
        Quote visible = current;
        if (visible != null && (visible.costs().total() != menu.getCost() || !visible.matchesSlots(menu)
                || !CarriedItems.isPresent(player, ModItems.EYE_OF_CAT))) {
            visible = null;
        }
        if (visible == sent) {
            return;
        }
        Services.NETWORK.sendAnvilCosts(player, new SyncAnvilCostsPayload(menu.containerId, Optional.ofNullable(visible)));
        sent = visible;
    }
}
