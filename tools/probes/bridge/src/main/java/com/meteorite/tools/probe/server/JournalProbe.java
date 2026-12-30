package com.meteorite.tools.probe.server;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableBlockEntityScanState;
import com.meteorite.unsuspiciousblock.core.blockentity.PendingJournalHost;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogHandler;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogNotePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogRetentionPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogRetentionPayload.Action;
import com.meteorite.unsuspiciousblock.core.world.JournalLogStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 在服务端主线程观察笔记和扫描宿主，提供用例所需的显式写入。 */
public final class JournalProbe {
    private static final String LIFETIME_ENTRY_COUNT = "lifetime_entry_count";

    private JournalProbe() {}

    /** 读取玩家笔记进度和指定表的服务端日志。 */
    public static String journal(ServerPlayer player, ResourceLocation id) {
        var state = ArchaeologyJournalStateHolder.getState(player);
        var result = JournalSnapshot.progress(state, id);
        var logs = JournalLogStorage.getPlayerState(player.serverLevel().getServer(), player.getUUID());
        var history = logs.getTable(id);
        if (history != null) {
            Map<String, String> sources = new LinkedHashMap<>();
            history.getLifetimeSourceCounts().forEach((key, count) -> sources.put(key.toString(), count.toString()));
            // getTotalEntryCount 只统计保留窗口内的日志，跨裁剪的累计值保存在存档中。
            long lifetime = history.toTag().getLong(LIFETIME_ENTRY_COUNT);
            result.put("history", Map.of("retentionLimit", history.getRetentionLimit(),
                    "effectiveRetentionLimit", history.getEffectiveRetentionLimit(),
                    "lifetimeEntryCount", Long.toString(lifetime),
                    "lifetimeSourceCounts", sources,
                    "firstUnlock", JournalSnapshot.firstUnlock(history.getFirstUnlockedGameTime(),
                            history.getFirstUnlockedDayTime(), history.getFirstUnlockLootSource())));
            result.put("logs", JournalSnapshot.entries(history.getEntries()));
        }
        return JournalSnapshot.json(result);
    }

    /** 用生产处理器为指定日志写入夹具注记。 */
    public static void annotate(ServerPlayer player, ResourceLocation id, String entry, String text) {
        JournalLogHandler.handleUpdateNote(player, new UpdateJournalLogNotePayload(
                UUID.randomUUID(), id, UUID.fromString(entry), text));
    }

    /** 通过生产处理器准备重启恢复用的注记和保留上限。 */
    public static String prepareRestartMetadata(ServerPlayer player, ResourceLocation id, String entry) {
        annotate(player, id, entry, "Probe recovery note");
        JournalLogHandler.handleUpdateRetention(player, new UpdateJournalLogRetentionPayload(
                UUID.randomUUID(), id, Action.SET_LIMIT, 7));
        return journal(player, id);
    }

    /** 安装扫描夹具的物品并同步玩家背包。 */
    public static void equipScan(ServerPlayer player) {
        var inventory = player.getInventory();
        inventory.clearContent();
        inventory.selected = 0;
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.SUSPICIOUS_READER));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(ModItems.ARCHAEOLOGICAL_SHOVEL));
        inventory.setItem(1, new ItemStack(ModItems.ARCHAEOLOGY_JOURNAL));
        player.inventoryMenu.broadcastChanges();
    }

    /** 读取实际宿主的扫描授权、待定日志和剩余物品。 */
    public static String scanBlock(ServerPlayer player, BlockPos pos) {
        var block = player.serverLevel().getBlockEntity(pos);
        if (block == null) return "null";
        var scanner = (BrushableBlockEntityScanState) block;
        return JournalSnapshot.json(Map.of("scanned", scanner.unsuspiciousblock$isScanner(player.getUUID()),
                "count", scanner.unsuspiciousblock$getItem().getCount(), "pending",
                block instanceof PendingJournalHost host && host.unsuspiciousblock$pendingJournal().current() != null));
    }
}
