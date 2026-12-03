package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.Map;

/** 条件的语义身份或本代出处身份；opaque 出处只用于保序去重，不作为运行时覆盖键。 */
public record ConditionIdentity(String key, boolean semantic) implements Comparable<ConditionIdentity> {
    /** 手工声明或无法编码的条件使用独立出处，复制节点时保留该值。 */
    public static ConditionIdentity occurrence() {
        return new ConditionIdentity(UUID.randomUUID().toString(), false);
    }

    /** 有稳定结构位置的控制流出处，始终保持不可覆盖。 */
    static ConditionIdentity controlFlow(String source) {
        return new ConditionIdentity(hash("control-flow:" + source), false);
    }

    /** 使用实际注册表上下文编码条件；编码失败的扩展保留 opaque 出处。 */
    public static ConditionIdentity ofRaw(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        try {
            JsonElement encoded = LootItemCondition.DIRECT_CODEC.encodeStart(ops, condition).result().orElse(null);
            if (encoded != null) return new ConditionIdentity(hash(canonicalJson(encoded).toString()), true);
        } catch (RuntimeException exception) {
            // 第三方 Codec 可以要求未提供的上下文；这种条件仍展示，但不伪造可覆盖身份。
        }
        return occurrence();
    }

    /** 节点身份不依赖描述文本、对象地址或展示行。 */
    public static ConditionIdentity of(LootConditionInfo info) {
        return info.identity();
    }

    /** 只有可复现语义身份可参与场景覆盖。 */
    public static boolean isStable(LootConditionInfo info) {
        return info.identity().semantic();
    }

    @Override
    public int compareTo(ConditionIdentity other) {
        int compared = key.compareTo(other.key);
        return compared != 0 ? compared : Boolean.compare(semantic, other.semantic);
    }

    /** 合成条件由逻辑形态及子条件决定，语义键与展示出处的生命周期独立。 */
    public static String fingerprint(LootConditionInfo condition) {
        if (isStable(condition)) return of(condition).key();
        return condition.conditionType() + "|" + condition.kind() + "|" + condition.probability()
                + "|" + condition.logicChildren().stream().map(ConditionIdentity::fingerprint).toList();
    }

    /** 按键规范化对象，保留数组中有语义的执行顺序。 */
    public static JsonElement canonicalJson(JsonElement value) {
        if (value.isJsonObject()) {
            JsonObject sorted = new JsonObject();
            value.getAsJsonObject().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> sorted.add(entry.getKey(), canonicalJson(entry.getValue())));
            return sorted;
        }
        if (value.isJsonArray()) {
            JsonArray array = new JsonArray();
            value.getAsJsonArray().forEach(child -> array.add(canonicalJson(child)));
            return array;
        }
        return value;
    }

    private static String hash(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable in this JVM", exception);
        }
    }
}
