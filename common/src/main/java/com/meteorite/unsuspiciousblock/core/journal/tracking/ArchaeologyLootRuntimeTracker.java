package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.ChildCall;
import com.meteorite.unsuspiciousblock.core.journal.tracking.event.LootTrackingEvents;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootCounts;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalStateHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
/**
 * 考古战利品运行时追踪器——服务端核心业务逻辑入口。
 * 负责：战利品解锁、日志条目创建与更新、签名解析与转换。
 * 战利品发现事件由 {@link LootTrackingEvents} 发布，
 * 容器追踪生命周期由 {@link ContainerTrackingService} 承载，
 * 菜单快照机制由 {@link MenuTrackingSnapshotService} 承载。
 */
public final class ArchaeologyLootRuntimeTracker {
    private ArchaeologyLootRuntimeTracker() {
    }

    // 一次性应用聚合会话中每个表的发现结果；根表计数已由 LootSession 使用最终结果校正
    public static void unlockSession(LootSession.Commit commit, boolean recordItemCounts) {
        ServerPlayer player = commit.rootContext().player();
        ArchaeologyJournalState state = ArchaeologyJournalStateHolder.getState(player);
        if (state == null) {
            return;
        }

        boolean changed = false;
        for (ResourceLocation tableId : settlementTables(commit.rootContext().rootTableId(), commit.tableStack())) {
            Map<String, Integer> discovery = commit.discoveredLoot().get(tableId);
            if (discovery == null) continue;
            List<LootResultSignature> signatures = toSignatures(discovery);
            if (!recordItemCounts) {
                signatures = signatures.stream().filter(signature -> signature.similarInjectionSource() == null).toList();
            }
            Map<LootResultSignature, Integer> signatureCounts = recordItemCounts
                    ? toSignatureCounts(discovery)
                    : Map.of();
            boolean tableChanged = state.unlockTable(tableId);
            tableChanged |= state.unlockItems(tableId, signatures);
            if (recordItemCounts && !signatureCounts.isEmpty()) {
                tableChanged |= state.recordItemsAcquired(tableId, signatureCounts);
            }
            changed |= tableChanged;
        }
        if (changed) {
            JournalStateHandler.syncState(player);
        }
    }

    // 为立即结算的会话创建最终日志；物品获得计数已在 unlockSession 中批量更新
    public static void recordCompletedSession(LootSession.Commit commit) {
        Map<String, Integer> normalizedLoot = LootCounts.normalize(commit.finalItemCounts());
        if (normalizedLoot.isEmpty()) {
            return;
        }
        LootTrackingContext trackingContext = commit.rootContext();
        ServerPlayer player = trackingContext.player();
        ServerLevel level = player.serverLevel();
        ExcavationLogEntry.ExcavationContext context = new ExcavationLogEntry.ExcavationContext(
                level.dimension().location(), trackingContext.sourceBlockId(),
                WorldContextResolver.resolveStructureId(level, trackingContext.pos()),
                WorldContextResolver.resolveBiomeId(level, trackingContext.pos()), trackingContext.pos());
        ExcavationLogEntry.GameTimestamp timestamp = new ExcavationLogEntry.GameTimestamp(
                Math.max(0L, trackingContext.gameTime()), Math.max(0L, trackingContext.dayTime()));
        ExcavationLogEntry entry = new ExcavationLogEntry(UUID.randomUUID(), trackingContext.lootSource(), context,
                timestamp, timestamp, normalizedLoot, normalizedLoot, "", commit.tableStack());
        upsertForTrackedTables(player, trackingContext.rootTableId(), entry, commit.discoveredLoot(), null);
    }

    @Nullable
    // 从聚合会话创建待定日志，保留本次发现的完整表链路
    public static ExcavationLogEntry createPendingEntry(LootSession.Commit commit) {
        LootTrackingContext context = commit.rootContext();
        return createPendingEntry(context.player(), context.lootSource(), context.sourceBlockId(), context.pos(),
                commit.finalItemCounts(), context.gameTime(), context.dayTime(), commit.tableStack());
    }

    @Nullable
    private static ExcavationLogEntry createPendingEntry(ServerPlayer player, LootSourceType lootSource,
                                                         @Nullable ResourceLocation sourceBlockId, BlockPos pos,
                                                         Map<String, Integer> expectedLoot,
                                                         long gameTime, long dayTime,
                                                         @Nullable List<ResourceLocation> tableStack) {
        Map<String, Integer> normalizedExpectedLoot = LootCounts.normalize(expectedLoot);
        if (normalizedExpectedLoot.isEmpty()) {
            return null;
        }
        ServerLevel level = player.serverLevel();
        ExcavationLogEntry.ExcavationContext context = new ExcavationLogEntry.ExcavationContext(
                level.dimension().location(), sourceBlockId, WorldContextResolver.resolveStructureId(level, pos), WorldContextResolver.resolveBiomeId(level, pos), pos);
        ExcavationLogEntry.GameTimestamp timestamp = new ExcavationLogEntry.GameTimestamp(
                Math.max(0L, gameTime), Math.max(0L, dayTime));
        return new ExcavationLogEntry(UUID.randomUUID(), lootSource, context,
                timestamp, timestamp, normalizedExpectedLoot, Map.of(), "", tableStack);
    }

    @Nullable
    // 将刷拭宿主的单栈来源份额应用到已交付数量
    public static ExcavationLogEntry applyPendingLoot(ServerPlayer player, ResourceLocation tableId,
                                                      @Nullable ExcavationLogEntry pendingEntry,
                                                      Map<ResourceLocation, Map<String, Integer>> discoveries,
                                                      ItemStack original, int deliveredCount,
                                                      long gameTime, long dayTime) {
        if (pendingEntry == null || deliveredCount <= 0) {
            return pendingEntry;
        }
        var actual = LootCounts.confirmedDelivery(pendingEntry.expectedLoot(), original.getCount(), deliveredCount);
        return applyPendingLoot(player, tableId, pendingEntry, discoveries, actual, gameTime, dayTime);
    }

    @Nullable
    // 将实际获取物品应用到待定日志条目（批量版本），同时更新日记状态
    public static ExcavationLogEntry applyPendingLoot(ServerPlayer player, ResourceLocation tableId,
                                                      @Nullable ExcavationLogEntry pendingEntry,
                                                      Map<ResourceLocation, Map<String, Integer>> discoveries,
                                                      Map<String, Integer> actualLoot,
                                                      long gameTime, long dayTime) {
        Map<String, Integer> normalizedActualLoot = LootCounts.normalize(actualLoot);
        if (normalizedActualLoot.isEmpty()) {
            return pendingEntry;
        }

        if (pendingEntry == null) {
            // 仅有物品获取记录但无待定条目，只更新日记进度状态
            if (ArchaeologyJournalServerCatalog.tracked(tableId)) {
                JournalLogRecorder.recordItemsAcquired(player, tableId,
                        canonicalizeSignatureCounts(tableId, toSignatureCounts(normalizedActualLoot)));
            }
            return null;
        }

        ExcavationLogEntry updatedEntry = pendingEntry.withActualLootMerged(normalizedActualLoot, gameTime, dayTime);
        upsertForTrackedTables(player, tableId, updatedEntry, discoveries, pendingEntry.actualLoot());
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Pending loot merged: pending={} table={} player={} signatures={} tables={}",
                    Constants.LOG_TAG, updatedEntry.entryId(), tableId, player.getUUID(),
                    normalizedActualLoot.size(), settlementTables(tableId, updatedEntry.tableStack()).size());
        }
        return updatedEntry;
    }

    // 仅将待定条目的当前状态写入日志；实际获得计数已在 applyPendingLoot 的增量阶段处理
    public static void finalizePendingEntry(ServerPlayer player, ResourceLocation tableId,
                                            @Nullable ExcavationLogEntry pendingEntry,
                                            Map<ResourceLocation, Map<String, Integer>> discoveries) {
        if (pendingEntry != null) {
            upsertForTrackedTables(player, tableId, pendingEntry, discoveries, null);
        }
    }

    // 将同一条聚合日志写入根表及本次实际发现的所有已追踪子表
    private static void upsertForTrackedTables(ServerPlayer player, ResourceLocation fallbackTableId,
                                               ExcavationLogEntry entry,
                                               Map<ResourceLocation, Map<String, Integer>> discoveries,
                                               @Nullable Map<String, Integer> previouslyAcquired) {
        List<ResourceLocation> tableIds = settlementTables(fallbackTableId, entry.tableStack());
        Map<ResourceLocation, ExcavationLogEntry> entries = new LinkedHashMap<>();
        LinkedHashMap<ResourceLocation, Map<LootResultSignature, Integer>> acquiredByTable =
                new LinkedHashMap<>();
        for (ResourceLocation tableId : tableIds) {
            boolean root = tableId.equals(fallbackTableId);
            Map<String, Integer> expected = root ? entry.expectedLoot() : discoveries.get(tableId);
            if (expected == null) continue;
            Map<String, Integer> actual = root ? entry.actualLoot() : limitCounts(entry.actualLoot(), expected);
            entries.put(tableId, root ? entry : new ExcavationLogEntry(entry.entryId(), entry.lootSource(),
                    entry.context(), entry.created(), entry.lastUpdated(), expected, actual, entry.note(), entry.tableStack()));
            if (previouslyAcquired != null) {
                Map<String, Integer> delta = new LinkedHashMap<>();
                actual.forEach((signature, count) -> {
                    int added = count - previouslyAcquired.getOrDefault(signature, 0);
                    if (added > 0) delta.put(signature, added);
                });
                if (!delta.isEmpty()) acquiredByTable.put(tableId, toSignatureCounts(delta));
            }
        }
        JournalLogRecorder.upsertExcavationEntries(player, entries, acquiredByTable);
    }

    private static Map<String, Integer> limitCounts(Map<String, Integer> counts, Map<String, Integer> maximum) {
        Map<String, Integer> limited = new LinkedHashMap<>();
        counts.forEach((signature, count) -> {
            int retained = Math.min(count, maximum.getOrDefault(signature, 0));
            if (retained > 0) limited.put(signature, retained);
        });
        return limited;
    }

    /** 已捕获的记录按最近发布的目录选取写入表，原始来源 ID 保持可读。 */
    static List<ResourceLocation> settlementTables(ResourceLocation root, @Nullable Collection<ResourceLocation> captured) {
        var catalog = ArchaeologyJournalServerCatalog.staticTables();
        LinkedHashSet<ResourceLocation> tables = new LinkedHashSet<>();
        if (catalog.containsKey(root)) tables.add(root);
        if (captured != null) {
            for (ResourceLocation table : captured) {
                if (catalog.containsKey(table)) tables.add(table);
            }
        }
        return List.copyOf(tables);
    }

    /** 只有拥有目录资格的子表接受独立计数，其余份额已包含在根表实物清单。 */
    static List<ResourceLocation> runtimeSettlementPath(List<ResourceLocation> path) {
        return ArchaeologyJournalServerCatalog.runtimeSettlementPath(path);
    }

    /** 真实发现向诊断报告，根表的运行期项沿用 UNKNOWN_RUNTIME 展示口径。 */
    static void recordRuntimeDiscovery(ResourceLocation root, ChildCall call) {
        if (ArchaeologyJournalServerCatalog.representsRuntimeCall(
                call.hostTableId(), call.tableId(), call.nativeCall(), call.fullCall())) return;
        boolean independent = ArchaeologyJournalServerCatalog.catalogCategory(call.tableId()) != null;
        Constants.LOG.debug(Constants.LOG_TAG + "Runtime loot discovery: root={}, call={}, independentlyTracked={}",
                root, call, independent);
        if (LootRuntimeObservation.enabled()) {
            LootRuntimeObservation.publish(new LootRuntimeObservation.Discovery(root, call, independent));
        }
    }

    /** 记录最终实物的身份，即使该变体尚未被目录求值发现。 */
    public static LootResultSignature identify(ItemStack stack) {
        return ArchaeologyJournalServerCatalog.signatureExclusions().identify(stack, ArchaeologyJournalServerCatalog.signatureOps());
    }

    /** 从生成完成的容器库存提取本次可领取的物品身份。 */
    public static List<LootResultSignature> resolveCandidateSignatures(Container container) {
        LinkedHashSet<LootResultSignature> candidates = new LinkedHashSet<>();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty()) candidates.add(identify(stack));
        }
        return List.copyOf(candidates);
    }

    // 将历史或其他表产生的签名安全映射为指定表的规范签名；存在歧义时保留原签名
    public static LootResultSignature canonicalizeSignature(ResourceLocation tableId,
                                                              LootResultSignature signature) {
        if (signature.similarInjectionSource() != null) {
            return signature;
        }
        if (!ArchaeologyJournalServerCatalog.signatureExclusions().components(signature.itemId()).isEmpty()
                && (signature.type() == LootResultSignature.SignatureType.COMPONENT_EXACT
                || signature.type() == LootResultSignature.SignatureType.PLAIN)) {
            return ArchaeologyJournalServerCatalog.signatureExclusions().project(signature, ArchaeologyJournalServerCatalog.signatureOps());
        }
        TableDefinition table = resolveTableDefinition(tableId);
        if (table == null || table.items().isEmpty()) {
            return signature;
        }

        LinkedHashSet<LootResultSignature> matchingItem = new LinkedHashSet<>();
        LootResultSignature stableSignature = signature.withoutMapInstance(ArchaeologyJournalServerCatalog.signatureOps());
        for (ItemDefinition item : table.items()) {
            LootResultSignature candidate = item.signature();
            if (candidate.equals(stableSignature)) {
                return stableSignature;
            }
            if (candidate.similarInjectionSource() == null && candidate.itemId().equals(signature.itemId())) {
                matchingItem.add(candidate);
            }
        }
        if (matchingItem.size() != 1) return signature;
        LootResultSignature candidate = matchingItem.getFirst();
        return candidate.type() == LootResultSignature.SignatureType.COMPONENT_EXACT ? signature : candidate;
    }

    // 按目标表规范化获取计数，供多表日志与累计统计共享同一签名边界
    public static Map<LootResultSignature, Integer> canonicalizeSignatureCounts(
            ResourceLocation tableId, Map<LootResultSignature, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<LootResultSignature, Integer> canonical = new LinkedHashMap<>();
        for (Map.Entry<LootResultSignature, Integer> entry : counts.entrySet()) {
            LootResultSignature signature = entry.getKey();
            Integer count = entry.getValue();
            if (signature == null || count == null || count <= 0) {
                continue;
            }
            LootResultSignature resolved = canonicalizeSignature(tableId, signature);
            canonical.merge(resolved, count, Integer::sum);
        }
        return canonical;
    }

    @Nullable
    private static TableDefinition resolveTableDefinition(ResourceLocation tableId) {
        return ArchaeologyJournalServerCatalog.displayTable(tableId);
    }

    static List<LootResultSignature> toSignatures(Map<String, Integer> itemCounts) {
        if (itemCounts == null || itemCounts.isEmpty()) {
            return List.of();
        }

        LinkedHashMap<String, LootResultSignature> signatures = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : itemCounts.entrySet()) {
            Integer count = entry.getValue();
            if (count == null || count <= 0) {
                continue;
            }

            LootResultSignature signature = LootResultSignature.fromStoredKey(entry.getKey());
            if (signature == null) {
                continue;
            }
            signatures.putIfAbsent(signature.toStoredKey(), signature);
        }
        return List.copyOf(signatures.values());
    }

    static Map<LootResultSignature, Integer> toSignatureCounts(Map<String, Integer> itemCounts) {
        if (itemCounts == null || itemCounts.isEmpty()) {
            return Map.of();
        }

        LinkedHashMap<LootResultSignature, Integer> signatureCounts = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : itemCounts.entrySet()) {
            Integer count = entry.getValue();
            if (count == null || count <= 0) {
                continue;
            }

            LootResultSignature signature = LootResultSignature.fromStoredKey(entry.getKey());
            if (signature == null) {
                continue;
            }
            signatureCounts.merge(signature, count, Integer::sum);
        }
        return signatureCounts;
    }
}
