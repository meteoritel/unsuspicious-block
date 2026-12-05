package com.meteorite.unsuspiciousblock.client.state;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalUiPreferencesStore;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 按存档、玩家与调用地址保存场景选择，由当代描述重新校验。 */
public final class SimulationPreferenceStore {
    private SimulationPreferenceStore() {
    }

    /** 一次调用的当前条件、环境及参数。 */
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

        /** 保留场景的原始选择，包括关闭来源的条件。 */
        public SimulationInput input() {
            return new SimulationInput(conditions, disabledMods, params, environment);
        }
    }

    /** 读取指定地址保存的选择。 */
    public static @Nullable Selection get(LootInvocationAddress address) {
        return parseSelection(JournalUiPreferencesStore.getSimulationPreference(addressKey(address)), false);
    }

    /** 旧表级偏好的缺省环境依赖服务端签发说明。 */
    public static boolean hasLegacy(ResourceLocation table) {
        return JournalUiPreferencesStore.getSimulationPreference(table.toString()) != null;
    }

    /** 旧表级数据只由默认入口消费一次。 */
    public static @Nullable Selection takeLegacy(ResourceLocation table, boolean hasNaturalEnvironment) {
        return parseSelection(JournalUiPreferencesStore.takeSimulationPreference(table.toString()), hasNaturalEnvironment);
    }

    /** 恢复调用地址下单独保存的编辑草稿。 */
    public static @Nullable Selection getDraft(LootInvocationAddress address) {
        return parseSelection(JournalUiPreferencesStore.getSimulationPreference(draftKey(address)), false);
    }

    /** 已应用或取消的编辑草稿从当前地址移除。 */
    public static void discardDraft(LootInvocationAddress address) {
        JournalUiPreferencesStore.takeSimulationPreference(draftKey(address));
    }

    /** 保存一份通过当前调用约束的未提交编辑。 */
    public static void putDraft(LootInvocationAddress address, Selection selection) {
        put(draftKey(address), selection);
    }

    private static @Nullable Selection parseSelection(@Nullable String json, boolean hasNaturalEnvironment) {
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

    /** 保存当前调用地址的条件、环境及参数。 */
    public static void put(LootInvocationAddress address, Selection selection) {
        put(addressKey(address), selection);
    }

    private static void put(String key, Selection selection) {
        JsonObject object = new JsonObject();
        object.add("conditions", writeStrings(selection.conditions()));
        object.add("disabled_mods", writeStrings(selection.disabledMods()));
        object.addProperty("environment", selection.environment().name());
        object.addProperty("luck", selection.params().luck());
        object.addProperty("tool", selection.params().toolId().toString());
        JsonObject levels = new JsonObject();
        selection.params().toolEnchantments().forEach((id, value) -> levels.addProperty(id.toString(), value));
        object.add("enchantments", levels);
        JournalUiPreferencesStore.setSimulationPreference(key, object.toString());
    }

    private static String addressKey(LootInvocationAddress address) {
        return "call/" + encodeAddress(address);
    }

    private static String draftKey(LootInvocationAddress address) {
        return "draft/" + encodeAddress(address);
    }

    /** 持久化连续调用边，重开时按服务端当代目录重新签发。 */
    public static String encodeAddress(LootInvocationAddress address) {
        JsonArray encoded = new JsonArray();
        encoded.add(address.kind().name());
        encoded.add(address.entryId().toString());
        encoded.add(address.rootTable().toString());
        for (LootCallSite call : address.path()) {
            JsonArray edge = new JsonArray();
            edge.add(call.source().toString());
            edge.add(call.target().toString());
            edge.add(call.position());
            edge.add(call.kind().name());
            encoded.add(edge);
        }
        return encoded.toString();
    }

    /** 读取本地保存地址；调用引用由服务端重新签发。 */
    public static @Nullable LootInvocationAddress decodeAddress(String value) {
        if (value.isEmpty()) return null;
        try {
            var address = JsonParser.parseString(value).getAsJsonArray();
            List<LootCallSite> path = new ArrayList<>();
            for (int index = 3; index < address.size(); index++) {
                var edge = address.get(index).getAsJsonArray();
                path.add(new LootCallSite(ResourceLocation.parse(edge.get(0).getAsString()),
                        ResourceLocation.parse(edge.get(1).getAsString()), edge.get(2).getAsString(),
                        LootCallSite.Kind.valueOf(edge.get(3).getAsString())));
            }
            return new LootInvocationAddress(LootInvocationAddress.Kind.valueOf(address.get(0).getAsString()),
                    ResourceLocation.parse(address.get(1).getAsString()),
                    ResourceLocation.parse(address.get(2).getAsString()), path);
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException | JsonParseException exception) {
            return null;
        }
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
