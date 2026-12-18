package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 由服务端线程读写的存档派生缓存，按固定桶独立加载和原子提交。 */
public final class LootCacheStorage {
    private static final int FLUSH_INTERVAL_TICKS = 100;
    private static final int BUCKETS_PER_FLUSH = 4;
    private static final int STOP_ATTEMPTS = 2;
    private static final List<String> LEGACY_ARTIFACTS = List.of("l1", "l2", "manifest.dat");
    private static final Map<MinecraftServer, LootCacheStorage> WORLDS = new IdentityHashMap<>();

    private final Path root;
    private final Set<Slot<?>> dirty = new LinkedHashSet<>();
    private final Area<LootMeasurementShard> measurementBuckets = new Area<>(LootMeasurementShard.FORMAT);
    private final LootMeasurementData measurements = new LootMeasurementData(this, measurementBuckets);
    private final Area<BlackboxLootData.Bucket> blackboxBuckets = new Area<>(BlackboxLootData.FORMAT);
    private final BlackboxLootData blackbox = new BlackboxLootData(blackboxBuckets);
    private final Area<List<DiscoveredLootEdges.Edge>> discovered = new Area<>(DiscoveredLootEdges.FORMAT);
    private long generation;
    private int ticks;

    private LootCacheStorage(MinecraftServer server) {
        root = server.getWorldPath(LevelResource.ROOT)
                .resolve("data").resolve(Constants.MOD_ID).resolve("loot_cache");
        cleanLegacyArtifacts();
    }

    private void cleanLegacyArtifacts() {
        if (Files.notExists(root)) {
            return;
        }
        for (String name : LEGACY_ARTIFACTS) {
            Path legacy = root.resolve(name);
            if (Files.notExists(legacy)) {
                continue;
            }
            try (var paths = Files.walk(legacy)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            } catch (IOException | UncheckedIOException exception) {
                Constants.LOG.warn("{}Could not remove legacy loot cache artifact {}", Constants.LOG_TAG, legacy, exception);
            }
        }
    }

    /** 注册存档缓存，桶内容按需读取。 */
    public static void onServerStarted(MinecraftServer server) {
        WORLDS.computeIfAbsent(server, LootCacheStorage::new);
    }

    /** 分批刷盘，摊平普通缓存写入。 */
    public static void onServerTick(MinecraftServer server) {
        var storage = get(server);
        if (++storage.ticks >= FLUSH_INTERVAL_TICKS) {
            storage.ticks = 0;
            storage.flush(BUCKETS_PER_FLUSH);
        }
    }

    /** 刷新剩余的桶并释放存档引用。 */
    public static void onServerStopped(MinecraftServer server) {
        var storage = WORLDS.remove(server);
        if (storage == null) {
            return;
        }
        for (int attempt = 0; attempt < STOP_ATTEMPTS && !storage.dirty.isEmpty(); attempt++) {
            storage.flush(Integer.MAX_VALUE);
        }
        if (!storage.dirty.isEmpty()) {
            Constants.LOG.warn("{}Loot cache stopped with {} uncommitted buckets", Constants.LOG_TAG, storage.dirty.size());
        }
    }

    /** 显式重建时重置整个派生目录，存档中的实机观测由独立文件管理。 */
    public static void clear(MinecraftServer server) {
        var storage = get(server);
        storage.generation++;
        storage.dirty.clear();
        storage.measurementBuckets.clear();
        storage.blackboxBuckets.clear();
        storage.discovered.clear();
        if (Files.notExists(storage.root)) {
            storage.dirty.clear();
            return;
        }
        try (var paths = Files.walk(storage.root)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
            storage.dirty.clear();
        } catch (IOException | UncheckedIOException exception) {
            Constants.LOG.warn("{}Could not clear loot cache directory {}", Constants.LOG_TAG, storage.root, exception);
            storage.flush(Integer.MAX_VALUE);
        }
    }

    static LootCacheStorage get(MinecraftServer server) {
        return WORLDS.get(server);
    }

    LootMeasurementData measurements() {
        return measurements;
    }

    Area<List<DiscoveredLootEdges.Edge>> discovered() {
        return discovered;
    }

    BlackboxLootData blackbox() {
        return blackbox;
    }

    long generation() {
        return generation;
    }

    private void flush(int limit) {
        for (var slot : dirty.stream().limit(limit).toList()) {
            slot.flushPending();
        }
    }

    static void writeAtomic(Path target, CompoundTag tag) throws IOException {
        Files.createDirectories(target.getParent());
        var temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            NbtIo.writeCompressed(tag, temporary);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static ListTag compoundList(CompoundTag tag, String key) throws IOException {
        if (tag.get(key) instanceof ListTag list && (list.isEmpty() || list.getElementType() == Tag.TAG_COMPOUND)) {
            return list;
        }
        throw new IOException("Invalid cache list " + key);
    }

    static int bucket(String table, int buckets) {
        int hash = table.hashCode();
        return Math.floorMod(hash ^ (hash >>> Short.SIZE), buckets);
    }

    record ShardFormat<S>(String directory, int version, int buckets, long maxShardBytes,
                          S empty, Decoder<S> decoder, Function<S, CompoundTag> encoder) {}

    @FunctionalInterface
    interface Decoder<S> {
        S decode(CompoundTag tag, int bucket) throws IOException;
    }

    final class Area<S> {
        private final List<Slot<S>> slots;

        private Area(ShardFormat<S> format) {
            var fresh = new ArrayList<Slot<S>>(format.buckets());
            for (int bucket = 0; bucket < format.buckets(); bucket++) {
                fresh.add(new Slot<>(format, bucket));
            }
            slots = List.copyOf(fresh);
        }

        List<Slot<S>> slots() {
            return slots;
        }

        private void clear() {
            for (var slot : slots) {
                slot.replace(slot.format.empty());
            }
        }
    }

    final class Slot<S> {
        private final ShardFormat<S> format;
        private final int bucket;
        private S value;

        private Slot(ShardFormat<S> format, int bucket) {
            this.format = format;
            this.bucket = bucket;
        }

        private Path path() {
            return root.resolve(format.directory()).resolve("bucket-" + bucket + ".dat");
        }

        S read() {
            if (value != null) {
                return value;
            }
            var source = path();
            if (Files.notExists(source)) {
                value = format.empty();
                return value;
            }
            try {
                var tag = NbtIo.readCompressed(source, NbtAccounter.create(format.maxShardBytes() * 2));
                if (tag.contains("format_version", Tag.TAG_INT) && tag.getInt("format_version") != format.version()) {
                    replace(format.empty());
                    return value;
                }
                if (!tag.contains("format_version", Tag.TAG_INT) || !tag.contains("bucket", Tag.TAG_INT)
                        || tag.getInt("bucket") != bucket) {
                    throw new IOException("Invalid bucket header");
                }
                value = format.decoder().decode(tag, bucket);
            } catch (IOException | RuntimeException exception) {
                Constants.LOG.warn("{}Ignoring unreadable loot cache bucket {}", Constants.LOG_TAG, source, exception);
                replace(format.empty());
            }
            return value;
        }

        void replace(S content) {
            value = content;
            dirty.add(this);
        }

        void flushPending() {
            if (!dirty.remove(this)) {
                return;
            }
            try {
                flush();
            } catch (IOException exception) {
                dirty.add(this);
                Constants.LOG.warn("{}Could not write loot cache bucket {}", Constants.LOG_TAG, path(), exception);
            }
        }

        private void flush() throws IOException {
            var target = path();
            if (value == format.empty()) {
                Files.deleteIfExists(target);
                return;
            }
            var tag = format.encoder().apply(value);
            tag.putInt("format_version", format.version());
            tag.putInt("bucket", bucket);
            writeAtomic(target, tag);
        }
    }
}
