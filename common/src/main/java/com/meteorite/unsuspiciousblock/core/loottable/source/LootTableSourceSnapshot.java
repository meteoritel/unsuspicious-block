package com.meteorite.unsuspiciousblock.core.loottable.source;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootNodeContracts;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootTableContextPrior;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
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
import net.minecraft.world.level.storage.loot.functions.ApplyBonusCount;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import net.minecraft.world.level.storage.loot.functions.EnchantWithLevelsFunction;
import net.minecraft.world.level.storage.loot.functions.FilteredFunction;
import net.minecraft.world.level.storage.loot.functions.FunctionReference;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.functions.SequenceFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;
import org.jetbrains.annotations.Nullable;

/** 已注册的生效战利品表及其目录语义，在同一资源代次内共享。 */
public final class LootTableSourceSnapshot {
    private static final int MAX_ENTRY_DEPTH = 48;
    private static final int TABLE_TO_ENTRY_DEPTH = 2;
    private final Set<ResourceLocation> ids;
    private final ReloadableServerRegistries.Holder registries;
    private final DynamicOps<JsonElement> ops;
    private final Map<ResourceLocation, Source> sources = new HashMap<>();
    private final Map<ResourceLocation, CanonicalTable> canonicalTables = new HashMap<>();
    private final Map<ResourceLocation, Optional<LootCacheDigest>> itemPrototypeComponentDigests = new HashMap<>();
    private final Map<ResourceLocation, LootTableContextPrior> contextPriors;
    private final Set<ResourceLocation> dimensions;
    private final Set<ResourceLocation> biomes;
    private final Map<ResourceLocation, Set<ResourceLocation>> dimensionBiomes;
    private final Map<ResourceLocation, EnchantmentDependencies> enchantmentDependencies = new HashMap<>();
    private final LootNodeContracts contracts;
    private final Map<ResourceLocation, TableShape> shapes = new HashMap<>();
    private final Map<TagKey<Item>, List<Holder<Item>>> itemTags;
    private final Map<TagKey<Item>, List<Holder<Item>>> catalogTags = new HashMap<>();
    private final Map<LootItemCondition, ConditionIdentity> conditionIdentities =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemCondition, Optional<JsonElement>> canonicalConditions =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemFunction, Object> functionMetadata =
            Collections.synchronizedMap(new IdentityHashMap<>());

    private LootTableSourceSnapshot(Set<ResourceLocation> ids,
                                    ReloadableServerRegistries.Holder registries,
                                    Map<ResourceLocation, LootTableContextPrior> contextPriors,
                                    Set<ResourceLocation> dimensions, Set<ResourceLocation> biomes,
                                    Map<ResourceLocation, Set<ResourceLocation>> dimensionBiomes,
                                    Map<TagKey<Item>, List<Holder<Item>>> itemTags, LootNodeContracts contracts) {
        this.contracts = contracts;
        this.ids = ids;
        this.registries = registries;
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries.get());
        this.contextPriors = contextPriors;
        this.itemTags = itemTags;
        this.dimensions = dimensions;
        this.biomes = biomes;
        this.dimensionBiomes = dimensionBiomes;
    }

    /** 使用已注册的生效表，包括由 Loader 或扩展模组生成的表。 */
    public static LootTableSourceSnapshot capture(MinecraftServer server) {
        var registries = server.reloadableRegistries();
        Set<ResourceLocation> orderedIds = registries.getKeys(Registries.LOOT_TABLE)
                .stream().sorted().collect(Collectors.toCollection(LinkedHashSet::new));
        Set<ResourceLocation> registeredIds = Collections.unmodifiableSet(orderedIds);
        var stems = server.registryAccess().registryOrThrow(Registries.LEVEL_STEM);
        Set<ResourceLocation> dimensions = new LinkedHashSet<>(stems.keySet());
        server.levelKeys().forEach(key -> dimensions.add(key.location()));
        Set<ResourceLocation> biomes = Set.copyOf(server.registryAccess().registryOrThrow(Registries.BIOME).keySet());
        var dimensionBiomes = captureDimensionBiomes(server, stems, dimensions, biomes);
        return new LootTableSourceSnapshot(registeredIds, registries,
                LootTableContextPrior.load(server, registeredIds, dimensions, dimension -> dimensionBiomes.getOrDefault(dimension, biomes)),
                Set.copyOf(dimensions), biomes, dimensionBiomes,
                BuiltInRegistries.ITEM.getTags().map(Pair::getSecond)
                        .collect(Collectors.toUnmodifiableMap(HolderSet.Named::key, tag -> tag.contents)), LootNodeContracts.load(server.getResourceManager()));
    }

    private static Map<ResourceLocation, Set<ResourceLocation>> captureDimensionBiomes(
            MinecraftServer server, Registry<LevelStem> stems, Set<ResourceLocation> dimensions,
            Set<ResourceLocation> biomes) {
        Map<ResourceLocation, ChunkGenerator> liveGenerators = new HashMap<>();
        for (ServerLevel level : server.getAllLevels()) {
            var dimension = level.dimension().location();
            var generator = safeGenerator(dimension, () -> level.getChunkSource().getGenerator());
            if (generator != null) {
                liveGenerators.put(dimension, generator);
            }
        }
        Map<ResourceLocation, ChunkGenerator> stemGenerators = new HashMap<>();
        for (var entry : stems.entrySet()) {
            var dimension = entry.getKey().location();
            var generator = safeGenerator(dimension, entry.getValue()::generator);
            if (generator != null) {
                stemGenerators.put(dimension, generator);
            }
        }
        Map<ResourceLocation, ChunkGenerator> normalPresetGenerators = normalPresetGenerators(server.registryAccess());

        Map<ResourceLocation, Set<ResourceLocation>> result = new HashMap<>();
        for (ResourceLocation dimension : dimensions) {
            var resolved = resolveDimensionBiomes(dimension, liveGenerators.get(dimension),
                    stemGenerators.get(dimension), normalPresetGenerators.get(dimension), biomes);
            if (!resolved.isEmpty()) {
                result.put(dimension, resolved);
            } else {
                Constants.LOG.debug("{}Using the full biome domain for dimension {}", Constants.LOG_TAG, dimension);
            }
        }
        return Map.copyOf(result);
    }

    private static Map<ResourceLocation, ChunkGenerator> normalPresetGenerators(RegistryAccess registries) {
        var normal = registries.registry(Registries.WORLD_PRESET)
                .flatMap(presets -> presets.getOptional(WorldPresets.NORMAL));
        if (normal.isEmpty()) {
            return Map.of();
        }
        Map<ResourceLocation, ChunkGenerator> generators = new HashMap<>();
        normal.get().createWorldDimensions().dimensions().forEach((key, stem) -> {
            var dimension = key.location();
            var generator = safeGenerator(dimension, stem::generator);
            if (generator != null) {
                generators.put(dimension, generator);
            }
        });
        return generators;
    }

    private static Set<ResourceLocation> resolveDimensionBiomes(ResourceLocation dimension,
                                                                @Nullable ChunkGenerator live,
                                                                @Nullable ChunkGenerator stem,
                                                                @Nullable ChunkGenerator normalPreset,
                                                                Set<ResourceLocation> biomes) {
        Set<ResourceLocation> restrictedFallback = Set.of();
        if (live != null) {
            var captured = captureBiomes(dimension, live, biomes);
            if (!captured.isEmpty()) {
                if (isNaturalBiomeGenerator(live, captured)) {
                    return captured;
                }
                restrictedFallback = captured;
            }
        }
        if (stem != null && stem != live) {
            var captured = captureBiomes(dimension, stem, biomes);
            if (!captured.isEmpty()) {
                if (isNaturalBiomeGenerator(stem, captured)) {
                    return captured;
                }
                if (restrictedFallback.isEmpty()) {
                    restrictedFallback = captured;
                }
            }
        }
        // 超平坦、单一群系、调试世界等受限生成器只暴露单个群系；从标准世界预设自动发现该维度的自然群系域。
        if (normalPreset != null) {
            var presetBiomes = captureBiomes(dimension, normalPreset, biomes);
            if (presetBiomes.size() > restrictedFallback.size()) {
                return presetBiomes;
            }
        }
        return restrictedFallback;
    }

    private static boolean isNaturalBiomeGenerator(ChunkGenerator generator, Set<ResourceLocation> capturedBiomes) {
        return capturedBiomes.size() > 1
                && !(generator instanceof FlatLevelSource)
                && !(generator instanceof DebugLevelSource)
                && !(generator.getBiomeSource() instanceof FixedBiomeSource);
    }

    private static @Nullable ChunkGenerator safeGenerator(ResourceLocation dimension, Supplier<ChunkGenerator> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException failure) {
            Constants.LOG.debug("{}Failed to read chunk generator for dimension {}", Constants.LOG_TAG, dimension, failure);
            return null;
        }
    }

    private static Set<ResourceLocation> captureBiomes(ResourceLocation dimension, ChunkGenerator generator,
                                                        Set<ResourceLocation> biomes) {
        try {
            return generator.getBiomeSource().possibleBiomes().stream()
                    .flatMap(biome -> biome.unwrapKey().stream()).map(ResourceKey::location)
                    .filter(biomes::contains).collect(Collectors.toUnmodifiableSet());
        } catch (RuntimeException failure) {
            Constants.LOG.debug("{}Failed to read possible biomes for dimension {}", Constants.LOG_TAG, dimension, failure);
            return Set.of();
        }
    }

    /** 空目录使用的生效规则快照。 */
    public static LootTableSourceSnapshot empty() {
        return new LootTableSourceSnapshot(Set.of(), new ReloadableServerRegistries.Holder(RegistryAccess.EMPTY),
                Map.of(), Set.of(), Set.of(), Map.of(), Map.of(), LootNodeContracts.EMPTY);
    }

    /** 返回可供静态分析的表 ID，包含合法空表。 */
    public Set<ResourceLocation> tableIds() {
        return this.ids;
    }

    /** 当前代次世界 ID 与群系 ID 的冻结域。 */
    public Set<ResourceLocation> environmentDomain(boolean biome) {
        return biome ? biomes : dimensions;
    }

    /** 返回该维度自然可生成的只读群系域。未加载或缺少生成器数据时采用完整群系域。 */
    public Set<ResourceLocation> naturallyReachableBiomes(ResourceLocation dimension) {
        return dimensionBiomes.getOrDefault(dimension, biomes);
    }

    /** 判断该维度是否提供了有效的生成器群系域。 */
    public boolean hasBiomeGeneratorData(ResourceLocation dimension) {
        return dimensionBiomes.containsKey(dimension);
    }

    /** 返回表声明的自然预设，缺少声明时返回空。 */
    public @Nullable LootTableContextPrior contextPrior(ResourceLocation table) {
        return contextPriors.get(table);
    }

    /** 游戏入口及其下钻调用共用根表自然预设，纯表内预览无自然预设。 */
    public @Nullable LootTableContextPrior invocationContextPrior(LootInvocationAddress address) {
        return address.kind() == Kind.ENTRY ? contextPrior(address.rootTable()) : null;
    }

    /** 解析与求值共用的生效表。缺失引用按原版返回空表。 */
    public LootTable table(ResourceLocation id) {
        return this.registries.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
    }

    /** 绑定本代注册表的谓词引用路径，每次遍历拥有独立的活动路径。 */
    public LootPredicateReferences predicateReferences() {
        return new LootPredicateReferences(id -> registries.get().lookup(Registries.PREDICATE)
                .flatMap(registry -> registry.get(ResourceKey.create(Registries.PREDICATE, id)))
                .map(Holder::value).orElse(null));
    }

    /** 返回生效对象可编码的展示语义，同一资源代次只编码一次。 */
    public JsonElement effectiveJson(ResourceLocation tableId) {
        return source(tableId).json();
    }

    /** 返回单表规范化后的 JSON 与对应内容摘要，同一代次内供测量指纹直接复用。 */
    public CanonicalTable canonicalTable(ResourceLocation tableId) {
        return canonicalTables.computeIfAbsent(tableId, id -> {
            JsonElement canonical = LootCodecCanonicalizer.json(effectiveJson(id));
            LootCacheDigest digest = LootCacheDigest.of(writer -> writeCanonicalJson(writer, canonical));
            return new CanonicalTable(canonical, digest);
        });
    }

    /** 缓存同代次条件对象的规范化 JSON，避免跨表测量指纹重复执行条件编码与排序。 */
    public @Nullable JsonElement canonicalConditionJson(LootItemCondition condition) {
        synchronized (this.canonicalConditions) {
            return this.canonicalConditions.computeIfAbsent(condition, key ->
                    LootItemCondition.DIRECT_CODEC.encodeStart(this.ops, key)
                            .result()
                            .map(LootCodecCanonicalizer::json)).orElse(null);
        }
    }

    /** 缓存同代次物品注册原型的默认组件摘要；若任一组件不可编码则返回空。 */
    public @Nullable LootCacheDigest itemPrototypeComponentsDigest(ResourceLocation itemId, RegistryOps<Tag> nbtOps) {
        return itemPrototypeComponentDigests.computeIfAbsent(itemId, id -> encodeItemPrototypeComponents(id, nbtOps))
                .orElse(null);
    }

    private static Optional<LootCacheDigest> encodeItemPrototypeComponents(ResourceLocation itemId,
                                                                           RegistryOps<Tag> nbtOps) {
        Item item = BuiltInRegistries.ITEM.get(itemId);
        List<TypedComponentEntry> ordered = new ArrayList<>();
        for (TypedDataComponent<?> component : item.components()) {
            var key = BuiltInRegistries.DATA_COMPONENT_TYPE.getResourceKey(component.type());
            if (key.isEmpty()) {
                return Optional.empty();
            }
            var encoded = component.encodeValue(nbtOps).result();
            if (encoded.isEmpty()) {
                return Optional.empty();
            }
            ResourceLocation componentId = key.get().location();
            Tag canonical = LootCodecCanonicalizer.component(NbtOps.INSTANCE, componentId.toString(), encoded.get());
            ordered.add(new TypedComponentEntry(componentId, canonical));
        }
        ordered.sort(Comparator.comparing(TypedComponentEntry::id));
        LootCacheDigest digest = LootCacheDigest.of(writer -> {
            writer.integer(ordered.size());
            for (TypedComponentEntry entry : ordered) {
                writer.text(entry.id().toString());
                writer.tag(entry.value());
            }
        });
        return Optional.of(digest);
    }

    /** 以统一结构将已规范化的 JSON 馈入摘要写入器。 */
    public static void writeCanonicalJson(LootCacheDigest.Writer out, JsonElement value) {
        if (value instanceof JsonObject object) {
            out.integer(0);
            out.integer(object.size());
            for (String key : object.keySet()) {
                out.text(key);
                writeCanonicalJson(out, object.get(key));
            }
        } else if (value.isJsonArray()) {
            out.integer(1);
            var elements = value.getAsJsonArray().asList();
            out.integer(elements.size());
            for (JsonElement element : elements) {
                writeCanonicalJson(out, element);
            }
        } else {
            out.integer(2);
            out.text(value.toString());
        }
    }

    /** 同一资源代次内缓存的单表规范 JSON 及其结构摘要。 */
    public record CanonicalTable(JsonElement json, LootCacheDigest digest) {}

    private record TypedComponentEntry(ResourceLocation id, Tag value) {}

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

    /** 结构、目录、测量及作者诊断共用的本代契约。 */
    public LootNodeContracts contracts() {
        return contracts;
    }

    private FunctionSequence functions(ResourceLocation id, String position, List<LootItemFunction> originals,
                                       List<LootCallSite> calls, List<StackReplacement> stackReplacements) {
        if (originals.isEmpty()) return FunctionSequence.EMPTY;
        var steps = new ArrayList<LootItemFunction>();
        var replacements = new LinkedHashMap<Integer, StackReplacement>();
        for (int i = 0; i < originals.size(); i++) {
            var function = originals.get(i);
            if (function instanceof SequenceFunction) {
                steps.add(function);
                continue;
            }
            var effect = contracts.function(function, ops);
            if (effect == LootNodeContracts.Identity.PRESERVE) continue;
            if (effect instanceof LootNodeContracts.Call(var target)) {
                var site = new LootCallSite(id, target, position + "/functions/" + i, LootCallSite.Kind.NATIVE_RAW);
                var replacement = new StackReplacement(site, function);
                replacements.put(steps.size(), replacement);
                calls.add(site);
                stackReplacements.add(replacement);
            }
            if (effect instanceof LootNodeContracts.SetCount(var low, var high)) {
                var count = low == high ? ConstantValue.exactly(low) : UniformGenerator.between(low, high);
                var builder = SetItemCountFunction.setCount(count);
                if (function instanceof LootItemConditionalFunction conditional) {
                    for (var condition : conditional.predicates) builder.when(() -> condition);
                }
                steps.add(builder.build());
            } else {
                steps.add(function);
            }
        }
        return new FunctionSequence(List.copyOf(steps), Collections.unmodifiableMap(replacements));
    }

    private TableShape shape(ResourceLocation id, LootTable table, String position, int depth) {
        List<PoolShape> pools = new ArrayList<>(table.pools.size());
        List<LootCallSite> calls = new ArrayList<>();
        List<StackReplacement> stackReplacements = new ArrayList<>();
        for (int index = 0; index < table.pools.size(); index++) {
            LootPool pool = table.pools.get(index);
            String poolPath = position + "/pools/" + index;
            var entries = entries(id, pool.entries, poolPath + "/entries", calls, stackReplacements,
                    depth + TABLE_TO_ENTRY_DEPTH);
            var functions = functions(id, poolPath, pool.functions, calls, stackReplacements);
            pools.add(new PoolShape(pool, entries, functions));
        }
        var functions = functions(id, position, table.functions, calls, stackReplacements);
        return new TableShape(table, List.copyOf(pools), List.copyOf(calls), List.copyOf(stackReplacements), functions, false);
    }

    private List<EntryShape> entries(ResourceLocation id, List<LootPoolEntryContainer> entries,
                                     String parent, List<LootCallSite> calls, List<StackReplacement> stackReplacements,
                                     int depth) {
        List<EntryShape> result = new ArrayList<>(entries.size());
        for (int index = 0; index < entries.size(); index++) {
            LootPoolEntryContainer entry = entries.get(index);
            String position = parent + "/" + index;
            EntryKind kind = entryKind(entry);
            var functions = kind != EntryKind.TAG_MEMBERS && entry instanceof LootPoolSingletonContainer singleton
                    ? functions(id, position, singleton.functions, calls, stackReplacements) : FunctionSequence.EMPTY;
            var declared = kind == EntryKind.OPAQUE ? contracts.entry(entry, ops) : LootNodeContracts.Identity.UNKNOWN;
            if (declared instanceof LootNodeContracts.Call(var target)) {
                var call = new LootCallSite(id, target, position, LootCallSite.Kind.NATIVE_RAW);
                calls.add(call);
                result.add(new EntryShape(entry, EntryKind.NAMED_TABLE, position, List.of(), call, null, functions, List.of()));
            } else if (declared instanceof LootNodeContracts.Open(var items)) {
                result.add(new EntryShape(entry, kind, position, List.of(), null, null, functions, items));
            } else if (entry instanceof NestedLootTable nested && kind == EntryKind.NAMED_TABLE) {
                var key = nested.contents.left().orElseThrow();
                var call = new LootCallSite(id, key.location(), position, LootCallSite.Kind.NATIVE_RAW);
                calls.add(call);
                result.add(new EntryShape(entry, kind, position, List.of(), call, null, functions, List.of()));
            } else if (entry instanceof NestedLootTable nested && kind == EntryKind.INLINE_TABLE) {
                LootTable table = nested.contents.right().orElseThrow();
                TableShape inline = depth + 1 + TABLE_TO_ENTRY_DEPTH > MAX_ENTRY_DEPTH
                        ? new TableShape(table, List.of(), List.of(), List.of(), FunctionSequence.EMPTY, true)
                        : shape(id, table, position + "/value", depth + 1);
                calls.addAll(inline.calls());
                stackReplacements.addAll(inline.stackReplacements());
                result.add(new EntryShape(entry, kind, position, List.of(), null, inline, functions, List.of()));
            } else if (entry instanceof CompositeEntryBase composite && !composite.children.isEmpty()) {
                if (depth >= MAX_ENTRY_DEPTH) {
                    result.add(new EntryShape(entry, EntryKind.DEPTH_LIMIT, position, List.of(), null, null, functions, List.of()));
                } else {
                    result.add(new EntryShape(entry, kind, position,
                            entries(id, composite.children, position + "/children", calls, stackReplacements, depth + 1), null, null, functions, List.of()));
                }
            } else {
                result.add(new EntryShape(entry, kind, position, List.of(), null, null, functions, List.of()));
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

    /** 生效表体读取的工具附魔和中间栈，包含组合及具名函数。 */
    public EnchantmentDependencies enchantmentDependencies(ResourceLocation table) {
        return enchantmentDependencies.computeIfAbsent(table, id -> {
            var dependencies = new EnchantmentReads();
            collectEnchantmentReads(shape(id), dependencies, new HashSet<>());
            return new EnchantmentDependencies(Collections.unmodifiableSet(dependencies.enchantments), dependencies.stackDependent);
        });
    }

    /** 从同一份生效函数解析工具附魔输入，供捕获与编译共用。 */
    public @Nullable Holder<Enchantment> bonusEnchantment(ApplyBonusCount function) {
        return computeFunctionMeta(function, BonusEnchantment.class, codecOps -> {
            var holder = ApplyBonusCount.CODEC.codec().encodeStart(codecOps, function).result()
                    .flatMap(encoded -> Enchantment.CODEC.parse(codecOps, encoded.getAsJsonObject().get("enchantment"))
                            .result());
            return new BonusEnchantment(holder.orElse(null));
        }).holder();
    }

    /** 生效表的场景工具附魔和平台栈判定依赖。 */
    public record EnchantmentDependencies(Set<Holder<Enchantment>> enchantments, boolean stackDependent) {}

    private static final class EnchantmentReads {
        private final Set<Holder<Enchantment>> enchantments = new LinkedHashSet<>();
        private boolean stackDependent;
    }

    private void collectEnchantmentReads(TableShape shape, EnchantmentReads dependencies,
                                          Set<ResourceKey<LootItemFunction>> seen) {
        collectEnchantmentFunctions(shape.table().functions, dependencies, seen);
        for (var pool : shape.pools()) {
            collectEnchantmentFunctions(pool.sequence().ordinaryFunctions(0), dependencies, seen);
            for (var entry : pool.entries()) {
                collectEnchantmentReads(entry, dependencies, seen);
            }
        }
    }

    private void collectEnchantmentReads(EntryShape shape, EnchantmentReads dependencies,
                                          Set<ResourceKey<LootItemFunction>> seen) {
        collectEnchantmentFunctions(shape.functions(), dependencies, seen);
        if (shape.inline() != null) {
            collectEnchantmentReads(shape.inline(), dependencies, seen);
        }
        for (var child : shape.children()) {
            collectEnchantmentReads(child, dependencies, seen);
        }
    }

    private void collectEnchantmentFunctions(List<LootItemFunction> functions, EnchantmentReads dependencies,
                                       Set<ResourceKey<LootItemFunction>> seen) {
        var pending = new ArrayDeque<>(functions);
        while (!pending.isEmpty()) {
            switch (pending.removeFirst()) {
                case ApplyBonusCount bonus -> {
                    var enchantment = bonusEnchantment(bonus);
                    if (enchantment != null) {
                        dependencies.enchantments.add(enchantment);
                    }
                }
                case EnchantRandomlyFunction ignored -> dependencies.stackDependent = true;
                case EnchantWithLevelsFunction ignored -> dependencies.stackDependent = true;
                case SequenceFunction sequence -> pending.addAll(sequence.functions);
                case FilteredFunction filtered -> pending.add(filtered.modifier);
                case FunctionReference reference -> {
                    if (seen.add(reference.name)) {
                        function(reference.name).ifPresent(pending::add);
                    }
                }
                default -> {}
            }
        }
    }

    /** 读取本资源代次的具名物品修改器。 */
    public Optional<LootItemFunction> function(ResourceKey<LootItemFunction> key) {
        return registries.get().lookup(Registries.ITEM_MODIFIER)
                .flatMap(registry -> registry.get(key)).map(Holder::value);
    }

    private record BonusEnchantment(@Nullable Holder<Enchantment> holder) {}

    /** 概率求值沿用原版 tag 成员顺序。 */
    public List<Holder<Item>> tagMembers(TagKey<Item> tag) {
        return this.itemTags.getOrDefault(tag, List.of());
    }

    /** 目录预算按成员 ID 分配，避免标签的枚举顺序改变保留的路径。 */
    public List<Holder<Item>> catalogTagMembers(TagKey<Item> tag) {
        return this.catalogTags.computeIfAbsent(tag, key -> tagMembers(key).stream()
                .sorted(Comparator.comparing(holder -> BuiltInRegistries.ITEM.getKey(holder.value())))
                .toList());
    }

    /** 生效表的池及其本地具名调用，内联表的调用保留出现顺序。 */
    public record TableShape(LootTable table, List<PoolShape> pools, List<LootCallSite> calls,
                             List<StackReplacement> stackReplacements, FunctionSequence sequence, boolean depthCutoff) {
        /** 表的运行时实现是否由共用结构描述。 */
        public boolean known() {
            return !depthCutoff && table.getClass() == LootTable.class && pools.stream().allMatch(PoolShape::known);
        }

        /** 本表结构是否因组合或内联调用深度被截断。 */
        public boolean depthLimited() {
            return depthCutoff || pools.stream().anyMatch(PoolShape::depthLimited);
        }
    }

    /** 池函数的子表调用及其实际触发条件。 */
    public record StackReplacement(LootCallSite call, LootItemFunction function) {
        /** 读取同一个生效函数对象的触发条件。 */
        public List<LootItemCondition> conditions() {
            return function instanceof LootItemConditionalFunction conditional ? conditional.predicates : List.of();
        }
    }

    /** 保留替换位点和原栈继续执行的后缀，供表、池、条目复用。 */
    public record FunctionSequence(List<LootItemFunction> steps, Map<Integer, StackReplacement> replacements) {
        private static final FunctionSequence EMPTY = new FunctionSequence(List.of(), Map.of());

        /** 返回指定位置起仍对同一个原物品栈生效的普通函数。 */
        public List<LootItemFunction> ordinaryFunctions(int start) {
            if (replacements.isEmpty()) {
                return steps.subList(start, steps.size());
            }
            List<LootItemFunction> ordinary = new ArrayList<>();
            for (int index = start; index < steps.size(); index++) {
                if (!replacements.containsKey(index)) {
                    ordinary.add(steps.get(index));
                }
            }
            return ordinary;
        }
    }

    /** 生效池及其条目形状。 */
    public record PoolShape(LootPool pool, List<EntryShape> entries, FunctionSequence sequence) {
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
                             @Nullable LootCallSite call, @Nullable TableShape inline,
                             FunctionSequence sequence, List<ResourceLocation> candidates) {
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
                case INLINE_TABLE -> Objects.requireNonNull(inline).known();
                case GROUP, SEQUENCE, ALTERNATIVES -> children.stream().allMatch(EntryShape::known);
                default -> true;
            };
        }

        private boolean depthLimited() {
            return kind == EntryKind.DEPTH_LIMIT || inline != null && inline.depthLimited()
                    || children.stream().anyMatch(EntryShape::depthLimited);
        }
    }

    /** 编码丢失的语义按资源代隔离派生缓存。 */
    public boolean hasPartialEncoding(ResourceLocation tableId) {
        return source(tableId).partial();
    }

    private Source source(ResourceLocation tableId) {
        return this.sources.computeIfAbsent(tableId, this::readSource);
    }

    private Source readSource(ResourceLocation tableId) {
        TableShape shape = shape(tableId);
        LootTable table = shape.table();
        JsonElement effective = null;
        if (!shape.depthLimited()) {
            var encoded = LootTable.DIRECT_CODEC.encodeStart(this.ops, table);
            effective = encoded.result().orElse(null);
            encoded.error().ifPresent(error -> Constants.LOG.warn(
                    "{}Runtime loot table {} has a partial source encoding: {}", Constants.LOG_TAG, tableId, error.message()));
        }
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
        return new Source(effective, partial);
    }

    private record Source(JsonElement json, boolean partial) {}
}
