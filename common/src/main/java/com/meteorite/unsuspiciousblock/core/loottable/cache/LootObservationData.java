package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 同一世界中已经验证的原始表观测。保存按查询粒度淘汰。 */
public final class LootObservationData extends SavedData {
    private static final String FILE_NAME = "unsuspiciousblock_loot_probability";
    private static final String FORMAT_KEY = "format_version";
    private static final int FORMAT = 12;
    private static final int MAX_RECORDS = 4096;
    private static final int MAX_RECORD_BYTES = 96 * 1024;
    private static final int MAX_CACHE_BYTES = 16 * 1024 * 1024;
    @SuppressWarnings("DataFlowIssue") // 派生缓存用格式版本决定重建。
    private static final Factory<LootObservationData> FACTORY = new Factory<>(
            LootObservationData::new, LootObservationData::load, null);

    private final LinkedHashMap<CompoundTag, Entry> entries = new LinkedHashMap<>();
    private final Map<CompoundTag, Integer> queries = new HashMap<>();
    private long bytes;

    /** 从服务器主世界加载观测缓存。 */
    public static LootObservationData get(ServerLevel overworld) {
        return overworld.getDataStorage().computeIfAbsent(FACTORY, FILE_NAME);
    }

    private static LootObservationData load(CompoundTag tag, HolderLookup.Provider registries) {
        var data = new LootObservationData();
        if (tag.getInt(FORMAT_KEY) != FORMAT) return data;
        for (Tag value : tag.getList("observations", Tag.TAG_COMPOUND)) {
            var record = (CompoundTag) value;
            if (record.get("query") instanceof CompoundTag query && record.get("evidence") instanceof CompoundTag evidence) {
                data.put(query, evidence, record.getBoolean("baseline"));
            }
        }
        return data;
    }

    /** 查找结果包含当前值对应的证据，以及同一查询是否保存过其他依赖值。 */
    public record Reading(@Nullable CompoundTag evidence, boolean otherDependencies) {}

    /** 后台任务按当前具名读值查找已保存证据。 */
    public synchronized Reading lookup(CompoundTag key) {
        var entry = entries.get(key);
        return entry != null ? new Reading(entry.evidence(), false)
                : new Reading(null, queries.containsKey(key.getCompound("query")));
    }

    /** 在服务端接受本代结果时一次提交已经完成的观测。 */
    public synchronized void commit(Map<CompoundTag, CompoundTag> observed, Set<CompoundTag> hits, boolean baseline) {
        boolean changed = false;
        for (var query : hits) {
            var reading = entries.remove(query);
            if (reading == null) continue;
            entries.put(query, new Entry(reading.evidence(), baseline || reading.baseline()));
            changed = true;
        }
        for (var entry : observed.entrySet()) changed |= put(entry.getKey(), entry.getValue(), baseline);
        if (changed) setDirty();
    }

    private boolean put(CompoundTag query, CompoundTag evidence, boolean baseline) {
        long size = recordSize(query, evidence);
        if (size > MAX_RECORD_BYTES || evidence.isEmpty() || !query.contains("query", Tag.TAG_COMPOUND)
                || !query.contains("dependencies", Tag.TAG_COMPOUND)) return false;
        var previous = entries.remove(query);
        if (previous != null) {
            bytes -= recordSize(query, previous.evidence());
            baseline |= previous.baseline();
        } else {
            queries.merge(query.getCompound("query"), 1, Integer::sum);
        }
        entries.put(query, new Entry(evidence, baseline));
        bytes += size;
        while (entries.size() > MAX_RECORDS || bytes > MAX_CACHE_BYTES) {
            var victim = entries.entrySet().stream().limit(Math.max(1, entries.size() / 2))
                    .filter(entry -> !entry.getValue().baseline())
                    .findFirst().map(Map.Entry::getKey).orElseGet(() -> entries.firstEntry().getKey());
            bytes -= recordSize(victim, entries.remove(victim).evidence());
            queries.computeIfPresent(victim.getCompound("query"), (key, count) -> count == 1 ? null : count - 1);
        }
        return true;
    }

    /** 每条记录用于世界及暂存容量核算的未压缩大小。 */
    public static long recordSize(CompoundTag query, CompoundTag evidence) {
        return (long) query.sizeInBytes() + evidence.sizeInBytes();
    }

    /** 仅接收可以在单条容量范围内保存的观测。 */
    public static boolean fitsRecord(CompoundTag query, CompoundTag evidence) {
        return recordSize(query, evidence) <= MAX_RECORD_BYTES;
    }

    /** 显式目录重建时淘汰本世界的观测。 */
    public synchronized void clear() {
        if (entries.isEmpty()) return;
        entries.clear();
        queries.clear();
        bytes = 0;
        setDirty();
        Constants.LOG.debug("{}Cleared saved loot observations", Constants.LOG_TAG);
    }

    @Override
    public synchronized @NotNull CompoundTag save(@NotNull CompoundTag tag, HolderLookup.@NotNull Provider registries) {
        tag.putInt(FORMAT_KEY, FORMAT);
        var observations = new ListTag();
        for (var entry : entries.entrySet()) {
            var record = new CompoundTag();
            record.put("query", entry.getKey());
            record.put("evidence", entry.getValue().evidence());
            record.putBoolean("baseline", entry.getValue().baseline());
            observations.add(record);
        }
        tag.put("observations", observations);
        return tag;
    }

    private record Entry(CompoundTag evidence, boolean baseline) {}
}
