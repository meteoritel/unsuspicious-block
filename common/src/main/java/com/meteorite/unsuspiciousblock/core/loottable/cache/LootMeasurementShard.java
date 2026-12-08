package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Content;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.ShardFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootMeasurementCodec;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

final class LootMeasurementShard {
    private static final int BUCKETS = 64;
    private static final int MAX_ENTRIES = 128;
    private static final int SHARD_BYTES = 2 * 1024 * 1024;
    private static final int AREA_BYTES = 16 * 1024 * 1024;
    private static final int ENTRY_OVERHEAD = 160;
    private static final String ENTRIES = "entries";
    private static final Comparator<Entry> COLDEST = Comparator.comparing((Entry entry) -> entry.baseline)
            .thenComparingLong(entry -> entry.accessedAt);
    static final ShardFormat<LootMeasurementShard> FORMAT = new ShardFormat<>("l2", 2, BUCKETS, SHARD_BYTES,
            AREA_BYTES, new LootMeasurementShard(Map.of()), LootMeasurementShard::decode, LootMeasurementShard::encode);
    private final Map<MeasurementFingerprint, Entry> entries;

    private LootMeasurementShard(Map<MeasurementFingerprint, Entry> entries) {
        this.entries = Map.copyOf(entries);
    }

    static int bucket(MeasurementFingerprint fingerprint) {
        int hash = fingerprint.table().toString().hashCode();
        return Math.floorMod(hash ^ (hash >>> Short.SIZE), BUCKETS);
    }

    Entry find(MeasurementFingerprint fingerprint) {
        return entries.get(fingerprint);
    }

    Content<LootMeasurementShard> add(MeasurementFingerprint fingerprint, SimulationMeasurement measurement,
                                      byte[] body, boolean baseline, long now) {
        var updated = new HashMap<>(entries);
        updated.put(fingerprint, new Entry(fingerprint, measurement, body, baseline, now));
        long bytes = updated.values().stream().mapToLong(Entry::bytes).sum();
        while (updated.size() > MAX_ENTRIES || bytes > SHARD_BYTES) {
            var victim = updated.values().stream().min(COLDEST).orElseThrow();
            updated.remove(victim.fingerprint);
            bytes -= victim.bytes();
        }
        return new Content<>(updated.containsKey(fingerprint) ? new LootMeasurementShard(updated) : this,
                bytes, updated.values().stream().anyMatch(entry -> entry.baseline));
    }

    private static Content<LootMeasurementShard> decode(CompoundTag tag, int bucket) throws IOException {
        var records = LootCacheStorage.compoundList(tag, ENTRIES);
        if (records.isEmpty() || records.size() > MAX_ENTRIES) throw new IOException("Invalid L2 shard entry count");
        var entries = new HashMap<MeasurementFingerprint, Entry>();
        long bytes = 0;
        for (Tag value : records) {
            var record = (CompoundTag) value;
            var table = ResourceLocation.tryParse(record.getString("table"));
            if (table == null || !table.toString().equals(record.getString("table"))
                    || !(record.get("fingerprint") instanceof ByteArrayTag stored) || stored.size() != LootCacheDigest.BYTES
                    || !(record.get("measurement") instanceof ByteArrayTag body)
                    || body.isEmpty() || body.size() > LootMeasurementCodec.MAX_BYTES
                    || !record.contains("baseline", Tag.TAG_BYTE) || !record.contains("accessed_at", Tag.TAG_LONG)
                    || record.getLong("accessed_at") < 0) throw new IOException("Invalid L2 record");
            var fingerprint = new MeasurementFingerprint(table, LootCacheDigest.fromBytes(stored.getAsByteArray()));
            bytes += entryBytes(fingerprint, body.size());
            if (bucket(fingerprint) != bucket || bytes > SHARD_BYTES || entries.containsKey(fingerprint)) {
                throw new IOException("L2 shard contains a misplaced or duplicate key or exceeds its byte budget");
            }
            var data = body.getAsByteArray();
            entries.put(fingerprint, new Entry(fingerprint, LootMeasurementCodec.decode(data), data,
                    record.getBoolean("baseline"), record.getLong("accessed_at")));
        }
        return new Content<>(new LootMeasurementShard(entries), bytes, entries.values().stream().anyMatch(entry -> entry.baseline));
    }

    private CompoundTag encode() {
        var tag = new CompoundTag();
        var records = new ListTag();
        entries.forEach((key, entry) -> {
            var record = new CompoundTag();
            record.putString("table", key.table().toString());
            record.putByteArray("fingerprint", key.digest().bytes());
            record.putByteArray("measurement", entry.body);
            record.putBoolean("baseline", entry.baseline);
            record.putLong("accessed_at", entry.accessedAt);
            records.add(record);
        });
        tag.put(ENTRIES, records);
        return tag;
    }

    private static long entryBytes(MeasurementFingerprint fingerprint, int body) {
        return (long) ENTRY_OVERHEAD + fingerprint.table().toString().length() + body;
    }

    static final class Entry {
        private final MeasurementFingerprint fingerprint;
        private final SimulationMeasurement measurement;
        private final byte[] body;
        private final boolean baseline;
        private long accessedAt;

        private Entry(MeasurementFingerprint fingerprint, SimulationMeasurement measurement, byte[] body,
                      boolean baseline, long accessedAt) {
            this.fingerprint = fingerprint;
            this.measurement = measurement;
            this.body = body;
            this.baseline = baseline;
            this.accessedAt = accessedAt;
        }

        SimulationMeasurement measurement() {
            return measurement;
        }

        void touch(long now) {
            accessedAt = now;
        }

        private long bytes() {
            return entryBytes(fingerprint, body.length);
        }
    }
}
