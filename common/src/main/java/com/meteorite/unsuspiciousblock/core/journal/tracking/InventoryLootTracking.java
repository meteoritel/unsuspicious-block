package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry.GameTimestamp;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation.MergeAcquisition;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootCounts;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalStateHandler;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 将来源及余量附在实际库存上，个人取得记录由考古笔记持有。 */
public final class InventoryLootTracking {
    private static final String GENERATION = "unsuspiciousblock_inventory_generation";

    private final Runnable changed;
    private final ContainerLootTracking contents;
    private @Nullable UUID generation;

    public InventoryLootTracking(Runnable changed) {
        this.changed = changed;
        this.contents = new ContainerLootTracking(changed);
    }

    /** 库存来源可在新版扫描授权及正常世界重载之间比较。 */
    public @Nullable UUID generation() {
        return generation;
    }

    /** 扫描未收录的战利品也需要识别其原始库存。 */
    public UUID bindGeneration() {
        if (generation == null) {
            generation = UUID.randomUUID();
            changed.run();
        }
        return generation;
    }

    /** 迁入旧扫描的来源时，调用方已核对扫描者、根表和实际槽位。 */
    public void adoptScannedSource(ResourceLocation table, ExcavationLogEntry source) {
        contents.pending().stage(source);
        contents.track(table, source.expectedLoot());
        generation = source.entryId();
        changed.run();
    }

    /** 旧方块待定日志仅在库存本身还没有来源时才可迁入。 */
    public boolean hasSource() {
        return contents.pending().current() != null;
    }

    /** 保留填入库存的根表物品，以及已按最终库存校正的子表结果。 */
    public void stage(Container inventory, LootSession.Commit commit, ExcavationLogEntry source) {
        contents.pending().stage(source, commit.discoveredLoot());
        contents.track(commit.rootContext().rootTableId(), commit.finalItemCounts());
        contents.bindSlots(inventory, commit.attributedStacks());
        generation = source.entryId();
        changed.run();
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Inventory loot staged: trace={} inventory={} table={} pos={} signatures={}",
                    Constants.LOG_TAG, commit.rootContext().traceId(), generation, contents.table(),
                    commit.rootContext().pos(), remaining().size());
        }
    }

    Map<String, Integer> currentCounts(Container inventory) {
        return contents.currentCounts(inventory);
    }

    public Map<String, Integer> remaining() {
        return contents.remaining();
    }

    /** 菜单校准只缩减余量。过期后仍保留扫描识别所需的库存 ID。 */
    public void reconcileMenu(Container inventory, long gameTime) {
        ExcavationLogEntry source = contents.pending().current();
        if (source == null) return;
        long timeout = ServerLootTableConfigManager.effectiveSettings().timeoutTicks();
        if (gameTime - source.createdGameTime() > timeout) {
            contents.clear();
        } else {
            contents.reconcile(inventory);
        }
    }

    /** 刷拭或铲取消耗原始槽位，精掘、拆栈及实际交付决定取得量。 */
    public void acquireBrushLoot(ServerPlayer player, int slot, ItemStack original, int deliveredCount) {
        ResourceLocation rootTable = contents.table();
        ExcavationLogEntry source = contents.pending().current();
        if (rootTable == null || source == null) {
            if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Inventory brush acquisition skipped: inventory={} player={} table={} reason=no_source",
                        Constants.LOG_TAG, generation, player.getUUID(), rootTable);
            }
            return;
        }
        var shares = intersect(contents.removeBrushSlot(slot, original), remaining());
        var acquired = LootCounts.confirmedDelivery(shares, original.getCount(), deliveredCount);
        if (!acquired.isEmpty()) {
            recordAcquisition(player, rootTable, source, acquired);
        }
        shares.forEach(contents::consume);
    }

    /** 只消费原始库存的待领取余量，并把本次取得量记到领取者名下。 */
    public void acquire(ServerPlayer player, Map<String, Integer> acquired) {
        ResourceLocation rootTable = contents.table();
        ExcavationLogEntry source = contents.pending().current();
        if (rootTable == null || source == null) {
            if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Inventory menu acquisition skipped: inventory={} player={} table={} reason=no_source",
                        Constants.LOG_TAG, generation, player.getUUID(), rootTable);
            }
            return;
        }
        Map<String, Integer> actual = intersect(acquired, remaining());
        if (actual.isEmpty()) return;
        recordAcquisition(player, rootTable, source, actual);
        actual.forEach(contents::consume);
    }

    private void recordAcquisition(ServerPlayer player, ResourceLocation rootTable,
                                   ExcavationLogEntry source, Map<String, Integer> actual) {
        ArchaeologyJournalState state = ArchaeologyJournalStateHolder.getState(player);
        if (state == null) return;
        var level = player.serverLevel();
        GameTimestamp timestamp = new GameTimestamp(level.getGameTime(), level.getDayTime());
        Map<String, Integer> legacyActual = player.getUUID().equals(contents.owner()) ? source.actualLoot() : Map.of();
        List<ResourceLocation> tables = ArchaeologyLootRuntimeTracker.settlementTables(rootTable, source.tableStack());
        List<ResourceLocation> changedTables = new ArrayList<>();
        boolean stateChanged = false;
        try {
            for (ResourceLocation table : tables) {
                Map<String, Integer> found = contents.pending().discoveries().get(table);
                if (!rootTable.equals(table) && found == null) continue;
                boolean root = rootTable.equals(table);
                Map<String, Integer> tableLoot = root ? actual : attributedAcquisition(actual, source.expectedLoot(), found);
                if (tableLoot.isEmpty()) continue;
                if (state.unlockTable(table)) {
                    JournalLogHandler.recordFirstUnlock(player, table, source.lootSource(),
                            timestamp.gameTime(), timestamp.dayTime());
                    stateChanged = true;
                }
                stateChanged |= state.recordItemsAcquired(table, ArchaeologyLootRuntimeTracker.toSignatureCounts(tableLoot));
                JournalLogHandler.mergeAcquisition(player,
                        new MergeAcquisition(table, source.withActualLoot(tableLoot, timestamp),
                                root ? legacyActual : intersect(legacyActual, found)));
                changedTables.add(table);
            }
            if (stateChanged) {
                JournalStateHandler.syncState(player);
                ArchaeologyChallengeChecker.checkAndGrant(player, state);
                JournalCompletionRewardChecker.checkAndReward(player, state, changedTables);
            }
            if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Inventory loot settled: inventory={} table={} player={} signatures={} tables={} progress_changed={} table_ids={}",
                        Constants.LOG_TAG, generation, rootTable, player.getUUID(), actual.size(),
                        changedTables.size(), stateChanged, changedTables);
            }
        } catch (RuntimeException | Error failure) {
            Constants.LOG.error("{}Failed to record loot taken from inventory: table={} inventory={} player={}",
                    Constants.LOG_TAG, rootTable, generation, player.getUUID(), failure);
            throw failure;
        }
    }

    private static Map<String, Integer> intersect(Map<String, Integer> counts, Map<String, Integer> limits) {
        Map<String, Integer> result = new LinkedHashMap<>();
        counts.forEach((signature, count) -> {
            int kept = Math.min(count, limits.getOrDefault(signature, 0));
            if (kept > 0) result.put(signature, kept);
        });
        return result;
    }

    private Map<String, Integer> attributedAcquisition(Map<String, Integer> actual, Map<String, Integer> expected,
                                                        Map<String, Integer> found) {
        Map<String, Integer> result = new LinkedHashMap<>();
        Map<String, Integer> remaining = remaining();
        actual.forEach((signature, amount) -> {
            int removed = expected.getOrDefault(signature, 0) - remaining.getOrDefault(signature, 0);
            int attributed = Math.min(amount, found.getOrDefault(signature, 0) - Math.max(0, removed));
            if (attributed > 0) result.put(signature, attributed);
        });
        return result;
    }

    /** 保存到 Lootr 原有的库存 tag，沿用已有物品余量及日志来源字段。 */
    public void write(CompoundTag tag, HolderLookup.Provider registries) {
        contents.write(tag, registries);
        if (generation != null) tag.putUUID(GENERATION, generation);
    }

    /** 旧库存仍可从待定条目恢复其稳定 ID，旧记录的个人实得量带有原所有者。 */
    public void read(CompoundTag tag, HolderLookup.Provider registries) {
        contents.read(tag, registries);
        ExcavationLogEntry source = contents.pending().current();
        generation = tag.hasUUID(GENERATION) ? tag.getUUID(GENERATION) : source == null ? null : source.entryId();
    }
}
