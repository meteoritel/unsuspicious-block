package com.meteorite.unsuspiciousblock.client.state;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalUiPreferencesStore;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 按存档与玩家保存每表结构化选择（已勾选条件集 + 装备与幸运参数）；恢复时由当前目录再次校验。 */
public final class SimulationPreferenceStore {
    private SimulationPreferenceStore() {
    }

    /** 同一张表的当前条件勾选集合与参数。 */
    public record Selection(List<String> conditions, List<String> disabledMods, ScenarioParams params,
                            Environment environment) {
        public Selection {
            conditions = SimulationInput.canonicalize(conditions);
            disabledMods = SimulationInput.canonicalize(disabledMods);
        }

        /** 从当前草稿保留完整的环境及控件选择。 */
        public Selection(SimulationInput input) {
            this(input.enabledConditions(), input.disabledMods(), input.params(), input.environment());
        }
    }

    /** 读取已保存的单表选择；不存在或格式损坏时返回 {@code null}。 */
    public static @Nullable Selection get(ResourceLocation table) {
        return get(table, false);
    }

    /** 读取已保存的单表选择；旧版缺失环境口径且未勾选条件时按表默认口径迁移。 */
    public static @Nullable Selection get(ResourceLocation table, boolean hasNaturalEnvironment) {
        String json = JournalUiPreferencesStore.getSimulationPreference(table.toString());
        if (json == null) {
            return null;
        }
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            List<String> conditions = readStrings(object, "conditions");
            List<String> disabledMods = readStrings(object, "disabled_mods");
            Map<ResourceLocation, Integer> levels = new LinkedHashMap<>();
            if (object.has("enchantments") && object.get("enchantments").isJsonObject()) {
                object.getAsJsonObject("enchantments").entrySet().forEach(entry ->
                        levels.put(ResourceLocation.parse(entry.getKey()), entry.getValue().getAsInt()));
            }
            Environment environment;
            if (object.has("environment")) {
                environment = Environment.valueOf(object.get("environment").getAsString());
            } else if (conditions.isEmpty()) {
                environment = hasNaturalEnvironment ? Environment.NATURAL : Environment.ALL;
            } else {
                environment = Environment.SPECIFIC;
            }
            return new Selection(conditions, disabledMods, new ScenarioParams(
                    object.get("luck").getAsFloat(),
                    ResourceLocation.parse(object.get("tool").getAsString()),
                    levels), environment);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 保存单表当前条件勾选集合与参数。 */
    public static void put(ResourceLocation table, Selection selection) {
        JsonObject object = new JsonObject();
        object.add("conditions", writeStrings(selection.conditions()));
        object.add("disabled_mods", writeStrings(selection.disabledMods()));
        object.addProperty("environment", selection.environment().name());
        object.addProperty("luck", selection.params().luck());
        object.addProperty("tool", selection.params().toolId().toString());
        JsonObject levels = new JsonObject();
        selection.params().toolEnchantments().forEach((id, value) -> levels.addProperty(id.toString(), value));
        object.add("enchantments", levels);
        JournalUiPreferencesStore.setSimulationPreference(table.toString(), object.toString());
    }

    private static List<String> readStrings(JsonObject object, String key) {
        List<String> strings = new ArrayList<>();
        if (object.get(key) instanceof JsonArray array) {
            for (JsonElement element : array) {
                if (element.isJsonPrimitive()) strings.add(element.getAsString());
            }
        }
        return strings;
    }

    private static JsonArray writeStrings(List<String> strings) {
        JsonArray array = new JsonArray();
        strings.forEach(array::add);
        return array;
    }

    /** 若存在脏数据则立即刷盘。 */
    public static void flush() {
        JournalUiPreferencesStore.flushIfDirty();
    }
}
