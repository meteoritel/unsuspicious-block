package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Content;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.ShardFormat;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootObservationData.Address;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationCodec;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationCodec.StoredEvidence;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** L1 独立控制观测结构、局部淘汰以及证据的磁盘验证。 */
final class LootObservationShard {
    private static final int BUCKETS = 64;
    private static final int MAX_ENTRIES = 256;
    private static final int MAX_SHARD_BYTES = 2 * 1024 * 1024;
    private static final int MAX_AREA_BYTES = 32 * 1024 * 1024;
    static final int MAX_EVIDENCE_BYTES = 512 * 1024;
    private static final int ENTRY_OVERHEAD_BYTES = 192;
    private static final String ENTRIES = "entries";
    private static final String QUERY = "query_digest";
    private static final String DEPENDENCY = "dependency_digest";
    private static final String EVIDENCE = "evidence";
    private static final Comparator<Map.Entry<ObservationDigestKey, Entry>> COLD_FIRST =
            Comparator.comparing((Map.Entry<ObservationDigestKey, Entry> entry) -> entry.getValue().baseline)
                    .thenComparingLong(entry -> entry.getValue().accessedAt)
                    .thenComparingLong(entry -> entry.getValue().writtenAt)
                    .thenComparing(entry -> entry.getKey().queryDigest())
                    .thenComparing(entry -> entry.getKey().dependencyDigest());
    static final ShardFormat<LootObservationShard> FORMAT = new ShardFormat<>("l1", 1, BUCKETS, MAX_SHARD_BYTES,
            MAX_AREA_BYTES, new LootObservationShard(Map.of()), LootObservationShard::decode, LootObservationShard::encode);

    private final Map<ObservationDigestKey, Entry> entries;
    private final Set<LootCacheDigest> queries;

    private LootObservationShard(Map<ObservationDigestKey, Entry> entries) {
        this.entries = Map.copyOf(entries);
        this.queries = entries.keySet().stream().map(ObservationDigestKey::queryDigest).collect(Collectors.toUnmodifiableSet());
    }

    static int bucket(ResourceLocation table) {
        int hash = table.toString().hashCode();
        return Math.floorMod(hash ^ (hash >>> Short.SIZE), BUCKETS);
    }

    Entry find(ObservationDigestKey key) {
        return entries.get(key);
    }

    boolean containsQuery(LootCacheDigest digest) {
        return queries.contains(digest);
    }

    Content<LootObservationShard> merge(Map<Address, StoredEvidence> writes, boolean baseline, long time) {
        var updated = new HashMap<>(entries);
        writes.forEach((address, evidence) -> updated.putIfAbsent(address.key(),
                new Entry(address.table(), evidence, baseline, time, time)));
        long bytes = updated.values().stream().mapToLong(Entry::bytes).sum();
        if (updated.size() > MAX_ENTRIES || bytes > MAX_SHARD_BYTES) {
            var candidates = new ArrayList<>(updated.entrySet());
            candidates.sort(COLD_FIRST);
            for (var candidate : candidates) {
                bytes -= updated.remove(candidate.getKey()).bytes();
                if (updated.size() <= MAX_ENTRIES && bytes <= MAX_SHARD_BYTES) break;
            }
        }
        var shard = updated.equals(entries) ? this : new LootObservationShard(updated);
        return new Content<>(shard, bytes, updated.values().stream().anyMatch(Entry::baseline));
    }

    private static Content<LootObservationShard> decode(CompoundTag tag, int bucket) throws IOException {
        var records = LootCacheStorage.compoundList(tag, ENTRIES);
        if (records.isEmpty() || records.size() > MAX_ENTRIES) throw new IOException("Invalid L1 shard entry count");
        var entries = new HashMap<ObservationDigestKey, Entry>();
        long bytes = 0;
        for (Tag value : records) {
            var record = (CompoundTag) value;
            var table = ResourceLocation.tryParse(record.getString("table"));
            if (table == null || !table.toString().equals(record.getString("table")) || bucket(table) != bucket
                    || !(record.get(EVIDENCE) instanceof ByteArrayTag body)
                    || body.isEmpty() || body.size() > MAX_EVIDENCE_BYTES
                    || !record.contains("baseline", Tag.TAG_BYTE)
                    || !record.contains("written_at", Tag.TAG_LONG) || !record.contains("accessed_at", Tag.TAG_LONG)
                    || record.getLong("written_at") < 0 || record.getLong("accessed_at") < 0) {
                throw new IOException("Invalid L1 record");
            }
            var key = new ObservationDigestKey(readDigest(record, QUERY), readDigest(record, DEPENDENCY));
            bytes += entryBytes(table, body.size());
            if (bytes > MAX_SHARD_BYTES || entries.containsKey(key)) {
                throw new IOException("L1 shard exceeds its budget or has duplicate keys");
            }
            var evidence = LootObservationCodec.decode(body);
            entries.put(key, new Entry(table, evidence, record.getBoolean("baseline"),
                    record.getLong("written_at"), record.getLong("accessed_at")));
        }
        return new Content<>(new LootObservationShard(entries), bytes, entries.values().stream().anyMatch(Entry::baseline));
    }

    private static LootCacheDigest readDigest(CompoundTag tag, String name) throws IOException {
        if (tag.get(name) instanceof ByteArrayTag array && array.size() == LootCacheDigest.BYTES) {
            return LootCacheDigest.fromBytes(array.getAsByteArray());
        }
        throw new IOException("Invalid " + name);
    }

    private CompoundTag encode() {
        var tag = new CompoundTag();
        var records = new ListTag();
        entries.forEach((key, entry) -> {
            var record = new CompoundTag();
            record.putString("table", entry.table.toString());
            record.putByteArray(QUERY, key.queryDigest().bytes());
            record.putByteArray(DEPENDENCY, key.dependencyDigest().bytes());
            record.put(EVIDENCE, entry.evidence.toTag());
            record.putBoolean("baseline", entry.baseline);
            record.putLong("written_at", entry.writtenAt);
            record.putLong("accessed_at", entry.accessedAt);
            records.add(record);
        });
        tag.put(ENTRIES, records);
        return tag;
    }

    private static long entryBytes(ResourceLocation table, int evidenceBytes) {
        return (long) ENTRY_OVERHEAD_BYTES + table.toString().length() + evidenceBytes;
    }

    static final class Entry {
        private final ResourceLocation table;
        private final StoredEvidence evidence;
        private final long writtenAt;
        private volatile long accessedAt;
        private boolean baseline;

        private Entry(ResourceLocation table, StoredEvidence evidence, boolean baseline, long writtenAt, long accessedAt) {
            this.table = table;
            this.evidence = evidence;
            this.baseline = baseline;
            this.writtenAt = writtenAt;
            this.accessedAt = accessedAt;
        }

        StoredEvidence evidence() {
            return evidence;
        }

        void touch(long time) {
            accessedAt = time;
        }

        boolean baseline() {
            return baseline;
        }

        void preferBaseline() {
            baseline = true;
        }

        private long bytes() {
            return entryBytes(table, evidence.bytes());
        }
    }
}
