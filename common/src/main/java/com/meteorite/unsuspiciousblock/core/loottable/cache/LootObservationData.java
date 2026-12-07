package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Area;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Slot;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationCodec.StoredEvidence;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 原始观测的世界级入口。作业按需读取分片，主线程提交当代新证据。 */
public final class LootObservationData {
    private final LootCacheStorage storage;
    private final Area<LootObservationShard> area;

    LootObservationData(LootCacheStorage storage, Area<LootObservationShard> area) {
        this.storage = storage;
        this.area = area;
    }

    /** 各维度共用存档的观测，求值差异由实际读取的依赖决定。 */
    public static LootObservationData get(ServerLevel level) {
        return LootCacheStorage.get(level.getServer()).observations();
    }

    /** 表 ID 负责选桶及磁盘诊断，摘要二元组负责分片内比较。 */
    public record Address(ResourceLocation table, ObservationDigestKey key) {}

    /** 区分全新查询与同一查询的依赖失配。 */
    public record Reading(@Nullable StoredEvidence evidence, boolean otherDependencies) {}

    /** 每个后台作业在首次访问一个桶时保留该桶的不变映射。 */
    public static final class Snapshot {
        private final long generation;
        private final List<Slot<LootObservationShard>> slots;
        private final Map<Integer, LootObservationShard> shards = new HashMap<>();

        private Snapshot(long generation, List<Slot<LootObservationShard>> slots) {
            this.generation = generation;
            this.slots = slots;
        }

        /** 查询在后台按需解压对应分片，命中只更新时间戳。 */
        public Reading lookup(Address address) {
            int bucket = LootObservationShard.bucket(address.table());
            var slot = slots.get(bucket);
            var shard = shards.computeIfAbsent(bucket, ignored -> slot.read());
            var entry = shard.find(address.key());
            if (entry == null) return new Reading(null, shard.containsQuery(address.key().queryDigest()));
            long time = System.currentTimeMillis();
            entry.touch(time);
            slot.touch(time);
            return new Reading(entry.evidence(), false);
        }
    }

    /** 在主线程交接分片引用，磁盘读取由首次后台查询触发。 */
    public Snapshot snapshot() {
        return new Snapshot(storage.generation(), area.slots());
    }

    /** 容量上限只约束证据体，避免依赖较多的表反复求值。 */
    public static boolean exceedsEvidenceLimit(int bytes) {
        return bytes > LootObservationShard.MAX_EVIDENCE_BYTES;
    }

    /** 只发布受写入影响的桶，基准命中可提高内存保留优先级。 */
    public void commit(Snapshot previous, Map<Address, StoredEvidence> observed, Set<Address> hits, boolean baseline) {
        if (previous.generation != storage.generation()) return;
        var slots = area.slots();
        if (baseline) {
            for (var address : hits) {
                var slot = slots.get(LootObservationShard.bucket(address.table()));
                var entry = slot.read().find(address.key());
                if (entry == null) continue;
                entry.preferBaseline();
                slot.preferBaseline();
            }
        }
        if (observed.isEmpty()) return;
        var byBucket = new LinkedHashMap<Integer, Map<Address, StoredEvidence>>();
        observed.forEach((address, evidence) -> byBucket
                .computeIfAbsent(LootObservationShard.bucket(address.table()), ignored -> new LinkedHashMap<>())
                .put(address, evidence));
        long time = System.currentTimeMillis();
        byBucket.forEach((bucket, writes) -> {
            var slot = slots.get(bucket);
            var shard = slot.read();
            var merged = shard.merge(writes, baseline, time);
            if (merged.value() == shard) return;
            slot.touch(time);
            slot.replace(merged);
        });
        area.trim();
    }

    /** 目录显式重建时立即发布空清单，并使旧作业的分片视图退役。 */
    public void clear() {
        storage.clear();
    }
}
