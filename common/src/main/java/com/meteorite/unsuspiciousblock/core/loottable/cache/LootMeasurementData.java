package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Area;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootMeasurementCodec;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

/** 服务端主线程的 L2 入口，使用世界共享的延迟提交与容量账本。 */
public final class LootMeasurementData {
    private final Area<LootMeasurementShard> area;

    LootMeasurementData(Area<LootMeasurementShard> area) {
        this.area = area;
    }

    /** 所有维度共享分片，环境差异通过复合指纹区分。 */
    public static LootMeasurementData get(ServerLevel level) {
        return LootCacheStorage.get(level.getServer()).measurements();
    }

    /** 仅在指纹匹配时读取证据，命中只更新内存热度。 */
    public @Nullable SimulationMeasurement lookup(MeasurementFingerprint fingerprint) {
        var slot = area.slots().get(LootMeasurementShard.bucket(fingerprint));
        var entry = slot.read().find(fingerprint);
        if (entry == null) return null;
        long now = System.currentTimeMillis();
        entry.touch(now);
        slot.touch(now);
        return entry.measurement();
    }

    /** 将已校验代次的最终测量登记为待提交，预览及失败结果由调用方过滤。 */
    public void put(MeasurementFingerprint fingerprint, SimulationMeasurement measurement, boolean baseline) {
        var slot = area.slots().get(LootMeasurementShard.bucket(fingerprint));
        var shard = slot.read();
        var existing = shard.find(fingerprint);
        if (existing != null && existing.measurement().equals(measurement)) return;
        byte[] body = LootMeasurementCodec.encode(measurement);
        if (body == null) return;
        long now = System.currentTimeMillis();
        var merged = shard.add(fingerprint, measurement, body, baseline, now);
        if (merged.value() == shard) return;
        slot.touch(now);
        slot.replace(merged);
        area.trim();
    }
}
