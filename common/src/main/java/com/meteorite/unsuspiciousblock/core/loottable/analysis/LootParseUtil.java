package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.Constants;
import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 战利品表 JSON 解析公共工具方法——消除 {@link LootConditionHandlers}、
 * {@link LootFunctionHandlers} 与战利品表编译/投影各层中重复的类型名规范化、
 * JSON 字段读取、条件数组分析与条件链拼接逻辑。
 * <p>
 * 条件描述沿用 {@link LootConditionInfo} 的身份和场景元数据。
 */
public final class LootParseUtil {

    private LootParseUtil() {
    }

    /**
     * 规范化战利品表条件/函数的类型名，去除命名空间前缀。
     * 例：{@code "minecraft:random_chance"} → {@code "random_chance"}
     */
    public static String normalizeType(String type) {
        if (type == null || type.isEmpty()) {
            return "";
        }
        int colonIndex = type.indexOf(':');
        return colonIndex >= 0 ? type.substring(colonIndex + 1) : type;
    }

    /**
     * 从 JSON 对象中读取字符串字段，缺失时返回 fallback。
     */
    public static String getString(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Loot field " + key + " must be a string");
        }
        return value.getAsString();
    }

    /**
     * 从 JSON 对象中解析 conditions 数组，返回可读的条件信息列表。
     * 解析失败的条件记一条告警并降级为 fallback 描述，不中断整张表的解析。
     */
    public static List<LootConditionInfo> parseConditions(JsonObject object, DynamicOps<JsonElement> lootOps,
                                                          LootConditionDescriptions descriptions) {
        if (!object.has("conditions") || !object.get("conditions").isJsonArray()) {
            return List.of();
        }
        List<LootItemCondition> parsedConditions = new ArrayList<>();
        for (JsonElement element : object.getAsJsonArray("conditions")) {
            var result = LootItemCondition.DIRECT_CODEC.parse(lootOps, element);
            result.result().ifPresentOrElse(
                    parsedConditions::add,
                    () -> {
                        ResourceLocation conditionId = extractTypeId(element, "condition");
                        String conditionType = conditionId != null ? conditionId.toString() : "<unknown>";
                        Constants.LOG.warn(Constants.LOG_TAG + "Failed to decode loot condition: condition={}, error={}",
                                conditionType, result.error().map(Object::toString).orElse("unknown"));
                        parsedConditions.add(null);
                    });
        }
        List<LootConditionInfo> conditions = new ArrayList<>();
        int parsedIndex = 0;
        for (JsonElement element : object.getAsJsonArray("conditions")) {
            LootItemCondition condition = parsedConditions.get(parsedIndex++);
            if (condition != null) {
                conditions.addAll(LootConditionHandlers.analyzeAll(List.of(condition), lootOps, descriptions));
            } else {
                conditions.add(LootConditionHandlers.unreadable(
                        LootConditionHandlers.fallbackInfo(extractTypeId(element, "condition"))));
            }
        }
        return conditions;
    }

    /**
     * 从 JSON 元素中读取指定字段的类型 id，字段缺失或非字符串时返回 {@code null}。
     */
    @Nullable
    public static ResourceLocation extractTypeId(JsonElement element, String fieldName) {
        if (!element.isJsonObject()) {
            return null;
        }
        JsonElement typeElement = element.getAsJsonObject().get(fieldName);
        if (typeElement == null || !typeElement.isJsonPrimitive()
                || !typeElement.getAsJsonPrimitive().isString()) {
            return null;
        }
        return ResourceLocation.tryParse(typeElement.getAsString());
    }

    /**
     * 把新增条件追加到已继承的条件链之后，返回新的不可变列表。
     * <p>
     * 遍历方向是"由外到内"，每层把自己追加一次，因此最终顺序是
     * <b>最外层在前、最内层在后</b>；{@code LootAcquisitionPath.allConditions()} 的
     * 展示顺序依赖这个次序，不可改动。新增为空时原样返回，避免无谓复制。
     */
    public static List<LootConditionInfo> appendConditions(List<LootConditionInfo> inherited,
                                                           List<LootConditionInfo> added) {
        if (added.isEmpty()) {
            return inherited;
        }
        List<LootConditionInfo> merged = new ArrayList<>(inherited.size() + added.size());
        merged.addAll(inherited);
        merged.addAll(added);
        return List.copyOf(merged);
    }

}
