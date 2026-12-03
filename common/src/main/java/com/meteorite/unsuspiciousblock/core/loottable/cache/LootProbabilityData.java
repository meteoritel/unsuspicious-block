package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 战利品表逐输入求值证据及其候选来源的可重建缓存。 */
public final class LootProbabilityData extends SavedData {
    private static final String FILE_NAME = "unsuspiciousblock_loot_probability";
    private static final int FORMAT_VERSION = 11;
    private static final int MAX_PARAMETER_COMBINATIONS = 8;

    private static final String TAG_FORMAT_VERSION = "format_version";
    private static final String TAG_ENTRIES = "entries";
    private static final String TAG_TABLE_ID = "table_id";
    private static final String TAG_HASH = "hash";
    private static final String TAG_DISCOVERY = "discovery";
    private static final String TAG_DISCOVERY_ITEMS = "items";
    private static final String TAG_KEY = "key";
    private static final String TAG_VALUE = "value";
    private static final String TAG_HAS_DIRECT_SOURCE = "has_direct_source";
    private static final String TAG_SOURCE_CHILD_TABLES = "source_child_tables";
    private static final String TAG_INLINE_SOURCES = "inline_sources";
    private static final String TAG_INPUTS = "inputs";
    private static final String TAG_INPUT_KEY = "input_key";
    private static final String TAG_ITEMS = "items";
    private static final String TAG_CHILDREN = "children";
    private static final String TAG_GROUPS = "groups";
    private static final String TAG_POSSIBLE_UNLISTED = "possible_unlisted";
    private static final String STATE_UNKNOWN = "unknown";
    private static final String STATE_SAMPLED = "sampled";
    private static final String STATE_EXACT = "exact";
    private static final String STATE_BASELINE = "baseline";
    private static final String STATE_INTERVAL = "interval";
    private static final String TAG_HITS = "hits";
    private static final String TAG_DRAWS = "draws";
    private static final String TAG_REASON = "reason";
    private static final String TAG_REFERENCE_REASON = "reference_reason";
    private static final String TAG_EXCLUDED_RULES = "excluded_rules";
    private static final String TAG_STATE = "state";
    private static final String TAG_LOWER = "lower";
    private static final String TAG_UPPER = "upper";

    private static final SavedData.Factory<LootProbabilityData> FACTORY = new SavedData.Factory<>(
            LootProbabilityData::new,
            LootProbabilityData::load,
            DataFixTypes.LEVEL
    );

    private final Map<ResourceLocation, TableProbabilityEntry> entries = new LinkedHashMap<>();
    private final Map<ResourceLocation, TableProbabilityEntry> resourceEntries = new LinkedHashMap<>();
    private String resourceScope;

    /** 目录对当前战利品表签发的缓存身份以及需保护的共享基准。 */
    public record Table(ResourceLocation id, String hash, String baselineKey, boolean persistent) {
    }

    /** 取得当前世界所有维度共用的概率缓存。 */
    public static LootProbabilityData get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, FILE_NAME);
    }

    private LootProbabilityData() {
    }

    // ==================== 读取 ====================

    static LootProbabilityData load(CompoundTag tag, HolderLookup.Provider registries) {
        LootProbabilityData data = new LootProbabilityData();
        if (!tag.contains(TAG_FORMAT_VERSION, Tag.TAG_INT)) {
            Constants.LOG.info(Constants.LOG_TAG + "Loot probability cache has no format_version; rebuilding as a cache miss");
            return data;
        }
        int version = tag.getInt(TAG_FORMAT_VERSION);
        if (version != FORMAT_VERSION) {
            Constants.LOG.info(Constants.LOG_TAG + "Loot probability cache format {} does not match {}; rebuilding as a cache miss", version, FORMAT_VERSION);
            return data;
        }

        ListTag entriesTag = tag.getList(TAG_ENTRIES, Tag.TAG_COMPOUND);
        int skipped = 0;
        for (int i = 0; i < entriesTag.size(); i++) {
            CompoundTag entryTag = entriesTag.getCompound(i);
            ResourceLocation tableId = ResourceLocation.tryParse(entryTag.getString(TAG_TABLE_ID));
            if (tableId == null || entryTag.getString(TAG_HASH).isEmpty()) {
                skipped++;
                continue;
            }
            Map<String, InputMeasurement> inputs = readInputs(entryTag);
            if (inputs.isEmpty()) {
                skipped++;
                continue;
            }
            data.entries.put(tableId, new TableProbabilityEntry(entryTag.getString(TAG_HASH), inputs));
        }
        if (skipped > 0) {
            Constants.LOG.info(Constants.LOG_TAG + "Skipped {} incomplete loot probability cache entries", skipped);
        }
        Constants.LOG.debug(Constants.LOG_TAG + "Loaded {} loot table probability entries from saved data", data.entries.size());
        return data;
    }

    // 任一条目无法解析时返回 null 表示该表整体不可用
    @Nullable
    private static Map<String, DiscoveryRecord> readDiscovery(CompoundTag entryTag) {
        if (!entryTag.contains(TAG_DISCOVERY, Tag.TAG_COMPOUND)) {
            return null;
        }
        if (!(entryTag.getCompound(TAG_DISCOVERY).get(TAG_DISCOVERY_ITEMS) instanceof ListTag itemsTag)
                || !itemsTag.isEmpty() && itemsTag.getElementType() != Tag.TAG_COMPOUND) return null;
        Map<String, DiscoveryRecord> discovery = new LinkedHashMap<>();
        for (int i = 0; i < itemsTag.size(); i++) {
            CompoundTag itemTag = itemsTag.getCompound(i);
            String key = itemTag.getString(TAG_KEY);
            if (LootResultSignature.fromStoredKey(key) == null) {
                return null;
            }
            ListTag sourceTags = itemTag.getList(TAG_SOURCE_CHILD_TABLES, Tag.TAG_STRING);
            List<ResourceLocation> sources = new ArrayList<>(sourceTags.size());
            for (int k = 0; k < sourceTags.size(); k++) {
                ResourceLocation source = ResourceLocation.tryParse(sourceTags.getString(k));
                if (source != null) {
                    sources.add(source);
                }
            }
            ListTag inlineTags = itemTag.getList(TAG_INLINE_SOURCES, Tag.TAG_STRING);
            List<String> inlineSources = new ArrayList<>(inlineTags.size());
            for (int k = 0; k < inlineTags.size(); k++) {
                inlineSources.add(inlineTags.getString(k));
            }
            discovery.put(key, new DiscoveryRecord(itemTag.getBoolean(TAG_HAS_DIRECT_SOURCE), sources, inlineSources));
        }
        return discovery;
    }

    private static Map<String, InputMeasurement> readInputs(CompoundTag entryTag) {
        ListTag inputsTag = entryTag.getList(TAG_INPUTS, Tag.TAG_COMPOUND);
        Map<String, InputMeasurement> inputs = new LinkedHashMap<>();
        for (int i = 0; i < inputsTag.size(); i++) {
            CompoundTag inputTag = inputsTag.getCompound(i);
            String inputKey = inputTag.getString(TAG_INPUT_KEY);
            InputMeasurement measurement = inputKey.isEmpty() ? null : readMeasurement(inputTag);
            if (measurement == null) {
                Constants.LOG.debug(Constants.LOG_TAG + "Skipping invalid loot probability input: table={} input={}",
                        entryTag.getString(TAG_TABLE_ID), inputKey);
            } else {
                inputs.put(inputKey, measurement);
            }
        }
        return inputs;
    }

    private static @Nullable InputMeasurement readMeasurement(CompoundTag inputTag) {
        for (String key : List.of(TAG_ITEMS, TAG_CHILDREN, TAG_GROUPS)) {
            if (!(inputTag.get(key) instanceof ListTag list)
                    || !list.isEmpty() && list.getElementType() != Tag.TAG_COMPOUND) return null;
        }
        Map<String, Evidence> items = readValueMap(inputTag.getList(TAG_ITEMS, Tag.TAG_COMPOUND));
        Map<String, Evidence> groups = readValueMap(inputTag.getList(TAG_GROUPS, Tag.TAG_COMPOUND));
        Map<String, DiscoveryRecord> discovery = readDiscovery(inputTag);
        if (items == null || groups == null || discovery == null) return null;

        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
        ListTag childrenTag = inputTag.getList(TAG_CHILDREN, Tag.TAG_COMPOUND);
        for (int i = 0; i < childrenTag.size(); i++) {
            CompoundTag childTag = childrenTag.getCompound(i);
            ResourceLocation id = ResourceLocation.tryParse(childTag.getString(TAG_TABLE_ID));
            Evidence evidence = readEvidence(childTag);
            if (id == null || evidence == null) return null;
            children.put(id, evidence);
        }
        return new InputMeasurement(items, children, groups, inputTag.getBoolean(TAG_POSSIBLE_UNLISTED), discovery);
    }

    // 条目列表里每项形如 { "key": String, "value": valueTag }
    @Nullable
    private static Map<String, Evidence> readValueMap(ListTag listTag) {
        Map<String, Evidence> values = new LinkedHashMap<>();
        for (int i = 0; i < listTag.size(); i++) {
            CompoundTag itemTag = listTag.getCompound(i);
            String key = itemTag.getString(TAG_KEY);
            Evidence value = readEvidence(itemTag);
            if (key.isEmpty() || value == null) {
                return null;
            }
            values.put(key, value);
        }
        return values;
    }

    // 严格读取测量值：非 CompoundTag（含旧版 StringTag）一律返回 null，不猜测、不转换
    @Nullable
    private static Evidence readEvidence(CompoundTag parent) {
        if (!parent.contains(TAG_VALUE, Tag.TAG_COMPOUND)) {
            return null;
        }
        CompoundTag value = parent.getCompound(TAG_VALUE);
        if (!value.contains(TAG_STATE, Tag.TAG_STRING)) {
            return null;
        }
        String state = value.getString(TAG_STATE);
        try {
            return switch (state) {
                case STATE_UNKNOWN -> value.contains(TAG_REASON, Tag.TAG_STRING)
                        ? Probability.unknown(UnknownReason.valueOf(value.getString(TAG_REASON))) : null;
                case STATE_EXACT -> value.contains(TAG_LOWER, Tag.TAG_DOUBLE)
                        ? new Probability.Exact(value.getDouble(TAG_LOWER)) : null;
                case STATE_INTERVAL -> value.contains(TAG_LOWER, Tag.TAG_DOUBLE)
                        && value.contains(TAG_UPPER, Tag.TAG_DOUBLE) && value.contains(TAG_REASON, Tag.TAG_STRING)
                        ? new Probability.Interval(value.getDouble(TAG_LOWER), value.getDouble(TAG_UPPER),
                                UnknownReason.valueOf(value.getString(TAG_REASON))) : null;
                case STATE_BASELINE -> value.contains(TAG_LOWER, Tag.TAG_DOUBLE)
                        && value.contains(TAG_UPPER, Tag.TAG_DOUBLE) && value.contains(TAG_REASON, Tag.TAG_STRING)
                        ? readBaseline(value) : null;
                case STATE_SAMPLED -> value.contains(TAG_HITS, Tag.TAG_INT) && value.contains(TAG_DRAWS, Tag.TAG_INT)
                        ? new Probability.Sampled(value.getInt(TAG_HITS), value.getInt(TAG_DRAWS)) : null;
                default -> null;
            };
        } catch (IllegalArgumentException exception) {
            // 数值越界/非有限：视为该表缓存未命中，而不是把非法值交给下游
            Constants.LOG.debug(Constants.LOG_TAG + "Ignoring invalid cached loot probability ({}); treating it as a cache miss", exception.getMessage());
            return null;
        }
    }

    private static Probability.Baseline readBaseline(CompoundTag value) {
        var reasons = value.getList(TAG_EXCLUDED_RULES, Tag.TAG_STRING);
        List<ResourceLocation> rules = new ArrayList<>(reasons.size());
        for (int i = 0; i < reasons.size(); i++) rules.add(ResourceLocation.parse(reasons.getString(i)));
        UnknownReason reference = value.contains(TAG_REFERENCE_REASON, Tag.TAG_STRING)
                ? UnknownReason.valueOf(value.getString(TAG_REFERENCE_REASON)) : null;
        return new Probability.Baseline(value.getDouble(TAG_LOWER), value.getDouble(TAG_UPPER),
                UnknownReason.valueOf(value.getString(TAG_REASON)), reference, rules);
    }

    // ==================== 写入 ====================

    @Override
    public @NotNull CompoundTag save(@NotNull CompoundTag tag, HolderLookup.@NotNull Provider registries) {
        tag.putInt(TAG_FORMAT_VERSION, FORMAT_VERSION);

        ListTag entriesTag = new ListTag();
        synchronized (this) {
            for (Map.Entry<ResourceLocation, TableProbabilityEntry> entry : entries.entrySet()) {
                CompoundTag entryTag = new CompoundTag();
                entryTag.putString(TAG_TABLE_ID, entry.getKey().toString());
                entryTag.putString(TAG_HASH, entry.getValue().hash());
                entryTag.put(TAG_INPUTS, writeInputs(entry.getValue().inputs()));
                entriesTag.add(entryTag);
            }
        }
        tag.put(TAG_ENTRIES, entriesTag);
        return tag;
    }

    private static CompoundTag writeDiscovery(Map<String, DiscoveryRecord> discovery) {
        ListTag itemsTag = new ListTag();
        for (Map.Entry<String, DiscoveryRecord> item : discovery.entrySet()) {
            CompoundTag itemTag = new CompoundTag();
            itemTag.putString(TAG_KEY, item.getKey());
            itemTag.putBoolean(TAG_HAS_DIRECT_SOURCE, item.getValue().hasDirectSource());
            ListTag sourceTags = new ListTag();
            for (ResourceLocation source : item.getValue().sourceChildTables()) {
                sourceTags.add(StringTag.valueOf(source.toString()));
            }
            itemTag.put(TAG_SOURCE_CHILD_TABLES, sourceTags);
            ListTag inlineTags = new ListTag();
            item.getValue().inlineSources().forEach(source -> inlineTags.add(StringTag.valueOf(source)));
            itemTag.put(TAG_INLINE_SOURCES, inlineTags);
            itemsTag.add(itemTag);
        }
        CompoundTag discoveryTag = new CompoundTag();
        discoveryTag.put(TAG_DISCOVERY_ITEMS, itemsTag);
        return discoveryTag;
    }

    private static ListTag writeInputs(Map<String, InputMeasurement> inputs) {
        ListTag inputsTag = new ListTag();
        for (Map.Entry<String, InputMeasurement> input : inputs.entrySet()) {
            InputMeasurement measurement = input.getValue();
            CompoundTag inputTag = new CompoundTag();
            inputTag.putString(TAG_INPUT_KEY, input.getKey());
            inputTag.putBoolean(TAG_POSSIBLE_UNLISTED, measurement.possibleUnlisted());
            inputTag.put(TAG_DISCOVERY, writeDiscovery(measurement.discovery()));
            inputTag.put(TAG_ITEMS, writeItems(measurement.items()));
            inputTag.put(TAG_GROUPS, writeItems(measurement.groups()));
            ListTag childrenTag = new ListTag();
            for (Map.Entry<ResourceLocation, Evidence> child : measurement.children().entrySet()) {
                CompoundTag childTag = new CompoundTag();
                childTag.putString(TAG_TABLE_ID, child.getKey().toString());
                childTag.put(TAG_VALUE, writeEvidence(child.getValue()));
                childrenTag.add(childTag);
            }
            inputTag.put(TAG_CHILDREN, childrenTag);
            inputsTag.add(inputTag);
        }
        return inputsTag;
    }

    private static ListTag writeItems(Map<String, Evidence> items) {
        ListTag itemsTag = new ListTag();
        for (Map.Entry<String, Evidence> item : items.entrySet()) {
            CompoundTag itemTag = new CompoundTag();
            itemTag.putString(TAG_KEY, item.getKey());
            itemTag.put(TAG_VALUE, writeEvidence(item.getValue()));
            itemsTag.add(itemTag);
        }
        return itemsTag;
    }

    // 函数观测摘要：只写"进过哪些函数执行体"与捕获状态，不写任何静态派生结论
    private static CompoundTag writeEvidence(Evidence value) {
        CompoundTag tag = new CompoundTag();
        switch (value) {
            case Probability.Unknown unknown -> {
                tag.putString(TAG_STATE, STATE_UNKNOWN);
                tag.putString(TAG_REASON, unknown.reason().name());
            }
            case Probability.Exact exact -> {
                tag.putString(TAG_STATE, STATE_EXACT);
                tag.putDouble(TAG_LOWER, exact.fraction());
            }
            case Probability.Interval interval -> {
                tag.putString(TAG_STATE, STATE_INTERVAL);
                tag.putDouble(TAG_LOWER, interval.lower());
                tag.putDouble(TAG_UPPER, interval.upper());
                tag.putString(TAG_REASON, interval.reason().name());
            }
            case Probability.Baseline baseline -> {
                tag.putString(TAG_STATE, STATE_BASELINE);
                tag.putDouble(TAG_LOWER, baseline.lower());
                tag.putDouble(TAG_UPPER, baseline.upper());
                tag.putString(TAG_REASON, baseline.reason().name());
                if (baseline.referenceReason() != null) tag.putString(TAG_REFERENCE_REASON, baseline.referenceReason().name());
                ListTag rules = new ListTag();
                for (var id : baseline.excludedRules()) rules.add(StringTag.valueOf(id.toString()));
                tag.put(TAG_EXCLUDED_RULES, rules);
            }
            case Probability.Sampled sampled -> {
                tag.putString(TAG_STATE, STATE_SAMPLED);
                tag.putInt(TAG_HITS, sampled.hits());
                tag.putInt(TAG_DRAWS, sampled.draws());
            }
        }
        return tag;
    }

    /** 在成功发布目录时切换资源作用域，释放上一代不可持久化的结果。 */
    public synchronized void useResources(String scope) {
        if (!scope.equals(resourceScope)) {
            resourceEntries.clear();
            resourceScope = scope;
        }
    }

    /** 读取已签发输入的最终证据，并更新对应缓存的最近访问顺序。 */
    public synchronized @Nullable InputMeasurement lookup(Table table, SimulationInput input) {
        String key = input.key();
        TableProbabilityEntry entry = entriesFor(table).get(table.id());
        if (entry == null || !entry.hash().equals(table.hash()) || !entry.inputs().containsKey(key)) {
            Constants.LOG.debug(Constants.LOG_TAG + "Loot probability cache miss: table={} hash={} input={} reason={}",
                    table.id(), table.hash(), key, entry == null ? "table_absent"
                            : !entry.hash().equals(table.hash()) ? "content_changed" : "input_absent");
            return null;
        }
        return access(table, entry, key);
    }

    /** 提交已验证的最终测量。重复提交直接返回已缓存证据。 */
    public synchronized InputMeasurement commit(Table table, SimulationInput input, SimulationMeasurement measurement) {
        String key = input.key();
        var cache = entriesFor(table);
        TableProbabilityEntry entry = cache.get(table.id());
        if (entry == null || !entry.hash().equals(table.hash())) {
            if (table.persistent() && entry != null && entry.inputs().keySet().stream()
                    .anyMatch(previous -> !previous.equals(table.baselineKey()))) {
                Constants.LOG.info(Constants.LOG_TAG
                                + "Replacing saved loot probability inputs after content change: table={} saved_hash={} new_hash={}",
                        table.id(), entry.hash(), table.hash());
            }
            entry = new TableProbabilityEntry(table.hash(), Map.of());
            cache.put(table.id(), entry);
        }
        var inputs = entry.inputs();
        if (inputs.containsKey(key)) return access(table, entry, key);

        InputMeasurement reading = InputMeasurement.from(measurement);
        inputs.put(key, reading);
        while (inputs.size() > MAX_PARAMETER_COMBINATIONS) {
            var keys = inputs.keySet().iterator();
            if (keys.next().equals(table.baselineKey())) keys.next();
            keys.remove();
        }
        if (table.persistent()) setDirty();
        Constants.LOG.debug(Constants.LOG_TAG + "Stored loot probability: table={} hash={} input={} persistent={}",
                table.id(), table.hash(), key, table.persistent());
        return reading;
    }

    private Map<ResourceLocation, TableProbabilityEntry> entriesFor(Table table) {
        return table.persistent() ? entries : resourceEntries;
    }

    private InputMeasurement access(Table table, TableProbabilityEntry entry, String key) {
        var inputs = entry.inputs();
        if (table.persistent() && !key.equals(inputs.lastEntry().getKey())) setDirty();
        return inputs.get(key);
    }

    /** 清空当前世界的概率结果，使显式重建后的查询重新求值。 */
    public synchronized void clear() {
        entries.clear();
        resourceEntries.clear();
        setDirty();
    }

    private record TableProbabilityEntry(String hash, LinkedHashMap<String, InputMeasurement> inputs) {
        private TableProbabilityEntry(String hash, Map<String, InputMeasurement> inputs) {
            this(hash, new LinkedHashMap<>(16, 0.75F, true));
            this.inputs.putAll(inputs);
        }
    }

    /** 动态条目在对应输入下的直接来源与子表来源。 */
    public record DiscoveryRecord(boolean hasDirectSource, List<ResourceLocation> sourceChildTables, List<String> inlineSources) {
        public DiscoveryRecord {
            sourceChildTables = List.copyOf(sourceChildTables);
            inlineSources = List.copyOf(inlineSources);
        }
    }

    /** 一个已完成输入的证据，按物品签名和直接子表索引。 */
    public record InputMeasurement(Map<String, Evidence> items, Map<ResourceLocation, Evidence> children,
                                   Map<String, Evidence> groups,
                                   boolean possibleUnlisted, Map<String, DiscoveryRecord> discovery) {
        /** 从 Worker 最终测量或预览中冻结供展示派生读取的证据。 */
        public static InputMeasurement from(SimulationMeasurement measurement) {
            Map<String, DiscoveryRecord> discoveries = new LinkedHashMap<>();
            for (String key : measurement.discoveredSignatures().keySet()) {
                discoveries.put(key, new DiscoveryRecord(measurement.discoveredDirectly().contains(key),
                        measurement.discoveredChildSources().getOrDefault(key, List.of()),
                        measurement.discoveredInlineSources().getOrDefault(key, List.of())));
            }
            return new InputMeasurement(measurement.itemProbabilities(), measurement.childProbabilities(),
                    measurement.groupProbabilities(), measurement.possibleUnlisted(), discoveries);
        }

        public InputMeasurement {
            items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
            children = Collections.unmodifiableMap(new LinkedHashMap<>(children));
            groups = Map.copyOf(groups);
            discovery = Map.copyOf(discovery);
        }
    }
}
