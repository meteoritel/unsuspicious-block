package com.meteorite.unsuspiciousblock.core.loottable.source;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootTableCompiler;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 已注册的生效战利品表及其目录语义，在同一资源代次内共享。 */
public final class LootTableSourceSnapshot {
    private static final FileToIdConverter LOOT_TABLES = FileToIdConverter.json("loot_table");

    private final Map<ResourceLocation, Resource> resources;
    private final Set<ResourceLocation> ids;
    private final ReloadableServerRegistries.Holder registries;
    private final Map<ResourceLocation, Source> sources = new HashMap<>();
    private final Map<ResourceLocation, Set<ResourceLocation>> references = new HashMap<>();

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

    /** 从生效条目读取具名调用，按条目顺序保留首次出现位置。 */
    public Set<ResourceLocation> directReferences(ResourceLocation tableId) {
        return this.references.computeIfAbsent(tableId, id -> {
            Set<ResourceLocation> targets = new LinkedHashSet<>();
            collectReferences(table(id), targets);
            return Collections.unmodifiableSet(targets);
        });
    }

    private static void collectReferences(LootTable table, Set<ResourceLocation> targets) {
        table.pools.forEach(pool -> pool.entries.forEach(entry -> collectReferences(entry, targets)));
    }

    private static void collectReferences(LootPoolEntryContainer entry, Set<ResourceLocation> targets) {
        if (entry instanceof NestedLootTable nested) {
            nested.contents.ifLeft(key -> targets.add(key.location())).ifRight(table -> collectReferences(table, targets));
        } else if (entry instanceof CompositeEntryBase composite) {
            composite.children.forEach(child -> collectReferences(child, targets));
        }
    }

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
