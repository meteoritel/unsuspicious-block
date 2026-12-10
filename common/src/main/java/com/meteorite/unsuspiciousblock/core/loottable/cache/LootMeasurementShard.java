package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.ShardFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootMeasurementCodec;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import io.netty.handler.codec.DecoderException;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class LootMeasurementShard {
    private static final int BUCKETS = 16;
    private static final int MAX_ENTRIES = 512;
    private static final int SHARD_BYTES = 1024 * 1024;
    private static final int ENTRY_OVERHEAD = 160;
    private static final String ENTRIES = "entries";
    /** 基线条目享有有限的保鲜加权窗口，避免过期旧版基线永久挤压活跃自定义场景。 */
    private static final long BASELINE_RETENTION_BONUS_MS = TimeUnit.DAYS.toMillis(7);
    private static final Comparator<Entry> COLDEST = Comparator
            .comparingLong(LootMeasurementShard::evictionScore)
            .thenComparingLong(entry -> entry.accessedAt);
    private static final LootMeasurementShard EMPTY = new LootMeasurementShard(Map.of());
    static final ShardFormat<LootMeasurementShard> FORMAT = new ShardFormat<>("measurements", 1, BUCKETS, SHARD_BYTES,
            EMPTY, LootMeasurementShard::decode, LootMeasurementShard::encode);
    private final Map<MeasurementFingerprint, Entry> entries;

    private LootMeasurementShard(Map<MeasurementFingerprint, Entry> entries) {
        this.entries = Map.copyOf(entries);
    }

    static int bucket(MeasurementFingerprint fingerprint) {
        return LootCacheStorage.bucket(fingerprint.table().toString(), BUCKETS);
    }

    Entry find(MeasurementFingerprint fingerprint) {
        return entries.get(fingerprint);
    }

    LootMeasurementShard add(MeasurementFingerprint fingerprint, SimulationMeasurement measurement,
                                      byte[] body, boolean baseline, long now) {
        var updated = new HashMap<>(entries);
        updated.put(fingerprint, new Entry(fingerprint, measurement, body, baseline, now));
        long bytes = updated.values().stream().mapToLong(Entry::bytes).sum();
        while (updated.size() > MAX_ENTRIES || bytes > SHARD_BYTES) {
            var victim = updated.values().stream().min(COLDEST).orElseThrow();
            updated.remove(victim.fingerprint);
            bytes -= victim.bytes();
        }
        return updated.containsKey(fingerprint) ? new LootMeasurementShard(updated) : this;
    }

    LootMeasurementShard remove(MeasurementFingerprint fingerprint) {
        if (!entries.containsKey(fingerprint)) {
            return this;
        }
        var updated = new HashMap<>(entries);
        updated.remove(fingerprint);
        return updated.isEmpty() ? EMPTY : new LootMeasurementShard(updated);
    }

    private static long evictionScore(Entry entry) {
        if (!entry.baseline) {
            return entry.accessedAt;
        }
        return entry.accessedAt > Long.MAX_VALUE - BASELINE_RETENTION_BONUS_MS
                ? Long.MAX_VALUE
                : entry.accessedAt + BASELINE_RETENTION_BONUS_MS;
    }

    private static LootMeasurementShard decode(CompoundTag tag, int bucket) throws IOException {
        var records = LootCacheStorage.compoundList(tag, ENTRIES);
        if (records.isEmpty() || records.size() > MAX_ENTRIES) throw new IOException("Invalid measurement bucket entry count");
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
                    || record.getLong("accessed_at") < 0) throw new IOException("Invalid measurement entry");
            var fingerprint = new MeasurementFingerprint(table, LootCacheDigest.fromBytes(stored.getAsByteArray()));
            bytes += entryBytes(fingerprint, body.size());
            if (bucket(fingerprint) != bucket || bytes > SHARD_BYTES || entries.containsKey(fingerprint)) {
                throw new IOException("measurement bucket contains a misplaced or duplicate key or exceeds its byte budget");
            }
            var data = body.getAsByteArray();
            entries.put(fingerprint, new Entry(fingerprint, null, data,
                    record.getBoolean("baseline"), record.getLong("accessed_at")));
        }
        return new LootMeasurementShard(entries);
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
        private @Nullable SimulationMeasurement measurement;
        private final byte[] body;
        private final boolean baseline;
        private long accessedAt;

        private Entry(MeasurementFingerprint fingerprint, @Nullable SimulationMeasurement measurement, byte[] body,
                      boolean baseline, long accessedAt) {
            this.fingerprint = fingerprint;
            this.measurement = measurement;
            this.body = body;
            this.baseline = baseline;
            this.accessedAt = accessedAt;
        }

        @Nullable SimulationMeasurement measurement() {
            if (measurement != null) {
                return measurement;
            }
            try {
                measurement = LootMeasurementCodec.decode(body);
                return measurement;
            } catch (DecoderException | IllegalArgumentException | IndexOutOfBoundsException invalid) {
                Constants.LOG.warn("{}Ignoring invalid cached measurement: table={} key={}",
                        Constants.LOG_TAG, fingerprint.table(), fingerprint.digest(), invalid);
                return null;
            }
        }

        boolean matchesBody(byte[] candidate) {
            return Arrays.equals(body, candidate);
        }

        void touch(long now) {
            accessedAt = now;
        }

        private long bytes() {
            return entryBytes(fingerprint, body.length);
        }
    }
}
