package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalLogState.TableLogHistory;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry.GameTimestamp;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/** 日志摘要的线路形态，表元数据和欢迎页预览可独立于历史展示。 */
public final class JournalLogSummary {
    private static final Comparator<GameTimestamp> TIME = Comparator.comparingLong(GameTimestamp::gameTime)
            .thenComparingLong(GameTimestamp::dayTime);
    private static final Comparator<ExcavationLogEntry> RECENCY = Comparator
            .comparing(ExcavationLogEntry::lastUpdated, TIME)
            .thenComparing(ExcavationLogEntry::created, TIME)
            .thenComparing(ExcavationLogEntry::entryId);

    private JournalLogSummary() {}

    /** 目录排序及单表统计。 */
    public record Table(@Nullable Long firstGameTime, @Nullable Long firstDayTime, @Nullable LootSourceType firstSource,
                        @Nullable GameTimestamp latest, int count, int noted, int retention) {
        public Table {
            if (noted < 0 || noted > count || retention < 1) {
                throw new IllegalArgumentException("Invalid archaeology log table summary");
            }
        }

        public Table emptyEntries() {
            return new Table(firstGameTime, firstDayTime, firstSource, null, 0, 0, retention);
        }
    }

    /** 单个最新根表记录的显示字段。 */
    public record Preview(ResourceLocation tableId, GameTimestamp updated, Map<String, Integer> loot) {
    }

    /** 全局数据随摘要和日志事务一起提交。 */
    public record Totals(int limit, int count, int noted, Map<ResourceLocation, Long> sourceCounts,
                         @Nullable Preview latest) {
        public static final Totals EMPTY = new Totals(0, 0, 0, Map.of(), null);

        public Totals {
            sourceCounts = copyPositiveCounts(sourceCounts);
        }

        /** 返回指定来源的累计次数；未知来源返回 0。 */
        public long sourceCount(@Nullable LootSourceType source) {
            return source == null ? 0L : sourceCount(source.id());
        }

        /** 返回指定来源 ID 的累计次数；未记录返回 0。 */
        public long sourceCount(ResourceLocation sourceId) {
            return sourceCounts.getOrDefault(sourceId, 0L);
        }
    }

    record Projection(Table summary, Map<ResourceLocation, Long> sourceCounts, @Nullable ExcavationLogEntry latestRoot) {
        Projection {
            sourceCounts = copyPositiveCounts(sourceCounts);
        }
    }

    static Projection project(ResourceLocation tableId, TableLogHistory history) {
        GameTimestamp latest = null;
        ExcavationLogEntry latestRoot = null;
        int noted = 0;
        for (ExcavationLogEntry entry : history.getEntries()) {
            if (entry.hasNote()) noted++;
            if (latest == null || TIME.compare(entry.lastUpdated(), latest) > 0) latest = entry.lastUpdated();
            // 欢迎页“最近发现”固定展示父表（根表）及其完整掉落，跳过同一抽取写入子表的镜像记录。
            if (entry.tableStack() != null && !entry.tableStack().isEmpty()
                    && !tableId.equals(entry.tableStack().getFirst())) continue;
            if (latestRoot == null || RECENCY.compare(entry, latestRoot) > 0) latestRoot = entry;
        }
        Table summary = new Table(history.getFirstUnlockedGameTime(), history.getFirstUnlockedDayTime(),
                history.getFirstUnlockLootSource(), latest, history.getTotalEntryCount(), noted, history.getRetentionLimit());
        return new Projection(summary, history.getLifetimeSourceCounts(), latestRoot);
    }

    static Totals totals(Map<ResourceLocation, Projection> tables, int limit) {
        long count = 0;
        long noted = 0;
        Map<ResourceLocation, Long> sourceCounts = new LinkedHashMap<>();
        ResourceLocation latestTable = null;
        ExcavationLogEntry latest = null;
        for (Map.Entry<ResourceLocation, Projection> table : tables.entrySet()) {
            Projection projection = table.getValue();
            count += projection.summary().count();
            noted += projection.summary().noted();
            projection.sourceCounts().forEach((sourceId, value) -> sourceCounts.merge(
                    sourceId, value, (current, add) -> current >= Long.MAX_VALUE - add ? Long.MAX_VALUE : current + add));
            if (projection.latestRoot() != null && (latest == null || RECENCY.compare(projection.latestRoot(), latest) > 0)) {
                latest = projection.latestRoot();
                latestTable = table.getKey();
            }
        }
        Preview preview = latest == null ? null : new Preview(latestTable, latest.lastUpdated(),
                latest.actualLoot().isEmpty() ? latest.expectedLoot() : latest.actualLoot());
        return new Totals(limit, (int) Math.min(Integer.MAX_VALUE, count), (int) Math.min(Integer.MAX_VALUE, noted),
                sourceCounts, preview);
    }

    private static Map<ResourceLocation, Long> copyPositiveCounts(Map<ResourceLocation, Long> counts) {
        var positive = new LinkedHashMap<ResourceLocation, Long>();
        counts.forEach((id, value) -> {
            if (id != null && value != null && value > 0L) positive.put(id, value);
        });
        return Map.copyOf(positive);
    }
}
