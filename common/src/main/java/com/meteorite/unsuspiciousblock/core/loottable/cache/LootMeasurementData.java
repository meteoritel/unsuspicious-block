package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Area;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootMeasurementCodec;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

/** 场景测量的存档缓存入口，仅在服务端线程访问。 */
public final class LootMeasurementData {
    private final LootCacheStorage storage;
    private final Area<LootMeasurementShard> area;

    LootMeasurementData(LootCacheStorage storage, Area<LootMeasurementShard> area) {
        this.storage = storage;
        this.area = area;
    }

    /** 所有维度共享分片，环境差异通过复合指纹区分。 */
    public static LootMeasurementData get(ServerLevel level) {
        return LootCacheStorage.get(level.getServer()).measurements();
    }

    /** 仅在指纹匹配时读取证据，命中只更新内存热度，按需解码并在发现坏条目时局部清理。 */
    public @Nullable SimulationMeasurement lookup(MeasurementFingerprint fingerprint) {
        var slot = area.slots().get(LootMeasurementShard.bucket(fingerprint));
        var shard = slot.read();
        var entry = shard.find(fingerprint);
        if (entry == null) return null;
        var decoded = entry.measurement();
        if (decoded == null) {
            slot.replace(shard.remove(fingerprint));
            return null;
        }
        long now = System.currentTimeMillis();
        entry.touch(now);
        return decoded;
    }

    /** 返回显式清空派生缓存的代次令牌。 */
    public long generation() {
        return storage.generation();
    }

    /** 将已校验代次的最终测量登记为待提交，预览及失败结果由调用方过滤。 */
    public void put(MeasurementFingerprint fingerprint, SimulationMeasurement measurement, boolean baseline, long generation) {
        if (generation != storage.generation()) {
            return;
        }
        var slot = area.slots().get(LootMeasurementShard.bucket(fingerprint));
        var shard = slot.read();
        byte[] body = LootMeasurementCodec.encode(measurement);
        if (body == null) return;
        var existing = shard.find(fingerprint);
        if (existing != null && existing.matchesBody(body)) return;
        long now = System.currentTimeMillis();
        var merged = shard.add(fingerprint, measurement, body, baseline, now);
        if (merged != shard) {
            slot.replace(merged);
        }
    }
}
