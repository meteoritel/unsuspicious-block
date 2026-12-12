package com.meteorite.unsuspiciousblock.core.journal.state;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.meteorite.unsuspiciousblock.core.journal.migration.JournalDataVersion;
import com.meteorite.unsuspiciousblock.core.journal.migration.JournalNbtMigrator;

import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 玩家考古日记的进度状态——管理战利品表的解锁与物品收集计数。
 * 每个表对应一个 TableProgress，表内每个物品对应一个 ItemProgress。
 * 提供序列化 (toTag / fromTag) 支持，通过 mixin 附加在玩家 NBT 中持久化。
 */
public final class ArchaeologyJournalState {
    private static final String TABLES_TAG = "tables";
    private static final String UNLOCKED_TAG = "unlocked";
    private static final String ALL_ITEMS_UNLOCKED_TAG = "all_items_unlocked";
    private static final String ITEMS_TAG = "items";
    private static final String COUNT_TAG = "count";
    private static final String REVISION_TAG = "revision";
    private static final String COMPLETION_REWARD_CLAIMED_TAG = "completion_reward_claimed";
    private static final String RECENT_LOOT_TABLES_TAG = "recent_loot_tables";
    private static final String RECENT_TABLE_ID_TAG = "id";
    private static final String RECENT_ORDER_TAG = "order";
    private static final String RECENT_SEQUENCE_TAG = "recent_sequence";
    private static final int MAX_RECENT_LOOT_TABLES = 128;

    private final LinkedHashMap<ResourceLocation, TableProgress> tables = new LinkedHashMap<>();
    private final LinkedHashMap<ResourceLocation, Long> recentLootTables = new LinkedHashMap<>();
    // 增量同步：版本号，每次发送增量包时递增（由 drainDirtyTables 触发）
    // clear/removeTable 等全量重置操作也会 +1，对应全量同步
    private long revision;
    private long recentSequence;
    // 增量同步：脏表追踪
    private final LinkedHashSet<ResourceLocation> dirtyTables = new LinkedHashSet<>();

    // 清除所有表进度
    public void clear() {
        this.tables.clear();
        this.recentLootTables.clear();
        this.recentSequence = 0L;
        this.dirtyTables.clear();
        this.revision++;
    }

    // 记录玩家最近遇到的战利品表；重复遇到时刷新顺序并限制持久化数量
    public void recordRecentLootTable(ResourceLocation tableId) {
        if (tableId == null) {
            return;
        }
        this.recentLootTables.remove(tableId);
        this.recentLootTables.put(tableId, ++this.recentSequence);
        while (this.recentLootTables.size() > MAX_RECENT_LOOT_TABLES) {
            ResourceLocation oldest = this.recentLootTables.keySet().iterator().next();
            this.recentLootTables.remove(oldest);
        }
    }

    // 返回按最近遇到优先排列的不可变快照
    public List<RecentLootTable> getRecentLootTables() {
        List<RecentLootTable> result = new ArrayList<>(this.recentLootTables.size());
        this.recentLootTables.forEach((tableId, order) -> result.add(new RecentLootTable(tableId, order)));
        Collections.reverse(result);
        return List.copyOf(result);
    }

    // 获取当前版本号
    public long getRevision() {
        return this.revision;
    }

    /** 身份策略改变时以新修订发布进度，即使玩家未发生新收集。 */
    public void invalidateProjection() {
        dirtyTables.addAll(tables.keySet());
    }

    // 收集并清空脏表集合，用于增量同步
    // 若存在脏表，递增 revision，保证一次增量同步只 +1
    // 这样一次业务操作内多次 markDirty 不会让 revision 跳跃，
    // 客户端通过已提交修订进行的间隙检测才具有真实意义
    public Set<ResourceLocation> drainDirtyTables() {
        Set<ResourceLocation> dirty = new LinkedHashSet<>(this.dirtyTables);
        this.dirtyTables.clear();
        if (!dirty.isEmpty()) {
            this.revision++;
        }
        return dirty;
    }

    /** 完整解析后再替换线路所列的表，返回旧表用于解锁通知。 */
    public Map<ResourceLocation, TableProgress> applyPublication(Map<ResourceLocation, TableProgress> incoming, boolean baseline) {
        Map<ResourceLocation, TableProgress> previous = new LinkedHashMap<>();
        if (baseline) {
            previous.putAll(this.tables);
            this.tables.clear();
        } else {
            for (ResourceLocation id : incoming.keySet()) previous.put(id, this.tables.get(id));
        }
        this.tables.putAll(incoming);
        return previous;
    }

    // 解锁指定战利品表（同时创建 TableProgress）
    public boolean unlockTable(ResourceLocation tableId) {
        boolean changed = this.getOrCreateTable(tableId).unlock();
        if (changed) {
            this.markDirty(tableId);
        }
        return changed;
    }

    /** 揭示目标表的全部物品，包含后续进入目录的候选。返回进度是否发生变化。 */
    public boolean unlockAllItems(ResourceLocation tableId) {
        boolean changed = this.getOrCreateTable(tableId).unlockAllItems();
        if (changed) {
            this.markDirty(tableId);
        }
        return changed;
    }

    // 批量解锁指定表中的多个物品（去重后操作）
    public boolean unlockItems(ResourceLocation tableId, Iterable<LootResultSignature> signatures) {
        if (signatures == null) {
            return false;
        }

        LinkedHashMap<String, LootResultSignature> uniqueSignatures = new LinkedHashMap<>();
        for (LootResultSignature signature : signatures) {
            if (signature == null) {
                continue;
            }
            uniqueSignatures.putIfAbsent(signature.toStoredKey(), signature);
        }
        if (uniqueSignatures.isEmpty()) {
            return false;
        }

        TableProgress table = this.getOrCreateTable(tableId);
        boolean changed = table.unlock();
        changed |= table.unlockItems(uniqueSignatures.values());
        if (changed) {
            this.markDirty(tableId);
        }
        return changed;
    }

    // 批量记录多个物品的获取数量
    public boolean recordItemsAcquired(ResourceLocation tableId, Map<LootResultSignature, Integer> counts) {
        if (counts == null) {
            return false;
        }

        LinkedHashMap<LootResultSignature, Integer> normalizedCounts = new LinkedHashMap<>();
        for (Map.Entry<LootResultSignature, Integer> entry : counts.entrySet()) {
            LootResultSignature signature = entry.getKey();
            Integer count = entry.getValue();
            if (signature == null || count == null || count <= 0) {
                continue;
            }
            normalizedCounts.merge(signature, count, Integer::sum);
        }
        if (normalizedCounts.isEmpty()) {
            return false;
        }

        TableProgress table = this.getOrCreateTable(tableId);
        boolean changed = table.unlock();
        changed |= table.recordItemsAcquired(normalizedCounts);
        if (changed) {
            this.markDirty(tableId);
        }
        return changed;
    }

    // 将历史进度签名迁移到目录规范签名，并合并目标位置已有的解锁状态与数量
    public boolean remapItemSignature(ResourceLocation tableId, LootResultSignature source,
                                      LootResultSignature target) {
        if (source == null || target == null || source.equals(target)) {
            return false;
        }
        TableProgress table = this.tables.get(tableId);
        if (table == null || !table.remapItemSignature(source, target)) {
            return false;
        }
        this.markDirty(tableId);
        return true;
    }

    // 移除指定表及其所有物品进度
    public boolean removeTable(ResourceLocation tableId) {
        TableProgress removed = this.tables.remove(tableId);
        if (removed != null) {
            this.dirtyTables.remove(tableId);
            this.revision++;
            return true;
        }
        return false;
    }

    // 标记指定表的 100% 完成奖励已发放，返回是否为首次标记（true=本次 newly claimed）
    // 若表不存在或已标记过，返回 false；调用方据此决定是否发放奖励
    public boolean claimCompletionReward(ResourceLocation tableId) {
        TableProgress table = this.tables.get(tableId);
        if (table == null || table.isCompletionRewardClaimed()) {
            return false;
        }
        table.setCompletionRewardClaimed();
        this.markDirty(tableId);
        return true;
    }

    // 检查指定表是否已解锁
    public boolean isTableUnlocked(ResourceLocation tableId) {
        TableProgress table = this.tables.get(tableId);
        return table != null && table.isUnlocked();
    }

    // 检查指定表中某个物品是否已解锁
    public boolean isItemUnlocked(ResourceLocation tableId, LootResultSignature signature) {
        TableProgress table = this.tables.get(tableId);
        return table != null && table.isItemUnlocked(signature);
    }

    // 获取所有表进度的只读映射
    public Map<ResourceLocation, TableProgress> getTables() {
        return Collections.unmodifiableMap(this.tables);
    }

    @Nullable
    // 获取指定表的进度（不存在返回 null）
    public TableProgress getTable(ResourceLocation tableId) {
        return this.tables.get(tableId);
    }

    // 从另一个状态复制全部数据（包括 revision）
    public void copyFrom(ArchaeologyJournalState other) {
        this.tables.clear();
        for (Map.Entry<ResourceLocation, TableProgress> entry : other.tables.entrySet()) {
            this.tables.put(entry.getKey(), entry.getValue().copy());
        }
        this.recentLootTables.clear();
        this.recentLootTables.putAll(other.recentLootTables);
        this.recentSequence = other.recentSequence;
        this.revision = other.revision;
        this.dirtyTables.clear();
        this.dirtyTables.addAll(other.dirtyTables);
    }

    // 序列化为 NBT（创建新 CompoundTag 并写入）
    public CompoundTag toTag() {
        CompoundTag tag = new CompoundTag();
        this.writeTo(tag);
        return tag;
    }

    // 将状态写入已有的 CompoundTag
    public void writeTo(CompoundTag tag) {
        tag.putInt(JournalDataVersion.NBT_VERSION_TAG, JournalDataVersion.JOURNAL_STATE_NBT.current());
        tag.putLong(REVISION_TAG, this.revision);
        tag.putLong(RECENT_SEQUENCE_TAG, this.recentSequence);
        CompoundTag tablesTag = new CompoundTag();
        for (Map.Entry<ResourceLocation, TableProgress> entry : this.tables.entrySet()) {
            tablesTag.put(entry.getKey().toString(), entry.getValue().toTag());
        }
        tag.put(TABLES_TAG, tablesTag);

        ListTag recentTag = new ListTag();
        this.recentLootTables.forEach((tableId, order) -> {
            CompoundTag entryTag = new CompoundTag();
            entryTag.putString(RECENT_TABLE_ID_TAG, tableId.toString());
            entryTag.putLong(RECENT_ORDER_TAG, order);
            recentTag.add(entryTag);
        });
        tag.put(RECENT_LOOT_TABLES_TAG, recentTag);
    }

    // 从 CompoundTag 反序列化恢复状态
    public void readFrom(CompoundTag tag) {
        JournalNbtMigrator.migrateJournalState(tag);
        this.clear();
        this.revision = tag.contains(REVISION_TAG, Tag.TAG_LONG)
                ? Math.max(0L, tag.getLong(REVISION_TAG)) : 0L;
        this.recentSequence = tag.contains(RECENT_SEQUENCE_TAG, Tag.TAG_LONG)
                ? Math.max(0L, tag.getLong(RECENT_SEQUENCE_TAG)) : 0L;
        if (tag.contains(RECENT_LOOT_TABLES_TAG, Tag.TAG_LIST)) {
            ListTag recentTag = tag.getList(RECENT_LOOT_TABLES_TAG, Tag.TAG_COMPOUND);
            for (int index = Math.max(0, recentTag.size() - MAX_RECENT_LOOT_TABLES);
                 index < recentTag.size(); index++) {
                CompoundTag entryTag = recentTag.getCompound(index);
                ResourceLocation tableId = ResourceLocation.tryParse(entryTag.getString(RECENT_TABLE_ID_TAG));
                if (tableId == null) {
                    continue;
                }
                long order = Math.max(0L, entryTag.getLong(RECENT_ORDER_TAG));
                this.recentLootTables.remove(tableId);
                this.recentLootTables.put(tableId, order);
                this.recentSequence = Math.max(this.recentSequence, order);
            }
        }

        if (tag.contains(TABLES_TAG, Tag.TAG_COMPOUND)) {
            CompoundTag tablesTag = tag.getCompound(TABLES_TAG);
            for (String key : tablesTag.getAllKeys()) {
                ResourceLocation tableId = ResourceLocation.tryParse(key);
                if (tableId == null) {
                    continue;
                }

                this.tables.put(tableId, TableProgress.fromTag(tablesTag.getCompound(key)));
            }
        }
    }

    // 标记指定表为脏
    // 注意：不在此处递增 revision，revision 统一由 drainDirtyTables 在发送增量包时递增，
    // 保证一次同步对应一次 revision +1
    private void markDirty(ResourceLocation tableId) {
        this.dirtyTables.add(tableId);
    }

    private TableProgress getOrCreateTable(ResourceLocation tableId) {
        return this.tables.computeIfAbsent(tableId, ignored -> new TableProgress());
    }

    /** 最近遇到的战利品表及其玩家内单调顺序。 */
    public record RecentLootTable(ResourceLocation tableId, long encounterOrder) {
    }

    /** 一张表的揭示状态与逐签名收集进度。 */
    public static final class TableProgress {
        /** 从完整的个人同步视图恢复，保留手动解锁但尚未获得的零计数。 */
        public static TableProgress published(boolean unlocked, boolean all, boolean claimed,
                                              Map<LootResultSignature, ItemProgress> items) {
            var table = new TableProgress();
            table.unlocked = unlocked || all;
            table.allItemsUnlocked = all;
            table.completionRewardClaimed = claimed;
            items.forEach((signature, progress) -> table.items.put(signature.toStoredKey(), progress));
            return table;
        }

        private boolean unlocked;
        private boolean allItemsUnlocked;
        // 该表的 100% 完成奖励是否已发放；clear/removeTable 会移除整个 TableProgress 从而重置此标记
        private boolean completionRewardClaimed;
        private final LinkedHashMap<String, ItemProgress> items = new LinkedHashMap<>();

        public boolean isUnlocked() {
            return this.unlocked;
        }

        /** 表级揭示覆盖当前与未来候选的可见性。 */
        public boolean isAllItemsUnlocked() {
            return this.allItemsUnlocked;
        }

        // 该表的 100% 完成奖励是否已发放
        public boolean isCompletionRewardClaimed() {
            return this.completionRewardClaimed;
        }

        private void setCompletionRewardClaimed() {
            this.completionRewardClaimed = true;
        }

        @Nullable
        public ItemProgress getItemProgress(LootResultSignature signature) {
            if (signature == null) {
                return null;
            }
            return this.items.get(signature.toStoredKey());
        }

        public boolean isItemUnlocked(LootResultSignature signature) {
            if (signature == null) {
                return false;
            }
            if (this.allItemsUnlocked) {
                return true;
            }
            if (signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY) {
                return hasCollectedItem(signature.itemId());
            }
            ItemProgress item = this.getItemProgress(signature);
            return item != null && item.isUnlocked();
        }

        public int getItemCount(LootResultSignature signature) {
            if (signature != null && signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY) {
                return getItemSignatures().stream().filter(candidate -> candidate.itemId().equals(signature.itemId()))
                        .map(this::getItemProgress).filter(ItemProgress::isUnlocked).mapToInt(ItemProgress::getCount).sum();
            }
            ItemProgress item = this.getItemProgress(signature);
            return item != null && item.isUnlocked() ? item.getCount() : 0;
        }

        /** 读取当前候选口径的进度。原始记录可在恢复精确签名后重新匹配。 */
        public TableProgress viewFor(LootSignaturePolicy exclusions, DynamicOps<JsonElement> signatureOps) {
            TableProgress projected = null;
            for (String key : this.items.keySet()) {
                LootResultSignature stored = LootResultSignature.fromStoredKey(key);
                if (stored == null) continue;
                LootResultSignature identity = exclusions.project(stored, signatureOps);
                if (!identity.equals(stored)) {
                    if (projected == null) projected = copy();
                    projected.remapItemSignature(stored, identity);
                }
            }
            return projected == null ? this : projected;
        }

        /** 检查历史中是否有该物品的收集证据，用于物品级成就。 */
        public boolean hasCollectedItem(ResourceLocation itemId) {
            return getItemSignatures().stream()
                    .anyMatch(signature -> signature.itemId().equals(itemId) && getItemProgress(signature).isUnlocked());
        }

        // 返回当前表已保存的全部物品签名快照，供目录迁移与一致性检查使用
        public List<LootResultSignature> getItemSignatures() {
            List<LootResultSignature> signatures = new ArrayList<>();
            for (String key : this.items.keySet()) {
                LootResultSignature signature = LootResultSignature.fromStoredKey(key);
                if (signature != null) {
                    signatures.add(signature);
                }
            }
            return List.copyOf(signatures);
        }

        private boolean unlock() {
            if (this.unlocked) {
                return false;
            }

            this.unlocked = true;
            return true;
        }

        private boolean unlockAllItems() {
            if (this.allItemsUnlocked) {
                return false;
            }
            this.unlocked = true;
            this.allItemsUnlocked = true;
            return true;
        }

        private boolean unlockItem(LootResultSignature signature) {
            return this.getOrCreateItem(signature).unlock();
        }

        private boolean unlockItems(Iterable<LootResultSignature> signatures) {
            if (signatures == null) {
                return false;
            }

            boolean changed = false;
            for (LootResultSignature signature : signatures) {
                if (signature == null) {
                    continue;
                }
                changed |= this.unlockItem(signature);
            }
            return changed;
        }

        private boolean recordItemAcquired(LootResultSignature signature, int count) {
            if (count <= 0) {
                return false;
            }

            ItemProgress item = this.getOrCreateItem(signature);
            boolean changed = item.unlock();
            changed |= item.incrementCount(count);
            return changed;
        }

        private boolean recordItemsAcquired(Map<LootResultSignature, Integer> counts) {
            if (counts == null) {
                return false;
            }

            boolean changed = false;
            for (Map.Entry<LootResultSignature, Integer> entry : counts.entrySet()) {
                LootResultSignature signature = entry.getKey();
                Integer count = entry.getValue();
                if (signature == null || count == null || count <= 0) {
                    continue;
                }
                changed |= this.recordItemAcquired(signature, count);
            }
            return changed;
        }

        private boolean remapItemSignature(LootResultSignature source, LootResultSignature target) {
            ItemProgress sourceProgress = this.items.remove(source.toStoredKey());
            if (sourceProgress == null) {
                return false;
            }
            this.items.computeIfAbsent(target.toStoredKey(), ignored -> new ItemProgress())
                    .mergeFrom(sourceProgress);
            return true;
        }

        public boolean isEmpty() {
            return !this.unlocked && !this.allItemsUnlocked && !this.completionRewardClaimed && this.items.isEmpty();
        }

        public TableProgress copy() {
            TableProgress copy = new TableProgress();
            copy.unlocked = this.unlocked;
            copy.allItemsUnlocked = this.allItemsUnlocked;
            copy.completionRewardClaimed = this.completionRewardClaimed;
            for (Map.Entry<String, ItemProgress> entry : this.items.entrySet()) {
                copy.items.put(entry.getKey(), entry.getValue().copy());
            }
            return copy;
        }

        public CompoundTag toTag() {
            CompoundTag tag = new CompoundTag();
            tag.putBoolean(UNLOCKED_TAG, this.unlocked);
            if (this.allItemsUnlocked) {
                tag.putBoolean(ALL_ITEMS_UNLOCKED_TAG, true);
            }
            if (this.completionRewardClaimed) {
                tag.putBoolean(COMPLETION_REWARD_CLAIMED_TAG, true);
            }

            CompoundTag itemsTag = new CompoundTag();
            for (Map.Entry<String, ItemProgress> entry : this.items.entrySet()) {
                itemsTag.put(entry.getKey(), entry.getValue().toTag());
            }
            tag.put(ITEMS_TAG, itemsTag);
            return tag;
        }

        public static TableProgress fromTag(CompoundTag tag) {
            TableProgress progress = new TableProgress();
            progress.allItemsUnlocked = tag.getBoolean(ALL_ITEMS_UNLOCKED_TAG);
            progress.unlocked = progress.allItemsUnlocked || tag.getBoolean(UNLOCKED_TAG);
            progress.completionRewardClaimed = tag.getBoolean(COMPLETION_REWARD_CLAIMED_TAG);

            if (tag.contains(ITEMS_TAG, Tag.TAG_COMPOUND)) {
                CompoundTag itemsTag = tag.getCompound(ITEMS_TAG);
                for (String key : itemsTag.getAllKeys()) {
                    LootResultSignature signature = LootResultSignature.fromStoredKey(key);
                    if (signature == null) {
                        continue;
                    }

                    String stableKey = signature.toStoredKey();
                    progress.items.merge(stableKey, ItemProgress.fromTag(itemsTag.getCompound(key)), (present, loaded) -> {
                        present.mergeFrom(loaded);
                        return present;
                    });
                }
            }

            return progress;
        }

        private ItemProgress getOrCreateItem(LootResultSignature signature) {
            return this.items.computeIfAbsent(signature.toStoredKey(), ignored -> new ItemProgress());
        }
    }

    public static final class ItemProgress {
        /** 解锁标志独立于累计次数。 */
        public static ItemProgress published(boolean unlocked, int count) {
            if (count < 0) throw new IllegalArgumentException("Negative item count");
            var item = new ItemProgress();
            item.unlocked = unlocked;
            item.count = count;
            return item;
        }

        private boolean unlocked;
        private int count;

        public boolean isUnlocked() {
            return this.unlocked;
        }

        public int getCount() {
            return this.count;
        }

        private boolean unlock() {
            if (this.unlocked) {
                return false;
            }

            this.unlocked = true;
            return true;
        }

        private boolean incrementCount(int amount) {
            if (amount <= 0) {
                return false;
            }

            int next = (int) Math.min(Integer.MAX_VALUE, (long) this.count + amount);
            if (next == this.count) return false;
            this.count = next;
            return true;
        }

        private void mergeFrom(ItemProgress other) {
            this.unlocked |= other.unlocked;
            long mergedCount = (long) this.count + other.count;
            this.count = (int) Math.min(Integer.MAX_VALUE, mergedCount);
        }

        public ItemProgress copy() {
            ItemProgress copy = new ItemProgress();
            copy.unlocked = this.unlocked;
            copy.count = this.count;
            return copy;
        }

        public CompoundTag toTag() {
            CompoundTag tag = new CompoundTag();
            tag.putBoolean(UNLOCKED_TAG, this.unlocked);
            tag.putInt(COUNT_TAG, this.count);
            return tag;
        }

        public static ItemProgress fromTag(CompoundTag tag) {
            ItemProgress progress = new ItemProgress();
            progress.unlocked = tag.getBoolean(UNLOCKED_TAG);
            progress.count = Math.max(0, tag.getInt(COUNT_TAG));
            return progress;
        }
    }
}
