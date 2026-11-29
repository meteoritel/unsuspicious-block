package com.meteorite.unsuspiciousblock.core.loottable.source;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootTableCompiler;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/** 已注册的生效战利品表及其目录语义，在同一资源代次内共享。 */
public final class LootTableSourceSnapshot {
    private static final FileToIdConverter LOOT_TABLES = FileToIdConverter.json("loot_table");

    private final Map<ResourceLocation, Resource> resources;
    private final Set<ResourceLocation> ids;
    private final ReloadableServerRegistries.Holder registries;
    private final Map<ResourceLocation, Source> sources = new HashMap<>();
    private final Map<ResourceLocation, TableShape> shapes = new HashMap<>();

    private LootTableSourceSnapshot(Map<ResourceLocation, Resource> resources, Set<ResourceLocation> ids,
                                    ReloadableServerRegistries.Holder registries) {
        this.resources = resources;
        this.ids = ids;
        this.registries = registries;
    }

    /** 使用已注册的生效表，包括由 Loader 或扩展模组生成的表。 */
    public static LootTableSourceSnapshot capture(ResourceManager resourceManager,
                                                  ReloadableServerRegistries.Holder registries) {
        Set<ResourceLocation> registeredIds = Set.copyOf(registries.getKeys(Registries.LOOT_TABLE));
        Map<ResourceLocation, Resource> resources = new LinkedHashMap<>();
        LOOT_TABLES.listMatchingResources(resourceManager).forEach((file, resource) -> {
            ResourceLocation id = LOOT_TABLES.fileToId(file);
            if (registeredIds.contains(id)) {
                resources.put(id, resource);
            }
        });
        return new LootTableSourceSnapshot(Collections.unmodifiableMap(resources), registeredIds, registries);
    }

    /** 空目录使用的生效规则快照。 */
    public static LootTableSourceSnapshot empty() {
        return new LootTableSourceSnapshot(Map.of(), Set.of(), new ReloadableServerRegistries.Holder(RegistryAccess.EMPTY));
    }

    /** 返回可供静态分析的表 ID，包含合法空表。 */
    public Set<ResourceLocation> tableIds() {
        return this.ids;
    }

    /** 解析与求值共用的生效表。缺失引用按原版返回空表。 */
    public LootTable table(ResourceLocation id) {
        return this.registries.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
    }

    /** 返回生效 JSON。分析调用方只读访问，同一资源代次只解析一次。 */
    public JsonElement effectiveJson(ResourceLocation tableId) {
        return source(tableId).json();
    }

    /** 编译当前代的只读表结构。具名调用的目标表按自己的 ID 独立编译。 */
    public TableShape shape(ResourceLocation tableId) {
        return shapes.computeIfAbsent(tableId, id -> shape(id, table(id), ""));
    }

    private static TableShape shape(ResourceLocation id, LootTable table, String position) {
        List<PoolShape> pools = new ArrayList<>(table.pools.size());
        List<LootCallSite> calls = new ArrayList<>();
        for (int index = 0; index < table.pools.size(); index++) {
            LootPool pool = table.pools.get(index);
            pools.add(new PoolShape(pool, entries(id, pool.entries, position + "/pools/" + index + "/entries", calls)));
        }
        return new TableShape(table, List.copyOf(pools), List.copyOf(calls));
    }

    private static List<EntryShape> entries(ResourceLocation id, List<LootPoolEntryContainer> entries,
                                            String parent, List<LootCallSite> calls) {
        List<EntryShape> result = new ArrayList<>(entries.size());
        for (int index = 0; index < entries.size(); index++) {
            LootPoolEntryContainer entry = entries.get(index);
            String position = parent + "/" + index;
            if (entry instanceof NestedLootTable nested) {
                result.add(nested.contents.map(key -> {
                    var call = new LootCallSite(id, key.location(), position, LootCallSite.Kind.NATIVE_RAW);
                    calls.add(call);
                    return new EntryShape(entry, List.of(), call, null);
                }, table -> {
                    var inline = shape(id, table, position + "/value");
                    calls.addAll(inline.calls());
                    return new EntryShape(entry, List.of(), null, inline);
                }));
            } else if (entry instanceof CompositeEntryBase composite) {
                result.add(new EntryShape(entry, entries(id, composite.children, position + "/children", calls),
                        null, null));
            } else {
                result.add(new EntryShape(entry, List.of(), null, null));
            }
        }
        return List.copyOf(result);
    }

    /** 生效表的池及其本地具名调用，内联表的调用保留出现顺序。 */
    public record TableShape(LootTable table, List<PoolShape> pools, List<LootCallSite> calls) {}

    /** 生效池及其条目形状。 */
    public record PoolShape(LootPool pool, List<EntryShape> entries) {}

    /** 生效条目及其组合、具名或内联子调用。 */
    public record EntryShape(LootPoolEntryContainer entry, List<EntryShape> children,
                             @Nullable LootCallSite call, @Nullable TableShape inline) {}

    /** 工具谓词包含无需枚举具体物品的附魔与组件条件。 */
    public boolean hasMatchTool(ResourceLocation tableId) {
        return source(tableId).hasMatchTool();
    }

    /** 将生效原文与来源数据包的摘要纳入调用方的内容指纹。 */
    public void updateSourceDigest(ResourceLocation tableId, MessageDigest digest) {
        digest.update(source(tableId).digest());
    }

    private Source source(ResourceLocation tableId) {
        return this.sources.computeIfAbsent(tableId, this::readSource);
    }

    private Source readSource(ResourceLocation tableId) {
        Resource resource = this.resources.get(tableId);
        var encoded = LootTable.DIRECT_CODEC.encodeStart(RegistryOps.create(JsonOps.INSTANCE,
                this.registries.get()), table(tableId));
        JsonElement effective = encoded.result().orElse(null);
        MessageDigest digest = newDigest();
        if (resource != null) updateDigest(digest, resource.sourcePackId());
        if (effective != null) {
            updateDigest(digest, effective.toString());
            return analyze(effective, digest);
        }
        Constants.LOG.warn("{}无法编码生效战利品表 {} 的目录语义：{}", Constants.LOG_TAG, tableId,
                encoded.error().orElseThrow().message());
        if (resource == null) return analyze(new JsonObject(), digest);
        try (BufferedReader reader = resource.openAsReader()) {
            StringWriter contents = new StringWriter();
            reader.transferTo(contents);
            String text = contents.toString();
            JsonElement json = JsonParser.parseString(text);
            updateDigest(digest, text);
            return analyze(json, digest);
        } catch (IOException exception) {
            throw new UncheckedIOException("读取已注册战利品表失败 " + tableId, exception);
        } catch (JsonParseException exception) {
            throw new IllegalStateException("解析已注册战利品表失败 " + tableId, exception);
        }
    }

    private static Source analyze(JsonElement json, MessageDigest digest) {
        return new Source(json, LootTableCompiler.hasMatchTool(json), digest.digest());
    }

    /** 创建用于战利品表内容身份的 SHA-256 摘要。 */
    public static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    /** 以 UTF-8 写入摘要，用零字节分隔字段。 */
    public static void updateDigest(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    private record Source(JsonElement json, boolean hasMatchTool, byte[] digest) {}
}
