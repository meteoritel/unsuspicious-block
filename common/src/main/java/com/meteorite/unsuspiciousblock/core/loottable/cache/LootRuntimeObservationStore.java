package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 真实抽取的存档聚合索引，按表入口和工具幸运桶读取。 */
public final class LootRuntimeObservationStore {
    private static final int FORMAT = 1;
    private static final int MAX_BUCKETS = 128;
    private static final int FLUSH_INTERVAL_TICKS = 200;
    private static final int READ_LIMIT = 48 * 1024 * 1024;
    private static final Pattern DIGEST = Pattern.compile("[a-f0-9]{64}");
    private static final Map<MinecraftServer, LootRuntimeObservationStore> WORLDS = new IdentityHashMap<>();

    private final Path path;
    private final Map<Key, Entry> entries = new LinkedHashMap<>(16, 0.75F, true);
    private boolean dirty;
    private int ticks;
    private boolean bucketCapNoticed;

    private LootRuntimeObservationStore(MinecraftServer server) {
        path = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(Constants.MOD_ID)
                .resolve("loot_runtime_observations.dat");
        load();
    }

    /** 启动时恢复观测索引。 */
    public static void start(MinecraftServer server) {
        WORLDS.computeIfAbsent(server, LootRuntimeObservationStore::new);
    }

    /** 释放服务端引用前提交脏数据。 */
    public static void stop(MinecraftServer server) {
        var store = WORLDS.remove(server);
        if (store != null) store.flush();
    }

    /** 沿用笔记存储的服务端 tick 节拍合并写入。 */
    public static void tick(MinecraftServer server) {
        var store = get(server);
        if (++store.ticks >= FLUSH_INTERVAL_TICKS) {
            store.ticks = 0;
            store.flush();
        }
    }

    /** 取得当前世界的观测聚合。 */
    public static LootRuntimeObservationStore get(MinecraftServer server) {
        return WORLDS.computeIfAbsent(server, LootRuntimeObservationStore::new);
    }

    /** 表入口及规范工具组件与幸运桶的稳定摘要。 */
    public record Key(ResourceLocation table, String bucket) {}

    /** 记录一次可比的真实终表抽取，包含空结果。 */
    public boolean record(Key key, String structure, Set<LootResultSignature> hits, Set<String> sources,
                          Set<ResourceLocation> ambiguous) {
        var samples = read(key, structure);
        if (samples == null) {
            samples = new LootObservationSamples();
            entries.put(key, new Entry(structure, samples));
            if (entries.size() > MAX_BUCKETS) {
                var evicted = entries.keySet().iterator().next();
                entries.remove(evicted);
                if (!bucketCapNoticed) {
                    bucketCapNoticed = true;
                    if (Constants.LOOT_TRACE_ENABLED) {
                        Constants.LOG.info("{}Runtime loot observation bucket cap reached: max_buckets={} action=evict_lru evicted_table={} evicted_bucket={}",
                                Constants.LOG_TAG, MAX_BUCKETS, evicted.table(), evicted.bucket());
                    } else {
                        Constants.LOG.debug("{}Runtime loot observation bucket cap reached: max_buckets={} action=evict_lru evicted_table={} evicted_bucket={}",
                                Constants.LOG_TAG, MAX_BUCKETS, evicted.table(), evicted.bucket());
                    }
                }
            }
        }
        boolean recorded = samples.record(hits, sources, ambiguous);
        if (!recorded) {
            if (samples.markMaxDrawsNotice()) {
                if (Constants.LOOT_TRACE_ENABLED) {
                    Constants.LOG.info("{}Runtime loot observation sample cap reached: table={} bucket={} max_draws={}",
                            Constants.LOG_TAG, key.table(), key.bucket(), LootObservationSamples.MAX_DRAWS);
                } else {
                    Constants.LOG.debug("{}Runtime loot observation sample cap reached: table={} bucket={} max_draws={}",
                            Constants.LOG_TAG, key.table(), key.bucket(), LootObservationSamples.MAX_DRAWS);
                }
            }
            return false;
        }
        dirty = true;
        return true;
    }

    /** 仅返回与当前规则指纹相同的存档聚合。 */
    public @Nullable LootObservationSamples read(Key key, String structure) {
        var entry = entries.get(key);
        if (entry == null) return null;
        if (entry.structure().equals(structure)) return entry.samples();
        entries.remove(key);
        invalidate(key.table(), entry.structure(), structure);
        return null;
    }

    /** 目录发布时清理已失效的表入口和规则结构。 */
    public void revalidate(Function<ResourceLocation, @Nullable String> structure) {
        var fingerprints = entries.keySet().stream().map(Key::table).distinct()
                .map(table -> Map.entry(table, Objects.toString(structure.apply(table), "")))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        entries.entrySet().removeIf(entry -> {
            var table = entry.getKey().table();
            String current = fingerprints.get(table);
            if (entry.getValue().structure().equals(current)) return false;
            invalidate(table, entry.getValue().structure(), current);
            return true;
        });
    }

    private void invalidate(ResourceLocation table, String previous, String current) {
        dirty = true;
        Constants.LOG.debug("{}Runtime loot observation invalidated: table={} previous={} current={}",
                Constants.LOG_TAG, table, previous, current);
    }

    private void load() {
        if (Files.notExists(path)) return;
        try {
            var root = NbtIo.readCompressed(path, NbtAccounter.create(READ_LIMIT));
            if (root.getInt("version") != FORMAT) return;
            var values = root.getList("entries", Tag.TAG_COMPOUND);
            for (int index = 0; index < Math.min(values.size(), MAX_BUCKETS); index++) {
                var value = values.getCompound(index);
                var table = ResourceLocation.tryParse(value.getString("table"));
                String bucket = value.getString("bucket");
                String structure = value.getString("structure");
                if (table == null || !DIGEST.matcher(bucket).matches() || !DIGEST.matcher(structure).matches()) continue;
                var samples = LootObservationSamples.load(value.getCompound("samples"));
                if (samples != null) entries.put(new Key(table, bucket), new Entry(structure, samples));
            }
            if (entries.isEmpty()) {
                Constants.LOG.debug("{}Runtime loot observations restored: buckets=0", Constants.LOG_TAG);
            } else {
                Constants.LOG.info("{}Runtime loot observations restored: buckets={}", Constants.LOG_TAG, entries.size());
            }
        } catch (IOException | RuntimeException failure) {
            Constants.LOG.warn("{}Could not restore runtime loot observations from {}", Constants.LOG_TAG, path, failure);
        }
    }

    private void flush() {
        if (!dirty) return;
        var values = new ListTag();
        entries.forEach((key, entry) -> {
            var value = new CompoundTag();
            value.putString("table", key.table().toString());
            value.putString("bucket", key.bucket());
            value.putString("structure", entry.structure());
            value.put("samples", entry.samples().save());
            values.add(value);
        });
        var root = new CompoundTag();
        root.putInt("version", FORMAT);
        root.put("entries", values);
        try {
            LootCacheStorage.writeAtomic(path, root);
            dirty = false;
        } catch (IOException failure) {
            Constants.LOG.warn("{}Could not save runtime loot observations to {}", Constants.LOG_TAG, path, failure);
        }
    }

    private record Entry(String structure, LootObservationSamples samples) {}
}
