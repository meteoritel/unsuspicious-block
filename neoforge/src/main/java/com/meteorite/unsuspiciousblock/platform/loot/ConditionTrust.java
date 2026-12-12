package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Target;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

/** 服务端配置精确匹配已安装的条件提供方。 */
record ConditionTrust(Set<Provider> providers) {
    record Provider(ResourceLocation type, String source, String version) {}

    static ConditionTrust load() {
        var file = Services.PLATFORM.getGameDir().resolve("config").resolve(Constants.MOD_ID)
                .resolve("condition-trust.json");
        if (Files.notExists(file)) {
            return new ConditionTrust(Set.of());
        }
        try (var reader = Files.newBufferedReader(file)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            var version = root.getAsJsonPrimitive("schema_version");
            if (!root.keySet().equals(Set.of("schema_version", "allow")) || !version.isNumber()
                    || version.getAsBigDecimal().intValueExact() != 1) {
                throw new IllegalArgumentException("Invalid condition trust schema");
            }
            Set<Provider> providers = new HashSet<>();
            for (JsonElement entry : root.getAsJsonArray("allow")) {
                var row = entry.getAsJsonObject();
                if (!row.keySet().equals(Set.of("condition_type", "source_id", "semantic_version"))) {
                    throw new IllegalArgumentException("Invalid provider fields");
                }
                providers.add(new Provider(ResourceLocation.parse(field(row, "condition_type")),
                        field(row, "source_id"), field(row, "semantic_version")));
            }
            return new ConditionTrust(Set.copyOf(providers));
        } catch (IOException | RuntimeException failure) {
            Constants.LOG.warn("{}Invalid condition-trust.json, condition trials disabled: {}",
                    Constants.LOG_TAG, failure.getClass().getSimpleName());
            return new ConditionTrust(Set.of());
        }
    }

    private static String field(JsonObject row, String name) {
        var field = row.getAsJsonPrimitive(name);
        if (!field.isString() || field.getAsString().isBlank() || field.getAsString().contains("*")) {
            throw new IllegalArgumentException("Invalid provider identity");
        }
        return field.getAsString();
    }

    boolean permits(Target target) {
        return providers.contains(new Provider(target.typeId(), target.sourceId(), target.semanticVersion()));
    }
}
