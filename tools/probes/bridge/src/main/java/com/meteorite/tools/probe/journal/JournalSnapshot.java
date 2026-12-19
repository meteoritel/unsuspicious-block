package com.meteorite.tools.probe.journal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 服务端日志与客户端镜像共用的报告字段。 */
public final class JournalSnapshot {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();

    private JournalSnapshot() {}

    /** 将指定表的进度投影为报告，日志字段由各端按已加载状态填充。 */
    public static Map<String, Object> progress(ArchaeologyJournalState state, ResourceLocation id) {
        var progress = state.getTable(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unlocked", progress != null && progress.isUnlocked());
        result.put("allItemsUnlocked", progress != null && progress.isAllItemsUnlocked());
        result.put("claimed", progress != null && progress.isCompletionRewardClaimed());
        Map<String, Object> items = new LinkedHashMap<>();
        if (progress != null) {
            progress.getItemSignatures().forEach(signature -> items.put(signature.toStoredKey(),
                    new Item(signature.itemId().toString(), signature.type().toString(), signature.data(),
                            progress.isItemUnlocked(signature), progress.getItemCount(signature))));
        }
        result.put("items", items);
        result.put("logs", List.of());
        result.put("history", null);
        return result;
    }

    /** 返回按原顺序投影的日志，世界时间使用十进制字符串。 */
    public static List<?> entries(List<ExcavationLogEntry> entries) {
        return entries.stream().map(entry -> {
            var context = entry.context();
            var pos = context.pos();
            var stack = entry.tableStack();
            return new Entry(entry.entryId().toString(), entry.expectedLoot(), entry.actualLoot(), sourceId(entry.lootSource()),
                    new Context(String.valueOf(context.dimensionId()), id(context.sourceBlockId()),
                            id(context.structureId()), String.valueOf(context.biomeId()), new int[]{pos.getX(), pos.getY(), pos.getZ()}),
                    time(entry.createdGameTime(), entry.createdDayTime()), time(entry.lastUpdatedGameTime(), entry.lastUpdatedDayTime()),
                    entry.note(), stack == null ? null : stack.stream().map(ResourceLocation::toString).toList());
        }).toList();
    }

    /** 返回首解锁时间与来源，尚无记录的值保留为 null。 */
    public static Map<String, String> firstUnlock(@Nullable Long gameTime, @Nullable Long dayTime,
                                                  @Nullable LootSourceType source) {
        Map<String, String> first = new LinkedHashMap<>(time(gameTime, dayTime));
        first.put("source", sourceId(source));
        return first;
    }

    /** 序列化报告并保留 null 字段。 */
    public static String json(@Nullable Object snapshot) {
        return JSON.toJson(snapshot);
    }

    private static Map<String, String> time(@Nullable Long gameTime, @Nullable Long dayTime) {
        Map<String, String> time = new LinkedHashMap<>();
        time.put("gameTime", gameTime == null ? null : gameTime.toString());
        time.put("dayTime", dayTime == null ? null : dayTime.toString());
        return time;
    }

    private static @Nullable String id(@Nullable ResourceLocation id) {
        return id == null ? null : id.toString();
    }

    private static @Nullable String sourceId(@Nullable LootSourceType source) {
        return source == null ? null : source.id().toString();
    }

    private record Item(String itemId, String type, @Nullable String data, boolean unlocked, int count) {}

    private record Context(String dimension, @Nullable String block, @Nullable String structure, String biome, int[] pos) {}

    private record Entry(String id, Map<String, Integer> expected, Map<String, Integer> actual, @Nullable String source,
                         Context context, Map<String, String> created, Map<String, String> updated,
                         String note, @Nullable List<String> tableStack) {}

    /** 返回概率的报告类型与该类型携带的数值或原因。 */
    public static Map<String, ?> probability(Probability probability) {
        if (probability == null) return Map.of("kind", "NONE");
        var kind = probability.getClass().getSimpleName();
        return switch (probability) {
            case Probability.Unknown unknown -> Map.of("kind", kind, "reason", unknown.reason().toString());
            case Probability.Excluded(var owners) -> owners.isEmpty() ? Map.of("kind", kind)
                    : Map.of("kind", kind, "owners", owners);
            case Probability.SampleMiss ignored -> Map.of("kind", kind);
            case Probability.Witness ignored -> Map.of("kind", kind);
            case Probability.NeedsCondition ignored -> Map.of("kind", kind);
            default -> Map.of("kind", kind, "lower", probability.lowerBound(), "upper", probability.upperBound());
        };
    }
}
