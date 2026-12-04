package com.meteorite.unsuspiciousblock.core.loottable.source;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootTableContextPrior;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.AlternativesEntry;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.DynamicLoot;
import net.minecraft.world.level.storage.loot.entries.EmptyLootItem;
import net.minecraft.world.level.storage.loot.entries.EntryGroup;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.entries.SequentialEntry;
import net.minecraft.world.level.storage.loot.entries.TagEntry;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jetbrains.annotations.Nullable;

/** 已注册的生效战利品表及其目录语义，在同一资源代次内共享。 */
public final class LootTableSourceSnapshot {
    private static final int MAX_ENTRY_DEPTH = 48;
    private static final int TABLE_TO_ENTRY_DEPTH = 2;
    private static final FileToIdConverter LOOT_TABLES = FileToIdConverter.json("loot_table");

    private final Map<ResourceLocation, Resource> resources;
    private final Set<ResourceLocation> ids;
    private final ReloadableServerRegistries.Holder registries;
    private final DynamicOps<JsonElement> ops;
    private final Map<ResourceLocation, Source> sources = new HashMap<>();
    private final Map<ResourceLocation, LootTableContextPrior> contextPriors;
    private final Set<ResourceLocation> dimensions;
    private final Set<ResourceLocation> biomes;
    private final String environmentFingerprint;
    private final Map<ResourceLocation, TableShape> shapes = new HashMap<>();
    private final Map<TagKey<Item>, List<Holder<Item>>> itemTags;
    private final Map<TagKey<Item>, byte[]> itemTagDigests = new HashMap<>();
    private final Map<LootItemCondition, ConditionIdentity> conditionIdentities =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemFunction, Object> functionMetadata =
            Collections.synchronizedMap(new IdentityHashMap<>());

    private LootTableSourceSnapshot(Map<ResourceLocation, Resource> resources, Set<ResourceLocation> ids,
                                    ReloadableServerRegistries.Holder registries,
                                    Map<ResourceLocation, LootTableContextPrior> contextPriors,
                                    Set<ResourceLocation> dimensions, Set<ResourceLocation> biomes,
                                    Map<TagKey<Item>, List<Holder<Item>>> itemTags) {
        this.resources = resources;
        this.ids = ids;
        this.registries = registries;
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries.get());
        this.contextPriors = contextPriors;
        this.itemTags = itemTags;
        this.dimensions = dimensions;
        this.biomes = biomes;
        this.environmentFingerprint = dimensions.stream().sorted().toList() + "|" + biomes.stream().sorted().toList();
    }

    /** 使用已注册的生效表，包括由 Loader 或扩展模组生成的表。 */
    public static LootTableSourceSnapshot capture(MinecraftServer server) {
        ResourceManager resourceManager = server.getResourceManager();
        var registries = server.reloadableRegistries();
        Set<ResourceLocation> registeredIds = Set.copyOf(registries.getKeys(Registries.LOOT_TABLE));
        Map<ResourceLocation, Resource> resources = new LinkedHashMap<>();
        LOOT_TABLES.listMatchingResources(resourceManager).forEach((file, resource) -> {
            ResourceLocation id = LOOT_TABLES.fileToId(file);
            if (registeredIds.contains(id)) {
                resources.put(id, resource);
            }
        });
        return new LootTableSourceSnapshot(Collections.unmodifiableMap(resources), registeredIds, registries,
                LootTableContextPrior.load(server, registeredIds),
                server.levelKeys().stream().map(ResourceKey::location).collect(Collectors.toUnmodifiableSet()),
                Set.copyOf(server.registryAccess().registryOrThrow(Registries.BIOME).keySet()),
                BuiltInRegistries.ITEM.getTags().map(pair -> pair.getSecond())
                        .collect(Collectors.toUnmodifiableMap(tag -> tag.key(), tag -> tag.contents)));
    }

    /** 空目录使用的生效规则快照。 */
    public static LootTableSourceSnapshot empty() {
        return new LootTableSourceSnapshot(Map.of(), Set.of(), new ReloadableServerRegistries.Holder(RegistryAccess.EMPTY), Map.of(), Set.of(), Set.of(), Map.of());
    }

    /** 返回可供静态分析的表 ID，包含合法空表。 */
    public Set<ResourceLocation> tableIds() {
        return this.ids;
    }

    /** 当前代次世界 ID 与群系 ID 的冻结域。 */
    public Set<ResourceLocation> environmentDomain(boolean biome) {
        return biome ? biomes : dimensions;
    }

    /** 有限域变化会使已存端点重新计算。 */
    public String environmentFingerprint() {
        return environmentFingerprint;
    }

    /** 返回本表自己签发的自然环境，具名调用继续沿用调用方环境。 */
    public @Nullable LootTableContextPrior contextPrior(ResourceLocation table) {
        return contextPriors.get(table);
    }

    /** 解析与求值共用的生效表。缺失引用按原版返回空表。 */
    public LootTable table(ResourceLocation id) {
        return this.registries.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
    }

    /** 返回生效对象可编码的展示语义，同一资源代次只编码一次。 */
    public JsonElement effectiveJson(ResourceLocation tableId) {
        return source(tableId).json();
    }

    /** 编译当前代的只读表结构。具名调用的目标表按自己的 ID 独立编译。 */
    public TableShape shape(ResourceLocation tableId) {
        return shapes.computeIfAbsent(tableId, id -> shape(id, table(id), "", 0));
    }

    /** 缓存同代次条件对象的语义身份，避免多区域编译重复执行 Codec 编码与摘要计算。 */
    public ConditionIdentity conditionIdentity(LootItemCondition condition) {
        synchronized (this.conditionIdentities) {
            return this.conditionIdentities.computeIfAbsent(condition, key -> ConditionIdentity.ofRaw(key, this.ops));
        }
    }

    /** 缓存同代次战利品函数的解码结果，供多区域与多场景复用。 */
    public <T> T computeFunctionMeta(LootItemFunction function, Class<T> type,
                                     Function<DynamicOps<JsonElement>, T> factory) {
        synchronized (this.functionMetadata) {
            Object existing = this.functionMetadata.get(function);
            if (type.isInstance(existing)) return type.cast(existing);
            T created = factory.apply(this.ops);
            this.functionMetadata.put(function, created);
            return created;
        }
    }

    private static TableShape shape(ResourceLocation id, LootTable table, String position, int depth) {
        List<PoolShape> pools = new ArrayList<>(table.pools.size());
        List<LootCallSite> calls = new ArrayList<>();
        for (int index = 0; index < table.pools.size(); index++) {
            LootPool pool = table.pools.get(index);
            pools.add(new PoolShape(pool,
                    entries(id, pool.entries, position + "/pools/" + index + "/entries", calls,
                            depth + TABLE_TO_ENTRY_DEPTH)));
        }
        return new TableShape(table, List.copyOf(pools), List.copyOf(calls), false);
    }

    private static List<EntryShape> entries(ResourceLocation id, List<LootPoolEntryContainer> entries,
                                            String parent, List<LootCallSite> calls, int depth) {
        List<EntryShape> result = new ArrayList<>(entries.size());
        for (int index = 0; index < entries.size(); index++) {
            LootPoolEntryContainer entry = entries.get(index);
            String position = parent + "/" + index;
            EntryKind kind = entryKind(entry);
            if (kind == EntryKind.NAMED_TABLE) {
                var key = ((NestedLootTable) entry).contents.left().orElseThrow();
                var call = new LootCallSite(id, key.location(), position, LootCallSite.Kind.NATIVE_RAW);
                calls.add(call);
                result.add(new EntryShape(entry, kind, position, List.of(), call, null));
            } else if (kind == EntryKind.INLINE_TABLE) {
                LootTable table = ((NestedLootTable) entry).contents.right().orElseThrow();
                TableShape inline = depth + 1 + TABLE_TO_ENTRY_DEPTH > MAX_ENTRY_DEPTH
                        ? new TableShape(table, List.of(), List.of(), true)
                        : shape(id, table, position + "/value", depth + 1);
                calls.addAll(inline.calls());
                result.add(new EntryShape(entry, kind, position, List.of(), null, inline));
            } else if (entry instanceof CompositeEntryBase composite && !composite.children.isEmpty()) {
                if (depth >= MAX_ENTRY_DEPTH) {
                    result.add(new EntryShape(entry, EntryKind.DEPTH_LIMIT, position, List.of(), null, null));
                } else {
                    result.add(new EntryShape(entry, kind, position,
                            entries(id, composite.children, position + "/children", calls, depth + 1), null, null));
                }
            } else {
                result.add(new EntryShape(entry, kind, position, List.of(), null, null));
            }
        }
        return List.copyOf(result);
    }

    private static EntryKind entryKind(LootPoolEntryContainer entry) {
        Class<?> type = entry.getClass();
        if (type == LootItem.class) return EntryKind.ITEM;
        if (type == EmptyLootItem.class) return EntryKind.EMPTY;
        if (type == TagEntry.class) return ((TagEntry) entry).expand ? EntryKind.TAG_MEMBERS : EntryKind.TAG_CONTENTS;
        if (type == NestedLootTable.class) {
            return ((NestedLootTable) entry).contents.left().isPresent() ? EntryKind.NAMED_TABLE : EntryKind.INLINE_TABLE;
        }
        if (type == DynamicLoot.class) return EntryKind.DYNAMIC;
        if (type == EntryGroup.class) return EntryKind.GROUP;
        if (type == SequentialEntry.class) return EntryKind.SEQUENCE;
        if (type == AlternativesEntry.class) return EntryKind.ALTERNATIVES;
        return EntryKind.OPAQUE;
    }

    /** 同一资源代次按原版顺序复用 tag 的成员，目录与概率都使用此顺序。 */
    public List<Holder<Item>> tagMembers(TagKey<Item> tag) {
        return this.itemTags.getOrDefault(tag, List.of());
    }

    /** 将整个 tag 的成员顺序计入测量身份，同代次的每个 tag 只计算一次。 */
    public void updateItemTagDigest(TagKey<Item> tag, MessageDigest digest) {
        digest.update(this.itemTagDigests.computeIfAbsent(tag, key -> {
            MessageDigest tagDigest = newDigest();
            updateDigest(tagDigest, key.location().toString());
            for (Holder<Item> holder : tagMembers(key)) {
                updateDigest(tagDigest, BuiltInRegistries.ITEM.getKey(holder.value()).toString());
            }
            return tagDigest.digest();
        }));
    }

    /** 生效表的池及其本地具名调用，内联表的调用保留出现顺序。 */
    public record TableShape(LootTable table, List<PoolShape> pools, List<LootCallSite> calls,
                             boolean depthCutoff) {
        /** 表的运行时实现是否由共用结构描述。 */
        public boolean known() {
            return !depthCutoff && table.getClass() == LootTable.class && pools.stream().allMatch(PoolShape::known);
        }

        /** 本表结构是否因组合或内联调用深度被截断。 */
        public boolean depthLimited() {
            return depthCutoff || pools.stream().anyMatch(PoolShape::depthLimited);
        }
    }

    /** 生效池及其条目形状。 */
    public record PoolShape(LootPool pool, List<EntryShape> entries) {
        private boolean known() {
            return pool.getClass() == LootPool.class && entries.stream().allMatch(EntryShape::known);
        }

        private boolean depthLimited() {
            return entries.stream().anyMatch(EntryShape::depthLimited);
        }
    }

    /** 分析能够识别的原版条目结构。 */
    public enum EntryKind {
        ITEM, TAG_MEMBERS, TAG_CONTENTS, EMPTY, NAMED_TABLE, INLINE_TABLE,
        GROUP, SEQUENCE, ALTERNATIVES, DYNAMIC, OPAQUE, DEPTH_LIMIT
    }

    /** 生效条目及其组合、具名或内联子调用。 */
    public record EntryShape(LootPoolEntryContainer entry, EntryKind kind, String position, List<EntryShape> children,
                             @Nullable LootCallSite call, @Nullable TableShape inline) {
        /** 返回组合的展开方式。原版只有一个子项的 group 沿用该子项的结果。 */
        public LootExpansion expansion() {
            return switch (kind) {
                case GROUP -> children.size() == 1 ? LootExpansion.SEQUENCE : LootExpansion.GROUP;
                case SEQUENCE -> LootExpansion.SEQUENCE;
                case ALTERNATIVES -> LootExpansion.ALTERNATIVES;
                case OPAQUE, DEPTH_LIMIT -> LootExpansion.OPAQUE;
                default -> LootExpansion.LEAF;
            };
        }

        /** 返回叶子候选的条目函数。逐成员 tag 直接发出票据，跳过条目自身的函数。 */
        public List<LootItemFunction> functions() {
            return kind != EntryKind.TAG_MEMBERS && entry instanceof LootPoolSingletonContainer singleton
                    ? singleton.functions : List.of();
        }

        /** 获取已识别的物品标签。 */
        public TagKey<Item> tag() {
            return ((TagEntry) entry).tag;
        }

        private boolean known() {
            return switch (kind) {
                case OPAQUE, DYNAMIC, DEPTH_LIMIT -> false;
                case INLINE_TABLE -> inline.known();
                case GROUP, SEQUENCE, ALTERNATIVES -> children.stream().allMatch(EntryShape::known);
                default -> true;
            };
        }

        private boolean depthLimited() {
            return kind == EntryKind.DEPTH_LIMIT || inline != null && inline.depthLimited()
                    || children.stream().anyMatch(EntryShape::depthLimited);
        }
    }

    /** 将生效原文与来源数据包的摘要纳入调用方的内容指纹。 */
    public void updateSourceDigest(ResourceLocation tableId, MessageDigest digest) {
        digest.update(source(tableId).digest());
    }

    /** 编码丢失的语义按资源代隔离派生缓存。 */
    public boolean hasPartialEncoding(ResourceLocation tableId) {
        return source(tableId).partial();
    }

    private Source source(ResourceLocation tableId) {
        return this.sources.computeIfAbsent(tableId, this::readSource);
    }

    private Source readSource(ResourceLocation tableId) {
        Resource resource = this.resources.get(tableId);
        TableShape shape = shape(tableId);
        LootTable table = shape.table();
        JsonElement effective = null;
        if (!shape.depthLimited()) {
            var encoded = LootTable.DIRECT_CODEC.encodeStart(this.ops, table);
            effective = encoded.result().orElse(null);
            encoded.error().ifPresent(error -> Constants.LOG.warn(
                    "{}Runtime loot table {} has a partial source encoding: {}", Constants.LOG_TAG, tableId, error.message()));
        }
        MessageDigest digest = newDigest();
        if (resource != null) updateDigest(digest, resource.sourcePackId());
        boolean partial = effective == null;
        if (partial) {
            JsonObject projection = new JsonObject();
            LootContextParamSets.CODEC.encodeStart(this.ops, table.getParamSet()).result()
                    .ifPresent(value -> projection.add("type", value));
            LootItemFunctions.ROOT_CODEC.listOf().encodeStart(this.ops, table.functions).result()
                    .ifPresent(value -> projection.add("functions", value));
            JsonArray pools = new JsonArray();
            for (PoolShape pool : shape.pools()) {
                if (!pool.depthLimited()) {
                    LootPool.CODEC.encodeStart(this.ops, pool.pool()).result().ifPresent(pools::add);
                }
            }
            projection.add("pools", pools);
            effective = projection;
        }
        updateDigest(digest, ConditionIdentity.canonicalJson(effective).toString());
        return new Source(effective, digest.digest(), partial);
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

    private record Source(JsonElement json, byte[] digest, boolean partial) {}
}
