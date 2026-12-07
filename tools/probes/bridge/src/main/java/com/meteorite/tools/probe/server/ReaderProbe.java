package com.meteorite.tools.probe.server;

import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.item.SuspiciousReaderItem;
import net.minecraft.server.level.ServerPlayer;

/** 阅读器截图使用的服务端装备夹具。 */
public final class ReaderProbe {
    private ReaderProbe() {}

    /** 清空背包并装备指定扫描等级的阅读器，供实际扫描输入使用。 */
    public static void equip(ServerPlayer player, int scanLevel) {
        var reader = ModItems.SUSPICIOUS_READER.getDefaultInstance();
        SuspiciousReaderItem.setScanLevel(reader, scanLevel);
        var inventory = player.getInventory();
        inventory.clearContent();
        inventory.selected = 0;
        inventory.setItem(0, reader);
        player.inventoryMenu.broadcastChanges();
    }
}
