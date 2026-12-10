package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootCounts;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultMatcher;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 容器宿主的追踪状态与原格式 codec。余量清空不终结 pending。 */
public final class ContainerLootTracking {
    private static final String TABLE = "unsuspiciousblock_tracked_loot_table";
    private static final String ITEMS = "unsuspiciousblock_tracked_loot_items";
    private static final String OWNER = "unsuspiciousblock_tracked_player_uuid";
    private static final String SLOT_ORIGINS = "unsuspiciousblock_slot_origins";
    private static final String SLOT = "slot";
    private static final String STACK = "stack";
    private static final String SIGNATURE = "signature";
    private static final String COUNT = "count";
    private final Map<Integer, SlotOrigin> slotOrigins = new LinkedHashMap<>();
    private final Runnable changed;
    private final PendingJournal pending;
    private final LinkedHashMap<String, Integer> remaining = new LinkedHashMap<>();
    private final Map<String, Integer> view = Collections.unmodifiableMap(remaining);
    private @Nullable ResourceLocation table;
    private @Nullable UUID owner;

    public ContainerLootTracking(Runnable changed) {
        this.changed = changed;
        this.pending = new PendingJournal(changed);
    }

    public @Nullable ResourceLocation table() { return table; }
    public Map<String, Integer> remaining() { return view; }
    public @Nullable UUID owner() { return owner; }
    public PendingJournal pending() { return pending; }

    public void owner(@Nullable UUID next) {
        if (!Objects.equals(owner, next)) {
            owner = next;
            changed.run();
        }
    }

    public void track(ResourceLocation nextTable, Map<String, Integer> counts) {
        Map<String, Integer> normalized = LootCounts.normalize(counts);
        if (normalized.isEmpty()) {
            clearRemaining();
        } else if (!Objects.equals(table, nextTable) || !remaining.equals(normalized)) {
            table = nextTable;
            remaining.clear();
            remaining.putAll(normalized);
            changed.run();
        }
    }

    void consume(String signature, int amount) {
        int consumed = Math.clamp(amount, 0, remaining.getOrDefault(signature, 0));
        if (consumed > 0) {
            int next = remaining.get(signature) - consumed;
            if (next > 0) remaining.put(signature, next);
            else remaining.remove(signature);
            changed.run();
        }
    }

    /** 生成后把账本份额绑定到实际槽位，跨保存时使用槽位与物品数据核对。 */
    public void bindSlots(Container container, Map<ItemStack, Map<String, Integer>> attributed) {
        slotOrigins.clear();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            var shares = attributed.get(stack);
            if (shares != null) {
                slotOrigins.put(slot, new SlotOrigin(stack.copy(), new LinkedHashMap<>(shares)));
            }
        }
        changed.run();
    }

    /** 取得当前库存中可确认的签名余量，物品栈变化时以实际剩余数量截断份额。 */
    public Map<String, Integer> currentCounts(Container container) {
        if (slotOrigins.isEmpty()) {
            return collect(container, ArchaeologyLootRuntimeTracker.toSignatures(remaining));
        }
        var candidates = ArchaeologyLootRuntimeTracker.toSignatures(remaining);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            var stack = container.getItem(slot);
            var origin = slotOrigins.get(slot);
            if (origin != null) {
                origin.remaining(stack).forEach((key, count) -> counts.merge(key, count, Integer::sum));
                continue;
            }
            var signature = LootResultMatcher.resolve(stack, candidates, ArchaeologyJournalServerCatalog::previewSignature,
                    ArchaeologyJournalServerCatalog.signatureExclusions());
            if (signature != null) {
                counts.merge(signature.toStoredKey(), stack.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    Map<String, Integer> removeBrushSlot(int slot, ItemStack stack) {
        SlotOrigin origin = slotOrigins.remove(slot);
        if (origin != null) {
            changed.run();
            return origin.remaining(stack);
        }
        var signature = LootResultMatcher.resolve(stack, ArchaeologyLootRuntimeTracker.toSignatures(remaining),
                ArchaeologyJournalServerCatalog::previewSignature, ArchaeologyJournalServerCatalog.signatureExclusions());
        return signature == null ? Map.of() : Map.of(signature.toStoredKey(), stack.getCount());
    }

    public void acquire(ServerPlayer player, ResourceLocation sourceTable, Map<String, Integer> actual,
                        long gameTime, long dayTime) {
        pending.mergeActual(player, sourceTable, actual, gameTime, dayTime);
        actual.forEach(this::consume);
    }

    public void reconcile(Container container) {
        if (table == null || remaining.isEmpty()) return;
        Map<String, Integer> current = currentCounts(container);
        refreshSlots(container);
        LinkedHashMap<String, Integer> reconciled = new LinkedHashMap<>();
        remaining.forEach((key, count) -> {
            int retained = Math.min(count, current.getOrDefault(key, 0));
            if (retained > 0) reconciled.put(key, retained);
        });
        track(table, reconciled);
    }

    private void refreshSlots(Container container) {
        var iterator = slotOrigins.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey() >= container.getContainerSize()) {
                iterator.remove();
                changed.run();
                continue;
            }
            var stack = container.getItem(entry.getKey());
            var origin = entry.getValue();
            var kept = origin.remaining(stack);
            if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(origin.stack(), stack)) {
                iterator.remove();
                changed.run();
            } else if (!kept.equals(origin.shares())) {
                entry.setValue(new SlotOrigin(stack.copy(), kept));
                changed.run();
            }
        }
    }

    public void clearRemaining() {
        slotOrigins.clear();
        if (table != null || !remaining.isEmpty()) {
            table = null;
            remaining.clear();
            changed.run();
        }
    }

    public void clear() {
        clearRemaining();
        pending.discard();
        owner(null);
    }

    public @Nullable ResourceLocation settlementTable() {
        if (table != null) return table;
        var entry = pending.current();
        return entry != null && entry.tableStack() != null && !entry.tableStack().isEmpty()
                ? entry.tableStack().getFirst() : null;
    }

    public void write(CompoundTag tag, HolderLookup.Provider registries) {
        if (table == null) tag.remove(TABLE);
        else tag.putString(TABLE, table.toString());
        if (remaining.isEmpty()) tag.remove(ITEMS);
        else tag.put(ITEMS, LootCounts.writeToNbt(remaining));
        if (owner == null) tag.remove(OWNER);
        else tag.putUUID(OWNER, owner);
        if (slotOrigins.isEmpty()) {
            tag.remove(SLOT_ORIGINS);
        } else {
            var saved = new ListTag();
            slotOrigins.forEach((slot, origin) -> {
                var entry = new CompoundTag();
                entry.putInt(SLOT, slot);
                entry.put(STACK, origin.stack().save(registries));
                ListTag shares = new ListTag();
                origin.shares().forEach((signature, count) -> {
                    var share = new CompoundTag();
                    share.putString(SIGNATURE, signature);
                    share.putInt(COUNT, count);
                    shares.add(share);
                });
                entry.put(ITEMS, shares);
                saved.add(entry);
            });
            tag.put(SLOT_ORIGINS, saved);
        }
        pending.write(tag);
    }

    public void read(CompoundTag tag, HolderLookup.Provider registries) {
        table = tag.contains(TABLE, Tag.TAG_STRING) ? ResourceLocation.tryParse(tag.getString(TABLE)) : null;
        pending.read(tag);
        owner = tag.contains(OWNER) ? tag.getUUID(OWNER) : null;
        remaining.clear();
        if (tag.contains(ITEMS, Tag.TAG_COMPOUND)) {
            remaining.putAll(LootCounts.normalize(LootCounts.readFromNbt(tag, ITEMS)));
        }
        slotOrigins.clear();
        var saved = tag.getList(SLOT_ORIGINS, Tag.TAG_COMPOUND);
        for (int i = 0; i < saved.size(); i++) {
            var entry = saved.getCompound(i);
            int slot = entry.getInt(SLOT);
            if (slot < 0) {
                continue;
            }
            var shares = new LinkedHashMap<String, Integer>();
            for (var value : entry.getList(ITEMS, Tag.TAG_COMPOUND)) {
                if (value instanceof CompoundTag share) {
                    String signature = share.getString(SIGNATURE);
                    int count = share.getInt(COUNT);
                    if (count > 0 && remaining.containsKey(signature)) {
                        shares.put(signature, count);
                    }
                }
            }
            ItemStack.parse(registries, entry.getCompound(STACK)).ifPresent(stack ->
                    slotOrigins.put(slot, new SlotOrigin(stack, shares)));
        }
        if (remaining.isEmpty()) table = null;
    }

    private record SlotOrigin(ItemStack stack, Map<String, Integer> shares) {
        Map<String, Integer> remaining(ItemStack current) {
            if (!ItemStack.isSameItemSameComponents(stack, current)) {
                return Map.of();
            }
            int available = current.getCount();
            Map<String, Integer> kept = new LinkedHashMap<>();
            for (var share : shares.entrySet()) {
                int count = Math.min(available, share.getValue());
                if (count == 0) break;
                kept.put(share.getKey(), count);
                available -= count;
            }
            return kept;
        }
    }

    public static Map<String, Integer> collect(Container container, Iterable<LootResultSignature> candidates) {
        List<LootResultSignature> candidateList = new ArrayList<>();
        for (LootResultSignature candidate : candidates) {
            candidateList.add(candidate);
        }

        LinkedHashMap<String, Integer> itemCounts = new LinkedHashMap<>();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }

            LootResultSignature signature = LootResultMatcher.resolve(
                    stack, candidateList, ArchaeologyJournalServerCatalog::previewSignature,
                        ArchaeologyJournalServerCatalog.signatureExclusions());
            if (signature == null) {
                continue;
            }
            itemCounts.merge(signature.toStoredKey(), stack.getCount(), Integer::sum);
        }
        return LootCounts.normalize(itemCounts);
    }
}
