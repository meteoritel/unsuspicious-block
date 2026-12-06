package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost;
import com.meteorite.unsuspiciousblock.core.pan.variant.ShimmerVariants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BrushableBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 从实际游戏入口和明确的数据包声明中收集独立抽取证据。 */
final class LootEntryFacts {
    private static final String CHEST_PATH = "chests/";
    private static final ResourceLocation APPEND_LOOT = ResourceLocation.withDefaultNamespace("append_loot");
    private static final ResourceLocation RULE_PROCESSOR = ResourceLocation.withDefaultNamespace("rule");
    private static final String PROCESSOR_LIST = "worldgen/processor_list";
    private static final FileToIdConverter ENTRIES = FileToIdConverter.json(Constants.MOD_ID + "/loot_invocation_entries");
    private static final Set<String> ENTRY_FIELDS = Set.of("schema_version", "table", "host", "tool", "preferred");
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_ENTRY_BYTES = 32 * 1024;

    private LootEntryFacts() {}

    /**
     * 单条独立抽取证据。
     *
     * @param preferred 数据包声明该入口为表的推荐默认视图；缺省或非布尔时为 {@code false}
     */
    record Entry(ResourceLocation id, ResourceLocation table, LootHost host, ResourceLocation tool,
                 boolean conventional, boolean preferred) {}

    static Map<ResourceLocation, Entry> capture(ResourceManager resources, Set<ResourceLocation> tables) {
        Map<ResourceLocation, Entry> entries = new LinkedHashMap<>();
        BuiltInLootTables.all().forEach(key -> {
            ResourceLocation id = key.location();
            if (id.getPath().startsWith(CHEST_PATH)) add(entries, tables, id, Host.CHEST);
        });
        for (var key : Set.of(BuiltInLootTables.DESERT_WELL_ARCHAEOLOGY, BuiltInLootTables.DESERT_PYRAMID_ARCHAEOLOGY,
                BuiltInLootTables.TRAIL_RUINS_ARCHAEOLOGY_COMMON, BuiltInLootTables.TRAIL_RUINS_ARCHAEOLOGY_RARE,
                BuiltInLootTables.OCEAN_RUIN_WARM_ARCHAEOLOGY, BuiltInLootTables.OCEAN_RUIN_COLD_ARCHAEOLOGY)) {
            add(entries, tables, key.location(), Host.BRUSH);
        }
        add(entries, tables, BuiltInLootTables.FISHING.location(), Host.FISHING);
        for (var variant : Set.of(ShimmerVariants.WATER, ShimmerVariants.GLIMMER)) {
            add(entries, tables, variant.lootTable().location(), Host.PANNING);
        }
        var processors = FileToIdConverter.json(PROCESSOR_LIST).listMatchingResources(resources);
        processors.keySet().stream().sorted().forEach(id -> {
            JsonObject processorList = read(id, processors.get(id));
            if (processorList == null || !processorList.has("processors") || !processorList.get("processors").isJsonArray()) return;
            for (var element : processorList.getAsJsonArray("processors")) {
                if (!element.isJsonObject()) continue;
                var processor = element.getAsJsonObject();
                if (!RULE_PROCESSOR.equals(id(processor, "processor_type"))
                        || !processor.has("rules") || !processor.get("rules").isJsonArray()) continue;
                for (var rule : processor.getAsJsonArray("rules")) {
                    if (!rule.isJsonObject()) continue;
                    var state = object(rule.getAsJsonObject(), "output_state");
                    var modifier = object(rule.getAsJsonObject(), "block_entity_modifier");
                    if (state == null || modifier == null || !APPEND_LOOT.equals(id(modifier, "type"))) continue;
                    var blockId = id(state, "Name");
                    var table = id(modifier, "loot_table");
                    if (blockId == null || table == null || !BuiltInRegistries.BLOCK.containsKey(blockId)) continue;
                    var block = BuiltInRegistries.BLOCK.get(blockId);
                    if (block instanceof BrushableBlock) {
                        add(entries, tables, table, Host.BRUSH);
                    } else if (block instanceof ChestBlock || block instanceof BarrelBlock || block instanceof DispenserBlock
                            || block instanceof HopperBlock || block instanceof ShulkerBoxBlock) {
                        add(entries, tables, table, Host.CHEST);
                    }
                }
            }
        });
        ENTRIES.listMatchingResources(resources).forEach((file, resource) -> {
            JsonObject json = read(file, resource);
            if (json == null) return;
            try {
                var version = json.get("schema_version");
                if (!ENTRY_FIELDS.containsAll(json.keySet()) || version == null || !version.isJsonPrimitive()
                        || !version.getAsJsonPrimitive().isNumber() || version.getAsBigDecimal().intValueExact() != SCHEMA_VERSION) {
                    throw new IllegalArgumentException("Unsupported loot entry schema");
                }
                ResourceLocation table = id(json, "table");
                if (table == null || !tables.contains(table)) throw new IllegalArgumentException("Unknown loot table");
                Host host = Host.parse(id(json, "host"));
                ResourceLocation tool = json.has("tool") ? id(json, "tool") : BuiltInRegistries.ITEM.getKey(host.tool());
                if (tool == null || !BuiltInRegistries.ITEM.containsKey(tool)) {
                    throw new IllegalArgumentException("Unknown loot entry tool");
                }
                ResourceLocation entry = ENTRIES.fileToId(file);
                if (entries.containsKey(entry)) throw new IllegalArgumentException("Reserved loot entry ID");
                entries.put(entry, new Entry(entry, table, host.context(), tool, false, preferred(json)));
            } catch (IllegalArgumentException | ArithmeticException failure) {
                Constants.LOG.warn("{}Invalid loot invocation entry {}: {}", Constants.LOG_TAG, file, failure.getMessage());
            }
        });
        return Map.copyOf(entries);
    }

    private static void add(Map<ResourceLocation, Entry> entries, Set<ResourceLocation> tables, ResourceLocation id, Host host) {
        if (tables.contains(id)) {
            entries.putIfAbsent(id, new Entry(id, id, host.context(), BuiltInRegistries.ITEM.getKey(host.tool()), true, false));
        }
    }

    private static @Nullable JsonObject read(ResourceLocation id, Resource resource) {
        try (var stream = resource.open()) {
            byte[] bytes = stream.readNBytes(MAX_ENTRY_BYTES + 1);
            if (bytes.length > MAX_ENTRY_BYTES) throw new IllegalArgumentException("Resource exceeds size limit");
            var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            return json.isJsonObject() ? json.getAsJsonObject() : null;
        } catch (IOException | RuntimeException failure) {
            Constants.LOG.warn("{}Failed to read loot entry evidence {}: {}", Constants.LOG_TAG, id, failure.getMessage());
            return null;
        }
    }

    private static @Nullable JsonObject object(JsonObject owner, String field) {
        var value = owner.get(field);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    /** 读取可选的推荐标记；字段缺失或不是布尔值时按未声明处理，不影响其余字段解析。 */
    private static boolean preferred(JsonObject owner) {
        var value = owner.get("preferred");
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
                && value.getAsBoolean();
    }

    private static @Nullable ResourceLocation id(JsonObject owner, String field) {
        var value = owner.get(field);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? ResourceLocation.tryParse(value.getAsString()) : null;
    }

    private enum Host {
        CHEST, BRUSH, FISHING, PANNING;

        static Host parse(@Nullable ResourceLocation id) {
            if (id == null || !id.getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE)) {
                throw new IllegalArgumentException("Unknown loot entry host");
            }
            return switch (id.getPath()) {
                case "chest" -> CHEST;
                case "brush" -> BRUSH;
                case "fishing" -> FISHING;
                case "panning" -> PANNING;
                default -> throw new IllegalArgumentException("Unknown loot entry host");
            };
        }

        LootHost context() {
            return switch (this) {
                case CHEST -> LootHost.chest(false);
                case BRUSH -> LootHost.chest(true);
                case FISHING -> LootHost.fishing();
                case PANNING -> LootHost.panning();
            };
        }

        Item tool() {
            return switch (this) {
                case CHEST -> Items.AIR;
                case BRUSH -> Items.BRUSH;
                case FISHING -> Items.FISHING_ROD;
                case PANNING -> ModItems.COPPER_PAN;
            };
        }
    }
}
