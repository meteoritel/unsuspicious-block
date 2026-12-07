package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationCodec;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 世界主线程持有原始观测，后台作业读取分离的快照。 */
public final class LootObservationData extends SavedData {
    private static final String FILE_NAME = "unsuspiciousblock_loot_probability";
    private static final String FORMAT_KEY = "format_version";
    private static final String OBSERVATIONS = "observations";
    private static final String READS = "reads";
    private static final String QUERY = "query";
    private static final String EVIDENCE = "evidence";
    private static final int FORMAT = 20;
    private static final int MAX_RECORDS = 4096;
    private static final int MAX_RECORD_BYTES = 96 * 1024;
    private static final int MAX_CACHE_BYTES = 16 * 1024 * 1024;
    @SuppressWarnings("DataFlowIssue") // 派生缓存用格式版本决定重建。
    private static final Factory<LootObservationData> FACTORY = new Factory<>(
            LootObservationData::new, LootObservationData::load, null);

    private final LinkedHashMap<CompoundTag, Entry> entries = new LinkedHashMap<>();
    private final Map<Read, SharedRead> sharedReads = new HashMap<>();
    private long bytes;
    private @Nullable Snapshot snapshot;

    /** 从服务器主世界加载观测缓存。 */
    public static LootObservationData get(ServerLevel overworld) {
        return overworld.getDataStorage().computeIfAbsent(FACTORY, FILE_NAME);
    }

    private static LootObservationData load(CompoundTag tag, HolderLookup.Provider registries) {
        var data = new LootObservationData();
        if (tag.getInt(FORMAT_KEY) != FORMAT) {
            Constants.LOG.debug("{}Loot observations format_mismatch stored={} current={}",
                    Constants.LOG_TAG, tag.getInt(FORMAT_KEY), FORMAT);
            data.setDirty();
            return data;
        }
        var dictionary = readDictionary(tag.getList(READS, Tag.TAG_COMPOUND));
        int invalid = 0;
        int oversized = 0;
        for (Tag value : tag.getList(OBSERVATIONS, Tag.TAG_COMPOUND)) {
            var record = (CompoundTag) value;
            if (!(record.get(QUERY) instanceof CompoundTag query)
                    || !(record.get(EVIDENCE) instanceof CompoundTag evidence)
                    || !(record.get(READS) instanceof IntArrayTag references)) {
                invalid++;
                continue;
            }
            var dependencies = restoreReads(dictionary, references.getAsIntArray());
            if (dependencies == null) {
                invalid++;
                continue;
            }
            var key = key(query, dependencies);
            if (exceedsRecordLimit(recordSize(key, evidence))) {
                oversized++;
                continue;
            }
            if (!LootObservationCodec.validStoredEvidence(query, evidence)) {
                invalid++;
                continue;
            }
            data.put(key, evidence, record.getBoolean("baseline"));
        }
        if (invalid != 0 || oversized != 0) {
            Constants.LOG.debug("{}Loot observations invalid_records={} oversized_records={}",
                    Constants.LOG_TAG, invalid, oversized);
        }
        return data;
    }

    private static List<Read> readDictionary(ListTag list) {
        var dictionary = new ArrayList<Read>(list.size());
        for (Tag value : list) {
            var entry = (CompoundTag) value;
            var domain = ResourceLocation.tryParse(entry.getString("domain"));
            var subject = entry.getString("subject");
            Tag read = entry.get("value");
            dictionary.add(domain == null || subject.isEmpty() || read == null
                    ? null : new Read(domain.toString(), subject, read));
        }
        return dictionary;
    }

    private static @Nullable CompoundTag restoreReads(List<Read> dictionary, int[] references) {
        var result = new CompoundTag();
        for (int reference : references) {
            if (reference < 0 || reference >= dictionary.size()) return null;
            var read = dictionary.get(reference);
            if (read == null) return null;
            var domain = result.getCompound(read.domain());
            if (domain.contains(read.subject())) return null;
            domain.put(read.subject(), read.value());
            result.put(read.domain(), domain);
        }
        return result;
    }

    /** 查找结果包含命中的证据，或指出同一查询是否存在其他读值。 */
    public record Reading(@Nullable CompoundTag evidence, boolean otherDependencies) {}

    /** 仅向后台提供查询和读值的当代副本。 */
    public static final class Snapshot {
        private final Map<CompoundTag, Entry> entries;
        private final Set<CompoundTag> queries;

        private Snapshot(Map<CompoundTag, Entry> entries) {
            this.entries = Map.copyOf(entries);
            var queries = new LinkedHashSet<CompoundTag>();
            entries.keySet().forEach(key -> queries.add(key.getCompound(QUERY)));
            this.queries = Set.copyOf(queries);
        }

        /** 同一查询和具名读值共同决定观测能否使用。 */
        public Reading lookup(CompoundTag key) {
            var entry = entries.get(key);
            return entry != null ? new Reading(entry.evidence().copy(), false)
                    : new Reading(null, queries.contains(key.getCompound(QUERY)));
        }
    }

    /** 主线程在交给后台前获取只读输入。 */
    public synchronized Snapshot snapshot() {
        if (snapshot == null) snapshot = new Snapshot(entries);
        return snapshot;
    }

    /** 将当代核验已接受的记录和命中一次提交。 */
    public synchronized void commit(Map<CompoundTag, CompoundTag> observed, Set<CompoundTag> hits, boolean baseline) {
        boolean changed = false;
        for (var key : hits) {
            var entry = entries.remove(key);
            if (entry == null) continue;
            entries.put(entry.key(), new Entry(entry.key(), entry.evidence(), baseline || entry.baseline(), entry.bytes()));
            changed = true;
        }
        for (var entry : observed.entrySet()) changed |= put(entry.getKey().copy(), entry.getValue().copy(), baseline);
        if (changed) {
            snapshot = null;
            setDirty();
        }
    }

    private boolean put(CompoundTag key, CompoundTag evidence, boolean baseline) {
        if (exceedsRecordLimit(recordSize(key, evidence))) return false;
        var previous = entries.remove(key);
        if (previous != null) {
            bytes -= previous.bytes();
            baseline |= previous.baseline();
            key = previous.key();
        }
        var dependencies = key.getCompound(READS);
        var reads = reads(dependencies);
        if (previous == null) {
            for (var read : reads) {
                var shared = sharedReads.computeIfAbsent(read, value -> {
                    bytes += value.bytes();
                    return new SharedRead(value);
                });
                shared.references++;
                // 快照与世界存储共享当前的具名值。
                dependencies.getCompound(read.domain()).put(read.subject(), shared.read.value());
            }
        }
        long entryBytes = (long) key.getCompound(QUERY).sizeInBytes() + evidence.sizeInBytes()
                + reads.size() * Integer.BYTES;
        entries.put(key, new Entry(key, evidence, baseline, entryBytes));
        bytes += entryBytes;
        while (entries.size() > MAX_RECORDS || bytes > MAX_CACHE_BYTES) {
            var victim = entries.entrySet().stream().limit(Math.max(1, entries.size() / 2))
                    .filter(entry -> !entry.getValue().baseline())
                    .findFirst().map(Map.Entry::getKey).orElseGet(() -> entries.firstEntry().getKey());
            bytes -= entries.remove(victim).bytes();
            for (var read : reads(victim.getCompound(READS))) {
                var shared = sharedReads.get(read);
                if (--shared.references != 0) continue;
                sharedReads.remove(read);
                bytes -= read.bytes();
            }
        }
        return true;
    }

    /** 组装可按查询及读值比较的记录键。 */
    public static CompoundTag key(CompoundTag query, CompoundTag reads) {
        var key = new CompoundTag();
        key.put(QUERY, query);
        key.put(READS, reads);
        return key;
    }

    /** 每条观测用于暂存容量核算的未压缩大小。 */
    public static long recordSize(CompoundTag key, CompoundTag evidence) {
        return (long) key.sizeInBytes() + evidence.sizeInBytes();
    }

    /** 复用已计量的大小判断单条记录是否超过容量。 */
    public static boolean exceedsRecordLimit(long bytes) {
        return bytes > MAX_RECORD_BYTES;
    }

    /** 逐域还原单条容量的计算口径，便于定位大记录。 */
    public static void logOversizedRecord(CompoundTag key, CompoundTag evidence, long totalBytes) {
        if (!Constants.LOG.isEnabledForLevel(Constants.LOOT_PROFILE_LEVEL)) return;
        var query = key.getCompound(QUERY);
        var reads = key.getCompound(READS);
        Map<String, Integer> domainBytes = new LinkedHashMap<>();
        for (var domain : reads.getAllKeys().stream().sorted().toList()) {
            domainBytes.put(domain, Objects.requireNonNull(reads.get(domain)).sizeInBytes());
        }
        int domainsBytes = domainBytes.values().stream().mapToInt(Integer::intValue).sum();
        int queryBytes = query.sizeInBytes();
        int readsBytes = reads.sizeInBytes();
        int keyBytes = key.sizeInBytes();
        Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                .log("{}Loot observation oversized: table={} total_bytes={} limit_bytes={} key_bytes={} query_bytes={} "
                                + "read_domains_bytes={} reads_overhead_bytes={} key_overhead_bytes={} evidence_bytes={}",
                        Constants.LOG_TAG, query.getString("table"), totalBytes, MAX_RECORD_BYTES, keyBytes, queryBytes,
                        domainBytes, readsBytes - domainsBytes, keyBytes - queryBytes - readsBytes,
                        evidence.sizeInBytes());
    }

    /** 为拒写诊断关联构造完成的观测键与所属表。 */
    public static String queryTable(CompoundTag key) {
        return key.getCompound(QUERY).getString("table");
    }

    /** 显式目录重建时淘汰本世界的观测。 */
    public synchronized void clear() {
        if (entries.isEmpty()) return;
        entries.clear();
        sharedReads.clear();
        bytes = 0;
        snapshot = null;
        setDirty();
        Constants.LOG.debug("{}Cleared saved loot observations", Constants.LOG_TAG);
    }

    @Override
    public synchronized @NotNull CompoundTag save(@NotNull CompoundTag tag, HolderLookup.@NotNull Provider registries) {
        tag.putInt(FORMAT_KEY, FORMAT);
        var observations = new ListTag();
        var dictionary = new ListTag();
        var indices = new HashMap<Read, Integer>();
        for (var entry : entries.entrySet()) {
            var record = new CompoundTag();
            record.put(QUERY, entry.getKey().getCompound(QUERY));
            var dependencies = reads(entry.getKey().getCompound(READS));
            var references = new int[dependencies.size()];
            for (int index = 0; index < dependencies.size(); index++) {
                references[index] = indices.computeIfAbsent(dependencies.get(index), read -> {
                    var value = new CompoundTag();
                    value.putString("domain", read.domain());
                    value.putString("subject", read.subject());
                    value.put("value", read.value());
                    dictionary.add(value);
                    return dictionary.size() - 1;
                });
            }
            record.putIntArray(READS, references);
            record.put(EVIDENCE, entry.getValue().evidence());
            record.putBoolean("baseline", entry.getValue().baseline());
            observations.add(record);
        }
        tag.put(READS, dictionary);
        tag.put(OBSERVATIONS, observations);
        return tag;
    }

    private static List<Read> reads(CompoundTag dependencies) {
        var result = new ArrayList<Read>();
        for (String domain : dependencies.getAllKeys().stream().sorted().toList()) {
            var values = dependencies.getCompound(domain);
            for (String subject : values.getAllKeys().stream().sorted().toList()) {
                result.add(new Read(domain, subject, values.get(subject)));
            }
        }
        return result;
    }

    private record Entry(CompoundTag key, CompoundTag evidence, boolean baseline, long bytes) {}

    private record Read(String domain, String subject, Tag value) {
        long bytes() {
            return value.sizeInBytes() + (long) Character.BYTES * (domain.length() + subject.length());
        }
    }

    private static final class SharedRead {
        private final Read read;
        private int references;

        private SharedRead(Read read) {
            this.read = read;
        }
    }
}
