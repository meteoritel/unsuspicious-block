package com.meteorite.unsuspiciousblock.core.world;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.mojang.logging.LogUtils;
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
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 战利品表逐输入求值证据与表级目录发现的可重建缓存。 */
public final class LootProbabilityData extends SavedData {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String FILE_NAME = "unsuspiciousblock_loot_probability";
    private static final int FORMAT_VERSION = 7;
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
    private static final String TAG_INPUTS = "inputs";
    private static final String TAG_INPUT_KEY = "input_key";
    private static final String TAG_ITEMS = "items";
    private static final String TAG_CHILDREN = "children";
    private static final String TAG_POSSIBLE_UNLISTED = "possible_unlisted";
    private static final String STATE_UNKNOWN = "unknown";
    private static final String STATE_SAMPLED = "sampled";
    private static final String STATE_EXACT = "exact";
    private static final String STATE_INTERVAL = "interval";
    private static final String TAG_HITS = "hits";
    private static final String TAG_DRAWS = "draws";
    private static final String TAG_REASON = "reason";
    private static final String TAG_STATE = "state";
    private static final String TAG_LOWER = "lower";
    private static final String TAG_UPPER = "upper";

    private static final SavedData.Factory<LootProbabilityData> FACTORY = new SavedData.Factory<>(
            LootProbabilityData::new,
            LootProbabilityData::load,
            DataFixTypes.LEVEL
    );

    // tableId -> 该表的哈希、发现记录与按输入索引的测量值
    private final Map<ResourceLocation, TableProbabilityEntry> entries = new LinkedHashMap<>();

    public static LootProbabilityData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, FILE_NAME);
    }

    private LootProbabilityData() {
    }

    // ==================== 读取 ====================

    private static LootProbabilityData load(CompoundTag tag, HolderLookup.Provider registries) {
        LootProbabilityData data = new LootProbabilityData();
        if (!tag.contains(TAG_FORMAT_VERSION, Tag.TAG_INT)) {
            LOGGER.info("概率缓存缺少 format_version（旧格式），本轮按缓存未命中重建");
            return data;
        }
        int version = tag.getInt(TAG_FORMAT_VERSION);
        if (version != FORMAT_VERSION) {
            LOGGER.info("概率缓存格式版本 {} 与当前 {} 不符，本轮按缓存未命中重建", version, FORMAT_VERSION);
            return data;
        }

        ListTag entriesTag = tag.getList(TAG_ENTRIES, Tag.TAG_COMPOUND);
        int skipped = 0;
        for (int i = 0; i < entriesTag.size(); i++) {
            CompoundTag entryTag = entriesTag.getCompound(i);
            ResourceLocation tableId = ResourceLocation.tryParse(entryTag.getString(TAG_TABLE_ID));
            if (tableId == null) {
                skipped++;
                continue;
            }
            Map<String, DiscoveryRecord> discovery = readDiscovery(entryTag);
            Map<String, InputMeasurement> inputs = readInputs(entryTag);
            if (discovery == null || inputs == null) {
                // 单表条目不完整：整表按缓存未命中跳过，其它表照常恢复
                skipped++;
                continue;
            }
            data.entries.put(tableId, new TableProbabilityEntry(entryTag.getString(TAG_HASH),
                    discovery, inputs));
        }
        if (skipped > 0) {
            LOGGER.info("概率缓存有 {} 个表条目不完整，已按缓存未命中跳过", skipped);
        }
        LOGGER.debug("从存档加载了 {} 个战利品概率表数据", data.entries.size());
        return data;
    }

    // 任一条目无法解析时返回 null 表示该表整体不可用
    @Nullable
    private static Map<String, DiscoveryRecord> readDiscovery(CompoundTag entryTag) {
        if (!entryTag.contains(TAG_DISCOVERY, Tag.TAG_COMPOUND)) {
            return null;
        }
        ListTag itemsTag = entryTag.getCompound(TAG_DISCOVERY).getList(TAG_DISCOVERY_ITEMS, Tag.TAG_COMPOUND);
        Map<String, DiscoveryRecord> discovery = new LinkedHashMap<>();
        for (int i = 0; i < itemsTag.size(); i++) {
            CompoundTag itemTag = itemsTag.getCompound(i);
            String key = itemTag.getString(TAG_KEY);
            if (key.isEmpty()) {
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
            discovery.put(key, new DiscoveryRecord(itemTag.getBoolean(TAG_HAS_DIRECT_SOURCE), sources));
        }
        return discovery;
    }

    @Nullable
    private static Map<String, InputMeasurement> readInputs(CompoundTag entryTag) {
        ListTag inputsTag = entryTag.getList(TAG_INPUTS, Tag.TAG_COMPOUND);
        Map<String, InputMeasurement> inputs = new LinkedHashMap<>();
        for (int i = 0; i < inputsTag.size(); i++) {
            CompoundTag inputTag = inputsTag.getCompound(i);
            String inputKey = inputTag.getString(TAG_INPUT_KEY);
            if (inputKey.isEmpty()) {
                return null;
            }
            Map<String, Evidence> items = readValueMap(inputTag.getList(TAG_ITEMS, Tag.TAG_COMPOUND));
            if (items == null) {
                return null;
            }
            Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
            ListTag childrenTag = inputTag.getList(TAG_CHILDREN, Tag.TAG_COMPOUND);
            for (int k = 0; k < childrenTag.size(); k++) {
                CompoundTag childTag = childrenTag.getCompound(k);
                ResourceLocation childId = ResourceLocation.tryParse(childTag.getString(TAG_TABLE_ID));
                Evidence value = readEvidence(childTag);
                if (childId == null || value == null) {
                    return null;
                }
                children.put(childId, value);
            }
            inputs.put(inputKey, new InputMeasurement(items, children, inputTag.getBoolean(TAG_POSSIBLE_UNLISTED)));
        }
        return inputs;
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
                case STATE_SAMPLED -> value.contains(TAG_HITS, Tag.TAG_INT) && value.contains(TAG_DRAWS, Tag.TAG_INT)
                        ? new Probability.Sampled(value.getInt(TAG_HITS), value.getInt(TAG_DRAWS)) : null;
                default -> null;
            };
        } catch (IllegalArgumentException exception) {
            // 数值越界/非有限：视为该表缓存未命中，而不是把非法值交给下游
            LOGGER.debug("概率缓存中的数值非法（{}），按缓存未命中处理", exception.getMessage());
            return null;
        }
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
                entryTag.put(TAG_DISCOVERY, writeDiscovery(entry.getValue().discovery()));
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
            inputTag.put(TAG_ITEMS, writeItems(measurement.items()));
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
            case Probability.Sampled sampled -> {
                tag.putString(TAG_STATE, STATE_SAMPLED);
                tag.putInt(TAG_HITS, sampled.hits());
                tag.putInt(TAG_DRAWS, sampled.draws());
            }
        }
        return tag;
    }

    // ==================== 访问接口 ====================

    // 判断某个表的 hash 是否变化，需要重新模拟
    public synchronized boolean needsResimulation(ResourceLocation tableId, String currentHash) {
        TableProbabilityEntry entry = entries.get(tableId);
        if (entry == null) return true;
        return !entry.hash().equals(currentHash);
    }

    /** 表级发现记录（表哈希变化时为空——旧记录属于旧内容，不能混用）。 */
    public synchronized Map<String, DiscoveryRecord> getDiscovery(ResourceLocation tableId) {
        TableProbabilityEntry entry = entries.get(tableId);
        return entry == null ? Map.of() : Collections.unmodifiableMap(entry.discovery());
    }

    /**
     * 取某个输入的测量值；未缓存时返回 {@code null}。
     * <p>
     * 命中会把该条目移动到 LRU 的最近端（{@link LinkedHashMap} 的访问顺序），
     * 从而在下次淘汰时保护刚被用过的参数组合。
     */
    @Nullable
    public synchronized InputMeasurement getMeasurement(ResourceLocation tableId, String inputKey) {
        TableProbabilityEntry entry = entries.get(tableId);
        if (entry == null) {
            return null;
        }
        return entry.inputs().get(inputKey);
    }

    public synchronized boolean hasMeasurement(ResourceLocation tableId, String inputKey) {
        TableProbabilityEntry entry = entries.get(tableId);
        return entry != null && entry.inputs().containsKey(inputKey);
    }

    /** 返回该表当前全部已缓存输入的只读快照（供同参数跨条件集合派生区间）。 */
    public synchronized Map<String, InputMeasurement> getMeasurements(ResourceLocation tableId) {
        TableProbabilityEntry entry = entries.get(tableId);
        return entry == null ? Map.of() : Map.copyOf(entry.inputs());
    }

    /**
     * 写入一次模拟的结果：表哈希、表级发现记录与该输入的测量值。
     * <p>
     * 发现记录按"只增不减"合并：同一次模拟只会发现新的动态签名，旧记录在哈希未变时依然有效，
     * 且它不受 LRU 淘汰影响（见类注释）。
     */
    public synchronized void putMeasurement(ResourceLocation tableId, String hash, String inputKey,
                                            InputMeasurement measurement,
                                            Map<String, DiscoveryRecord> discoveredNow) {
        TableProbabilityEntry existing = entries.get(tableId);
        boolean sameContent = existing != null && existing.hash().equals(hash);
        Map<String, DiscoveryRecord> discovery = new LinkedHashMap<>();
        if (sameContent) {
            discovery.putAll(existing.discovery());
        }
        discovery.putAll(discoveredNow);

        Map<String, InputMeasurement> inputs = new LinkedHashMap<>();
        if (sameContent) {
            inputs.putAll(existing.inputs());
        }
        inputs.put(inputKey, measurement);
        while (inputs.size() > MAX_PARAMETER_COMBINATIONS) {
            inputs.remove(inputs.keySet().iterator().next());
        }

        entries.put(tableId, new TableProbabilityEntry(hash, discovery, inputs));
        setDirty();
    }

    // 清空全部概率缓存（强制下次加载时重新模拟所有表）
    public synchronized void clear() {
        entries.clear();
        setDirty();
    }

    /** 单个战利品表的概率数据条目：哈希 + 表级发现记录 + 按输入索引的测量值。 */
    public record TableProbabilityEntry(String hash, Map<String, DiscoveryRecord> discovery,
                                        Map<String, InputMeasurement> inputs) {
        public TableProbabilityEntry {
            // 访问顺序 = LRU 顺序（最旧在前）：getMeasurement 的命中会把条目移到最近端
            Map<String, InputMeasurement> ordered = new LinkedHashMap<>(16, 0.75F, true);
            ordered.putAll(inputs);
            inputs = ordered;
            discovery = Collections.unmodifiableMap(new LinkedHashMap<>(discovery));
        }
    }

    /**
     * 动态条目的发现事实——没有静态获取路径的条目靠它在下一次启动后仍然留在网格里。
     * 挂表级、LRU 不淘汰（决策 37）。
     */
    public record DiscoveryRecord(boolean hasDirectSource, List<ResourceLocation> sourceChildTables) {
        public DiscoveryRecord {
            sourceChildTables = List.copyOf(sourceChildTables);
        }
    }

    /** 一个已完成输入的证据，按物品签名和直接子表索引。 */
    public record InputMeasurement(Map<String, Evidence> items, Map<ResourceLocation, Evidence> children,
                                   boolean possibleUnlisted) {
        public InputMeasurement {
            items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
            children = Collections.unmodifiableMap(new LinkedHashMap<>(children));
        }
    }
}
