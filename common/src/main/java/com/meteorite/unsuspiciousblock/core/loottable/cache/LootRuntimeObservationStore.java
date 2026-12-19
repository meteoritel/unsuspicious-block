package com.meteorite.unsuspiciousblock.core.loottable.cache;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.ArrayList;
import net.minecraft.nbt.StringTag;
import net.minecraft.core.registries.BuiltInRegistries;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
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
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 按真实调用路径和规则代次保存终态存活的类似物品。 */
public final class LootRuntimeObservationStore {
    private static final int FORMAT = 2;
    private static final int MAX_PER_ENTRY = 16_384;
    private static final int MAX_TOTAL = 131_072;
    private static final int FLUSH_INTERVAL_TICKS = 200;
    private static final int READ_LIMIT = 48 * 1024 * 1024;
    private static final Pattern DIGEST = Pattern.compile("[a-f0-9]{64}");
    private static final Map<MinecraftServer, LootRuntimeObservationStore> WORLDS = new IdentityHashMap<>();

    private final Path path;
    private final Map<List<ResourceLocation>, Entry> entries = new LinkedHashMap<>();
    private boolean dirty;
    private int ticks;
    private int total;
    private @Nullable CompletableFuture<Boolean> writing;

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
        if (store != null) {
            store.finishWrite();
            store.flush();
            store.finishWrite();
        }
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

    /** 仅登记新见证。容量保护保留已有条目，个人进度独立记录。 */
    public boolean record(List<ResourceLocation> path, String structure, Set<LootResultSignature> hits) {
        var entry = entries.computeIfAbsent(List.copyOf(path), ignored -> new Entry(structure, new LinkedHashSet<>()));
        int before = entry.signatures().size();
        for (var signature : hits) {
            if (entry.signatures().size() >= MAX_PER_ENTRY || total >= MAX_TOTAL) {
                break;
            }
            if (entry.signatures().add(signature)) {
                total++;
            }
        }
        boolean added = entry.signatures().size() > before;
        dirty |= added;
        return added;
    }

    /** 只为未停用且无法预先得知的运行期发现补齐实机见证；黑盒已命中的目标保持抽样概率。 */
    public SimulationMeasurement apply(List<ResourceLocation> path, SimulationMeasurement base,
                                       Collection<String> disabledMods,
                                       Set<LootResultSignature> knownStaticItems,
                                       Set<String> knownStaticGroups) {
        var entry = entries.get(path);
        if (entry == null) {
            return base;
        }
        var items = new LinkedHashMap<>(base.itemProbabilities());
        var groups = new LinkedHashMap<>(base.groupProbabilities());
        var signatures = new LinkedHashMap<>(base.discoveredSignatures());
        var inline = new LinkedHashMap<>(base.discoveredInlineSources());
        boolean changed = false;
        for (var signature : entry.signatures()) {
            String owner = Objects.requireNonNull(signature.similarInjectionSource());
            if (disabledMods.contains(owner) || knownStaticItems.contains(signature)) {
                continue;
            }
            String key = signature.toStoredKey();
            if (signatures.putIfAbsent(key, signature) == null) {
                changed = true;
            }
            if (!base.discoveredChildSources().containsKey(key)) {
                inline.putIfAbsent(key, List.of(owner));
            }
            var previousItem = items.get(key);
            var updatedItem = fillUnknown(previousItem);
            if (!Objects.equals(previousItem, updatedItem)) {
                items.put(key, updatedItem);
                changed = true;
            }
            if (!knownStaticGroups.contains(owner)) {
                var previousGroup = groups.get(owner);
                var updatedGroup = fillUnknown(previousGroup);
                if (!Objects.equals(previousGroup, updatedGroup)) {
                    groups.put(owner, updatedGroup);
                    changed = true;
                }
            }
        }
        if (!changed) {
            return base;
        }
        return new SimulationMeasurement(items, base.childProbabilities(), groups, signatures,
                base.discoveredDirectly(), base.discoveredChildSources(), inline, base.possibleUnlisted(),
                base.identityProbabilities(), base.callProbabilities(), base.causes(), base.removals(), base.excludedEntries());
    }

    private static Probability.Evidence fillUnknown(@Nullable Probability.Evidence current) {
        return current == null || current.primaryReading() instanceof Probability.Unknown || current.isZeroHit()
                ? Probability.Witness.INSTANCE : current;
    }

    /** 目录发布时按真实入口核对结构，避免跨代次复用旧见证。 */
    public void revalidate(Function<List<ResourceLocation>, @Nullable String> structure) {
        entries.entrySet().removeIf(entry -> {
            String current = Objects.toString(structure.apply(entry.getKey()), "");
            if (entry.getValue().structure().equals(current)) {
                return false;
            }
            total -= entry.getValue().signatures().size();
            invalidate(entry.getKey().getLast(), entry.getValue().structure(), current);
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
            int version = root.getInt("version");
            if (version != 1 && version != FORMAT) {
                throw new IOException("Unsupported loot witness version " + version);
            }
            var values = root.getList("entries", Tag.TAG_COMPOUND);
            for (int index = 0; index < values.size(); index++) {
                restore(values.getCompound(index), version);
            }
            dirty = version != FORMAT;
            if (total > 0) {
                Constants.LOG.info("{}Runtime loot witnesses restored: signatures={}", Constants.LOG_TAG, total);
            }
        } catch (IOException | RuntimeException failure) {
            Constants.LOG.warn("{}Could not restore runtime loot observations from {}", Constants.LOG_TAG, path, failure);
        }
    }

    private void restore(CompoundTag value, int version) {
        String structure = value.getString("structure");
        if (!DIGEST.matcher(structure).matches()) {
            return;
        }
        var route = new ArrayList<ResourceLocation>();
        var keys = new LinkedHashSet<String>();
        if (version == 1) {
            // 已有世界的频率桶只迁移实际确认过的来源签名，空抽与歧义计数没有见证语义。
            route.add(ResourceLocation.tryParse(value.getString("table")));
            var samples = value.getCompound("samples");
            var injections = samples.getCompound("injections");
            for (var key : injections.getAllKeys()) {
                int count = injections.getInt(key);
                if (count > 0 && count <= samples.getInt("draws")) {
                    keys.add(key);
                }
            }
        } else {
            for (var id : value.getList("path", Tag.TAG_STRING)) {
                route.add(ResourceLocation.tryParse(id.getAsString()));
            }
            for (var key : value.getList("signatures", Tag.TAG_STRING)) {
                keys.add(key.getAsString());
            }
        }
        if (route.isEmpty() || route.contains(null)) {
            return;
        }
        var hits = new LinkedHashSet<LootResultSignature>();
        for (var key : keys) {
            var signature = LootResultSignature.fromStoredKey(key);
            if (signature != null && signature.similarInjectionSource() != null
                    && BuiltInRegistries.ITEM.containsKey(signature.itemId())) {
                hits.add(signature);
            }
        }
        if (!hits.isEmpty()) {
            record(route, structure, hits);
        }
    }

    private void flush() {
        if (writing != null && !writing.isDone()) {
            return;
        }
        finishWrite();
        if (!dirty) {
            return;
        }
        var values = new ListTag();
        entries.forEach((route, entry) -> {
            var value = new CompoundTag();
            var ids = new ListTag();
            var signatures = new ListTag();
            route.forEach(id -> ids.add(StringTag.valueOf(id.toString())));
            entry.signatures().forEach(signature -> signatures.add(StringTag.valueOf(signature.toStoredKey())));
            value.put("path", ids);
            value.putString("structure", entry.structure());
            value.put("signatures", signatures);
            values.add(value);
        });
        var root = new CompoundTag();
        root.putInt("version", FORMAT);
        root.put("entries", values);
        dirty = false;
        writing = CompletableFuture.supplyAsync(() -> {
            try {
                LootCacheStorage.writeAtomic(path, root);
                return true;
            } catch (IOException failure) {
                Constants.LOG.warn("{}Could not save runtime loot witnesses to {}", Constants.LOG_TAG, path, failure);
                return false;
            }
        }, Util.ioPool());
    }

    private void finishWrite() {
        if (writing != null) {
            dirty |= !writing.join();
            writing = null;
        }
    }

    private record Entry(String structure, Set<LootResultSignature> signatures) {}
}
