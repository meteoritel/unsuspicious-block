package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.journal.tracking.MenuTrackingSnapshot.ContainerBeforeClick;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 容器菜单追踪快照服务。
 * 实现"打开容器前快照 → 打开容器后核对"的两阶段追踪模式：
 * 点击菜单前捕获玩家背包与光标中相关物品的计数，点击/关闭后通过增量结算真正进入背包的战利品。
 */
public final class MenuTrackingSnapshotService {
    private MenuTrackingSnapshotService() {
    }

    /** 单次服务端点击所见的 Lootr 库存及玩家物品；点击完成后即弃用。 */
    public record GeneratedInventoryClick(
            List<InventoryBeforeClick> inventories, Map<ResourceLocation, Integer> playerCounts) {
    }

    /** 同一份库存点击前的签名数量。 */
    public record InventoryBeforeClick(GeneratedLootInventory inventory, Map<String, Integer> counts) {
    }

    /** 只为当前菜单中仍分配给玩家的库存记录来源槽位。 */
    public static @Nullable GeneratedInventoryClick captureGeneratedInventories(
            ServerPlayer player, Collection<Container> roots, ItemStack carried) {
        List<InventoryBeforeClick> inventories = new ArrayList<>();
        for (Container root : roots) {
            if (!(root instanceof GeneratedLootInventory inventory)
                    || !inventory.unsuspiciousblock$isCurrentInventory(player)) continue;
            InventoryLootTracking tracking = inventory.unsuspiciousblock$inventoryLoot();
            if (tracking.remaining().isEmpty()) continue;
            tracking.reconcileMenu(inventory, player.serverLevel().getGameTime());
            var counts = tracking.currentCounts(inventory);
            if (!counts.isEmpty()) inventories.add(new InventoryBeforeClick(inventory, counts));
        }
        if (inventories.isEmpty()) return null;
        return new GeneratedInventoryClick(inventories, playerCounts(player.getInventory(), carried));
    }

    /** 领取由库存的来源减量与玩家实际增量共同确认。 */
    public static void settleGeneratedInventories(ServerPlayer player, GeneratedInventoryClick click, ItemStack carried) {
        var gain = gained(player, carried, click.playerCounts());
        long gameTime = player.serverLevel().getGameTime();
        for (InventoryBeforeClick before : click.inventories()) {
            GeneratedLootInventory inventory = before.inventory();
            if (!inventory.unsuspiciousblock$isCurrentInventory(player)) continue;
            var tracking = inventory.unsuspiciousblock$inventoryLoot();
            var acquired = take(before.counts(), tracking.currentCounts(inventory), tracking.remaining(), gain);
            if (!acquired.isEmpty()) tracking.acquire(player, acquired);
            tracking.reconcileMenu(inventory, gameTime);
        }
    }

    /** 关闭菜单只校准仍归该玩家或队伍的实际库存。 */
    public static void reconcileGeneratedInventories(ServerPlayer player, Collection<Container> roots) {
        long gameTime = player.serverLevel().getGameTime();
        for (Container root : roots) {
            if (root instanceof GeneratedLootInventory inventory && inventory.unsuspiciousblock$isCurrentInventory(player)) {
                inventory.unsuspiciousblock$inventoryLoot().reconcileMenu(inventory, gameTime);
            }
        }
    }

    /** 捕获实际库存的来源份额与玩家所持物品，不从玩家背包猜测注入来源。 */
    public static @Nullable MenuTrackingSnapshot captureMenuTrackingSnapshot(ServerPlayer player,
                                                                              Collection<Container> roots,
                                                                              ItemStack carried) {
        long time = player.serverLevel().getGameTime();
        long timeout = ServerLootTableConfigManager.effectiveSettings().timeoutTicks();
        var containers = new ArrayList<ContainerBeforeClick>();
        for (var container : ContainerTrackingService.collectOwnTrackedContainers(player, roots, time, timeout)) {
            var counts = container.unsuspiciousblock$tracking().currentCounts(container);
            if (!counts.isEmpty()) containers.add(new ContainerBeforeClick(container, counts));
        }
        return containers.isEmpty() ? null : new MenuTrackingSnapshot(containers, playerCounts(player.getInventory(), carried));
    }

    /** 菜单结算保留来源槽位的签名并按玩家净增量限额。 */
    public static boolean applyMenuTrackingSnapshot(ServerPlayer player, MenuTrackingSnapshot snapshot, ItemStack carried) {
        var gain = gained(player, carried, snapshot.playerCounts());
        var level = player.serverLevel();
        boolean updated = false;
        for (var before : snapshot.containers()) {
            var container = before.container();
            var tracking = container.unsuspiciousblock$tracking();
            var table = tracking.table();
            if (table == null) continue;
            var acquired = take(before.counts(), tracking.currentCounts(container), tracking.remaining(), gain);
            if (!acquired.isEmpty()) {
                tracking.acquire(player, table, acquired, level.getGameTime(), level.getDayTime());
                updated = true;
            }
            tracking.reconcile(container);
            if (tracking.remaining().isEmpty() && !acquired.isEmpty()) {
                container.unsuspiciousblock$clearAllTrackingState();
            }
        }
        return updated;
    }

    private static Map<ResourceLocation, Integer> gained(ServerPlayer player, ItemStack carried,
                                                           Map<ResourceLocation, Integer> before) {
        var after = playerCounts(player.getInventory(), carried);
        after.replaceAll((item, count) -> count - before.getOrDefault(item, 0));
        return after;
    }

    private static Map<ResourceLocation, Integer> playerCounts(Inventory inventory, ItemStack carried) {
        Map<ResourceLocation, Integer> counts = new LinkedHashMap<>();
        count(counts, carried);
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            count(counts, inventory.getItem(slot));
        }
        return counts;
    }

    private static void count(Map<ResourceLocation, Integer> counts, ItemStack stack) {
        if (!stack.isEmpty()) {
            counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()), stack.getCount(), Integer::sum);
        }
    }

    private static Map<String, Integer> take(Map<String, Integer> before, Map<String, Integer> after,
                                             Map<String, Integer> remaining, Map<ResourceLocation, Integer> gain) {
        Map<String, Integer> acquired = new LinkedHashMap<>();
        for (var entry : before.entrySet()) {
            var signature = LootResultSignature.fromStoredKey(entry.getKey());
            if (signature == null) continue;
            int removed = entry.getValue() - after.getOrDefault(entry.getKey(), 0);
            int available = Math.min(remaining.getOrDefault(entry.getKey(), 0), gain.getOrDefault(signature.itemId(), 0));
            int taken = Math.min(removed, available);
            if (taken <= 0) continue;
            acquired.put(entry.getKey(), taken);
            gain.merge(signature.itemId(), -taken, Integer::sum);
        }
        return acquired;
    }
}
