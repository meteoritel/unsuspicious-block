package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootCounts;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;

/** 宿主内的待定日志；提交成功后才替换或清除条目。 */
public final class PendingJournal {
    private static final String TAG = "unsuspiciousblock_pending_journal_entry";
    private static final String DISCOVERIES = "unsuspiciousblock_inventory_discoveries";
    private final Runnable changed;
    private @Nullable ExcavationLogEntry entry;
    private Map<ResourceLocation, Map<String, Integer>> discoveries = Map.of();

    public PendingJournal(Runnable changed) {
        this.changed = changed;
    }

    public @Nullable ExcavationLogEntry current() {
        return entry;
    }

    public void stage(ExcavationLogEntry next) {
        stage(next, Map.of());
    }

    /** 让延迟结算在领取时仍能核对每张表的发现证据。 */
    public void stage(ExcavationLogEntry next, Map<ResourceLocation, Map<String, Integer>> discovered) {
        Objects.requireNonNull(next);
        if (next.equals(entry) && discoveries.equals(discovered)) return;
        entry = next;
        discoveries = Map.copyOf(discovered);
        changed.run();
    }

    Map<ResourceLocation, Map<String, Integer>> discoveries() { return discoveries; }

    public void mergeActual(ServerPlayer player, ResourceLocation table, Map<String, Integer> actual,
                            long gameTime, long dayTime) {
        replace(ArchaeologyLootRuntimeTracker.applyPendingLoot(player, table, entry, discoveries, actual, gameTime, dayTime));
    }

    /** 按刷拭宿主保存的单栈份额确认实际交付。 */
    public void mergeBrushLoot(ServerPlayer player, ResourceLocation table, ItemStack original, int delivered,
                               long gameTime, long dayTime) {
        replace(ArchaeologyLootRuntimeTracker.applyPendingLoot(
                player, table, entry, discoveries, original, delivered, gameTime, dayTime));
    }

    public void finish(ServerPlayer player, ResourceLocation table) {
        ArchaeologyLootRuntimeTracker.finalizePendingEntry(player, table, entry, discoveries);
        discard();
    }

    public void discard() {
        discoveries = Map.of();
        replace(null);
    }

    private void replace(@Nullable ExcavationLogEntry next) {
        if (!Objects.equals(entry, next)) {
            entry = next;
            changed.run();
        }
    }

    public void write(CompoundTag tag) {
        if (entry == null) {
            tag.remove(TAG);
        } else {
            tag.put(TAG, entry.toTag());
        }
        if (discoveries.isEmpty()) {
            tag.remove(DISCOVERIES);
        } else {
            CompoundTag tables = new CompoundTag();
            discoveries.forEach((table, counts) -> tables.put(table.toString(), LootCounts.writeToNbt(counts)));
            tag.put(DISCOVERIES, tables);
        }
    }

    public void read(CompoundTag tag) {
        entry = tag.contains(TAG, Tag.TAG_COMPOUND) ? ExcavationLogEntry.fromTag(tag.getCompound(TAG)) : null;
        CompoundTag tables = tag.getCompound(DISCOVERIES);
        Map<ResourceLocation, Map<String, Integer>> restored = new LinkedHashMap<>();
        if (entry != null) {
            for (String key : tables.getAllKeys()) {
                ResourceLocation table = ResourceLocation.tryParse(key);
                if (table != null) restored.put(table, LootCounts.normalize(LootCounts.readFromNbt(tables.getCompound(key))));
            }
        }
        discoveries = Map.copyOf(restored);
    }
}
