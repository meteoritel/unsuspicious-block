package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogCategoryDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootDebugMode;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Items;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 考古笔记目录分类加载器——从 Data Pack 读取 type 映射与高优先级特殊判定。
 */
final class JournalCategoryLoader {
    private static final String DIRECTORY = "journal_categories";
    private static final ResourceLocation OTHER_ID =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "other");
    // 调试分类的资源文件名；与 LootDebugMode 共用同一个常量，避免两处写法漂移
    private static final String DEBUG_CATEGORY_PATH = LootDebugMode.DEBUG_CATEGORY_FILE;

    private JournalCategoryLoader() {
    }

    static CategorySet load(ResourceManager manager) {
        List<CategoryRule> loaded = new ArrayList<>();
        Map<ResourceLocation, Resource> resources = manager.listResources(
                DIRECTORY, id -> id.getPath().endsWith(".json"));
        for (Map.Entry<ResourceLocation, Resource> entry : resources.entrySet()) {
            ResourceLocation categoryId = fileToCategoryId(entry.getKey());
            // 调试分类只在调试模式下加载；关闭时它连定义都不存在，客户端也就看不到这个页签
            if (!LootDebugMode.isEnabled() && DEBUG_CATEGORY_PATH.equals(categoryId.getPath())) {
                continue;
            }
            try (Reader reader = entry.getValue().openAsReader()) {
                loaded.add(parse(categoryId, JsonParser.parseReader(reader).getAsJsonObject()));
            } catch (Exception exception) {
                Constants.LOG.error(Constants.LOG_TAG + "Failed to load archaeology journal category resource {}", entry.getKey(), exception);
            }
        }
        loaded.sort(Comparator.comparingInt((CategoryRule value) -> value.definition().order())
                .thenComparing(value -> value.definition().id().toString()));
        if (loaded.stream().noneMatch(value -> value.definition().id().equals(OTHER_ID))) {
            Constants.LOG.warn(Constants.LOG_TAG + "Archaeology journal is missing fallback category {}", OTHER_ID);
        }
        return new CategorySet(List.copyOf(loaded));
    }

    private static ResourceLocation fileToCategoryId(ResourceLocation fileId) {
        String path = fileId.getPath();
        String prefix = DIRECTORY + "/";
        String value = path.startsWith(prefix) ? path.substring(prefix.length()) : path;
        if (value.endsWith(".json")) {
            value = value.substring(0, value.length() - 5);
        }
        return ResourceLocation.fromNamespaceAndPath(fileId.getNamespace(), value);
    }

    private static CategoryRule parse(ResourceLocation id, JsonObject object) {
        CatalogCategoryDefinition definition = new CatalogCategoryDefinition(
                id,
                string(object, "translation_key", ""),
                string(object, "fallback", id.getPath()),
                string(object, "description_key", ""),
                string(object, "description_fallback", ""),
                parseId(string(object, "icon", "minecraft:book"), "minecraft:book"),
                integer(object, "order", 0));
        Set<ResourceLocation> types = parseIds(object.getAsJsonArray("types"));
        List<SpecialRule> specials = new ArrayList<>();
        JsonArray array = object.getAsJsonArray("special_rules");
        if (array != null) {
            for (JsonElement element : array) {
                specials.add(parseSpecial(element.getAsJsonObject()));
            }
        }
        ResourceLocation defaultTool = parseId(string(object, "default_tool", "minecraft:air"), "minecraft:air");
        if (!BuiltInRegistries.ITEM.containsKey(defaultTool)) {
            Constants.LOG.warn(Constants.LOG_TAG + "Catalog category {} has unknown default tool {}; using an empty hand", id, defaultTool);
            defaultTool = BuiltInRegistries.ITEM.getKey(Items.AIR);
        }
        return new CategoryRule(definition, defaultTool, Set.copyOf(types), List.copyOf(specials),
                integer(object, "priority", 0));
    }

    private static SpecialRule parseSpecial(JsonObject object) {
        ResourceLocation type = object.has("type")
                ? ResourceLocation.tryParse(object.get("type").getAsString()) : null;
        return new SpecialRule(
                type,
                parseIds(object.getAsJsonArray("table_ids")),
                parseStrings(object.getAsJsonArray("namespaces")),
                parseStrings(object.getAsJsonArray("path_prefixes")),
                parseIds(object.getAsJsonArray("exclude_table_ids")),
                parseStrings(object.getAsJsonArray("exclude_path_prefixes")),
                integer(object, "priority", 0));
    }

    private static Set<ResourceLocation> parseIds(JsonArray array) {
        Set<ResourceLocation> result = new HashSet<>();
        if (array == null) return result;
        for (JsonElement element : array) {
            ResourceLocation id = ResourceLocation.tryParse(element.getAsString());
            if (id != null) result.add(id);
        }
        return result;
    }

    private static Set<String> parseStrings(JsonArray array) {
        Set<String> result = new HashSet<>();
        if (array != null) array.forEach(element -> result.add(element.getAsString()));
        return result;
    }

    private static ResourceLocation parseId(String value, String fallback) {
        ResourceLocation parsed = ResourceLocation.tryParse(value);
        return parsed != null ? parsed : ResourceLocation.parse(fallback);
    }

    private static String string(JsonObject object, String key, String fallback) {
        return object.has(key) ? object.get(key).getAsString() : fallback;
    }

    private static int integer(JsonObject object, String key, int fallback) {
        return object.has(key) ? object.get(key).getAsInt() : fallback;
    }

    record CategorySet(List<CategoryRule> rules) {
        // 复用目录的分类结果，默认工具不另建一套路径匹配规则。
        ResourceLocation defaultTool(ResourceLocation categoryId) {
            return rules.stream().filter(rule -> rule.definition().id().equals(categoryId))
                    .map(CategoryRule::defaultTool).findFirst()
                    .orElse(BuiltInRegistries.ITEM.getKey(Items.AIR));
        }

        List<CatalogCategoryDefinition> definitions() {
            return this.rules.stream().map(CategoryRule::definition).toList();
        }

        ResourceLocation classify(ResourceLocation tableId, String declaredType) {
            ResourceLocation type = ResourceLocation.tryParse(declaredType);
            List<Match> specialMatches = new ArrayList<>();
            for (CategoryRule category : this.rules) {
                for (SpecialRule special : category.specials()) {
                    if (special.matches(tableId, type)) {
                        specialMatches.add(new Match(category.definition().id(), special.priority()));
                    }
                }
            }
            if (!specialMatches.isEmpty()) {
                specialMatches.sort(Comparator.comparingInt(Match::priority).reversed()
                        .thenComparing(value -> value.categoryId().toString()));
                warnTie(tableId, specialMatches);
                return specialMatches.getFirst().categoryId();
            }

            List<Match> typeMatches = this.rules.stream()
                    .filter(rule -> type != null && rule.types().contains(type))
                    .map(rule -> new Match(rule.definition().id(), rule.priority()))
                    .sorted(Comparator.comparingInt(Match::priority).reversed()
                            .thenComparing(value -> value.categoryId().toString()))
                    .toList();
            if (!typeMatches.isEmpty()) {
                if (typeMatches.size() > 1 && typeMatches.get(0).priority() == typeMatches.get(1).priority()) {
                    Constants.LOG.warn(Constants.LOG_TAG + "Loot table {} type {} matches multiple catalog categories {}; using {}",
                            tableId, type, typeMatches, typeMatches.getFirst().categoryId());
                }
                return typeMatches.getFirst().categoryId();
            }
            if (type == null) {
                Constants.LOG.warn(Constants.LOG_TAG + "Loot table {} has missing or invalid type '{}'; using the fallback category", tableId, declaredType);
            }
            return OTHER_ID;
        }

        private static void warnTie(ResourceLocation tableId, List<Match> matches) {
            if (matches.size() > 1 && matches.get(0).priority() == matches.get(1).priority()) {
                Constants.LOG.warn(Constants.LOG_TAG + "Loot table {} matches equally ranked special category rules {}; using {}",
                        tableId, matches, matches.getFirst().categoryId());
            }
        }
    }

    private record CategoryRule(CatalogCategoryDefinition definition, ResourceLocation defaultTool, Set<ResourceLocation> types,
                                List<SpecialRule> specials, int priority) {
    }

    private record SpecialRule(ResourceLocation type, Set<ResourceLocation> tableIds, Set<String> namespaces,
                               Set<String> pathPrefixes, Set<ResourceLocation> excludedTableIds,
                               Set<String> excludedPathPrefixes, int priority) {
        boolean matches(ResourceLocation tableId, ResourceLocation declaredType) {
            if (this.type != null && !this.type.equals(declaredType)) return false;
            if (this.excludedTableIds.contains(tableId)
                    || this.excludedPathPrefixes.stream().anyMatch(tableId.getPath()::startsWith)) return false;
            return (this.tableIds.isEmpty() || this.tableIds.contains(tableId))
                    && (this.namespaces.isEmpty() || this.namespaces.contains(tableId.getNamespace()))
                    && (this.pathPrefixes.isEmpty()
                    || this.pathPrefixes.stream().anyMatch(tableId.getPath()::startsWith));
        }
    }

    private record Match(ResourceLocation categoryId, int priority) {
    }
}
