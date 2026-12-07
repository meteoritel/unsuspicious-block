package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** 每个存档共享一个缓存提交索引。各分片区自行定义内容、格式版本和容量。 */
public final class LootCacheStorage {
    private static final String MANIFEST = "manifest.dat";
    private static final int FORMAT = 1;
    private static final int MANIFEST_READ_BYTES = 256 * 1024;
    private static final long MAX_BYTES = 48L * 1024 * 1024;
    private static final int FLUSH_INTERVAL_TICKS = 200;
    private static final int SHARDS_PER_FLUSH = 2;
    private static final int STOP_ATTEMPTS = 2;
    private static final Map<MinecraftServer, LootCacheStorage> WORLDS = new IdentityHashMap<>();
    private static final Comparator<Slot<?>> COLD_FIRST = Comparator
            .comparing((Slot<?> slot) -> slot.preferred).thenComparingLong(slot -> slot.accessedAt);

    private final Path root;
    private final Area<LootObservationShard> l1 = new Area<>(LootObservationShard.FORMAT);
    private final Area<LootMeasurementShard> l2 = new Area<>(LootMeasurementShard.FORMAT);
    private final Map<String, Area<?>> areas = Map.of(l1.format.directory(), l1, l2.format.directory(), l2);
    private final Set<Slot<?>> dirty = new LinkedHashSet<>();
    private final LootObservationData observations = new LootObservationData(this, l1);
    private final LootMeasurementData measurements = new LootMeasurementData(l2);
    private Map<ShardId, Revision> committed = Map.of();
    private long bytes;
    private long generation;
    private int ticks;
    private boolean resetPending;
    private boolean cleanupPending = true;

    private LootCacheStorage(MinecraftServer server) {
        this.root = server.getWorldPath(LevelResource.ROOT)
                .resolve("data").resolve(Constants.MOD_ID).resolve("loot_cache");
        loadManifest();
    }

    /** 只加载提交清单，将分片解压推迟到首次查询。 */
    public static void onServerStarted(MinecraftServer server) {
        WORLDS.computeIfAbsent(server, LootCacheStorage::new);
    }

    /** 用限量提交摊平普通缓存写入。 */
    public static void onServerTick(MinecraftServer server) {
        var storage = get(server);
        if (++storage.ticks >= FLUSH_INTERVAL_TICKS) {
            storage.ticks = 0;
            storage.flush(SHARDS_PER_FLUSH);
        }
    }

    /** 统一提交已接受的分片，再释放本次服务端的存档引用。 */
    public static void onServerStopped(MinecraftServer server) {
        var storage = WORLDS.remove(server);
        if (storage == null) return;
        for (int attempt = 0; attempt < STOP_ATTEMPTS && storage.hasPendingWrites(); attempt++) {
            storage.flush(Integer.MAX_VALUE);
        }
        if (storage.hasPendingWrites()) {
            Constants.LOG.warn("{}Loot cache stopped with {} uncommitted shards (reset pending: {})",
                    Constants.LOG_TAG, storage.dirty.size(), storage.resetPending);
        }
    }

    static LootCacheStorage get(MinecraftServer server) {
        return WORLDS.get(server);
    }

    LootObservationData observations() {
        return observations;
    }

    LootMeasurementData measurements() {
        return measurements;
    }

    long generation() {
        return generation;
    }

    void clear() {
        generation++;
        areas.values().forEach(Area::reset);
        bytes = 0;
        dirty.clear();
        if (Files.notExists(root)) return;
        resetPending = true;
        cleanupPending = true;
        // 先发布空清单，旧分片即使来不及删除也不会再次加载。
        flush(0);
    }

    private void loadManifest() {
        var path = root.resolve(MANIFEST);
        if (Files.notExists(path)) return;
        try {
            var tag = NbtIo.readCompressed(path, NbtAccounter.create(MANIFEST_READ_BYTES));
            if (!tag.contains("format_version", Tag.TAG_INT) || tag.getInt("format_version") != FORMAT) return;
            long ledger = tag.getLong("total_bytes");
            if (!tag.contains("total_bytes", Tag.TAG_LONG) || ledger < 0 || ledger > MAX_BYTES) {
                throw new IOException("Invalid manifest byte ledger");
            }
            long total = 0;
            long recorded = 0;
            var revisions = new HashMap<ShardId, Revision>();
            var areaBytes = new HashMap<Area<?>, Long>();
            for (Tag value : compoundList(tag, "shards")) {
                var entry = (CompoundTag) value;
                long size = entry.getLong("bytes");
                if (!entry.contains("area", Tag.TAG_STRING) || !entry.contains("format_version", Tag.TAG_INT)
                        || !entry.contains("bytes", Tag.TAG_LONG) || size <= 0 || size > ledger - recorded) {
                    throw new IOException("Invalid manifest shard ledger");
                }
                recorded += size;
                var area = areas.get(entry.getString("area"));
                if (area == null || entry.getInt("format_version") != area.format.version()) continue;
                var revision = Revision.read(entry, area);
                var id = new ShardId(area.format.directory(), entry.getInt("bucket"));
                if (revisions.putIfAbsent(id, revision) != null) throw new IOException("Duplicate shard " + id);
                long used = areaBytes.merge(area, revision.bytes(), Long::sum);
                total += revision.bytes();
                if (used > area.format.maxAreaBytes()) {
                    throw new IOException("Loot cache manifest exceeds the byte budget");
                }
            }
            if (recorded != ledger) throw new IOException("Manifest byte ledger does not match");
            for (var entry : revisions.entrySet()) {
                var id = entry.getKey();
                var area = areas.get(id.area());
                area.slots().get(id.bucket()).loadRevision(entry.getValue());
            }
            areaBytes.forEach((area, used) -> area.bytes = used);
            bytes = total;
            committed = revisions;
        } catch (IOException | RuntimeException exception) {
            Constants.LOG.warn("{}Ignoring unreadable loot cache manifest {}", Constants.LOG_TAG, path, exception);
        }
    }

    private boolean hasPendingWrites() {
        return resetPending || !dirty.isEmpty();
    }

    private void flush(int limit) {
        if (!hasPendingWrites()) return;
        // 先发布腾出的配额，避免部分批次的清单因旧分片仍在而超限。
        var batch = dirty.stream().sorted(Comparator.comparing(this::growsOnDisk)).limit(limit).toList();
        var next = resetPending ? new HashMap<ShardId, Revision>() : new HashMap<>(committed);
        var prepared = new ArrayList<Path>();
        try {
            for (Slot<?> slot : batch) {
                if (slot.bytes == 0) {
                    next.remove(slot.id);
                    continue;
                }
                var revision = new Revision(UUID.randomUUID(), slot.bytes, slot.preferred, slot.accessedAt);
                Path path = path(slot.id, revision);
                var tag = slot.encode();
                tag.putUUID("revision", revision.id());
                writeAtomic(path, tag);
                prepared.add(path);
                next.put(slot.id, revision);
            }
            writeAtomic(root.resolve(MANIFEST), manifest(next));
        } catch (IOException exception) {
            Constants.LOG.warn("{}Loot cache commit failed in {}", Constants.LOG_TAG, root, exception);
            prepared.forEach(LootCacheStorage::delete);
            return;
        }

        var previous = committed;
        committed = next;
        resetPending = false;
        batch.forEach(dirty::remove);
        if (cleanupPending) {
            cleanupPending = false;
            removeOrphanedFiles();
        } else {
            for (Slot<?> slot : batch) {
                var revision = previous.get(slot.id);
                if (revision != null) delete(path(slot.id, revision));
            }
        }
    }

    private boolean growsOnDisk(Slot<?> slot) {
        var current = committed.get(slot.id);
        return slot.bytes > (current == null ? 0 : current.bytes());
    }

    private CompoundTag manifest(Map<ShardId, Revision> revisions) {
        var shards = new ListTag();
        long total = 0;
        for (var entry : revisions.entrySet()) {
            var id = entry.getKey();
            var revision = entry.getValue();
            var tag = new CompoundTag();
            tag.putString("area", id.area());
            tag.putInt("bucket", id.bucket());
            tag.putInt("format_version", areas.get(id.area()).format.version());
            tag.putUUID("revision", revision.id());
            tag.putLong("bytes", revision.bytes());
            tag.putBoolean("baseline", revision.baseline());
            tag.putLong("accessed_at", revision.accessedAt());
            shards.add(tag);
            total += revision.bytes();
        }
        var tag = new CompoundTag();
        tag.putInt("format_version", FORMAT);
        tag.putLong("total_bytes", total);
        tag.put("shards", shards);
        return tag;
    }

    private void removeOrphanedFiles() {
        var retained = new HashSet<Path>();
        retained.add(root.resolve(MANIFEST));
        committed.forEach((id, revision) -> retained.add(path(id, revision)));
        try (var files = Files.walk(root)) {
            files.filter(Files::isRegularFile).filter(file -> !retained.contains(file))
                    .forEach(LootCacheStorage::delete);
        } catch (IOException | UncheckedIOException exception) {
            Constants.LOG.warn("{}Could not clean loot cache revisions in {}", Constants.LOG_TAG, root, exception);
        }
    }

    private Path path(ShardId id, Revision revision) {
        return root.resolve(id.area()).resolve(id.bucket() + "-" + revision.id() + ".dat");
    }

    private static void writeAtomic(Path target, CompoundTag tag) throws IOException {
        Files.createDirectories(target.getParent());
        var temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            NbtIo.writeCompressed(tag, temporary);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            delete(temporary);
        }
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            Constants.LOG.warn("{}Could not remove loot cache file {}", Constants.LOG_TAG, path, exception);
        }
    }

    static ListTag compoundList(CompoundTag tag, String key) throws IOException {
        if (tag.get(key) instanceof ListTag list && (list.isEmpty() || list.getElementType() == Tag.TAG_COMPOUND)) {
            return list;
        }
        throw new IOException("Invalid cache list " + key);
    }

    record ShardFormat<S>(String directory, int version, int buckets, long maxShardBytes, long maxAreaBytes,
                          S empty, Decoder<S> decoder, Function<S, CompoundTag> encoder) {}

    @FunctionalInterface
    interface Decoder<S> {
        Content<S> decode(CompoundTag tag, int bucket) throws IOException;
    }

    record Content<S>(S value, long bytes, boolean baseline) {}

    final class Area<S> {
        private final ShardFormat<S> format;
        private List<Slot<S>> slots;
        private long bytes;

        private Area(ShardFormat<S> format) {
            this.format = format;
            reset();
        }

        List<Slot<S>> slots() {
            return slots;
        }

        private void reset() {
            var fresh = new ArrayList<Slot<S>>(format.buckets());
            for (int bucket = 0; bucket < format.buckets(); bucket++) fresh.add(new Slot<>(this, bucket));
            slots = List.copyOf(fresh);
            bytes = 0;
        }

        void trim() {
            while (bytes > format.maxAreaBytes()) {
                slots.stream().filter(slot -> slot.bytes > 0).min(COLD_FIRST).orElseThrow().discard();
            }
            while (LootCacheStorage.this.bytes > MAX_BYTES) {
                areas.values().stream().flatMap(area -> area.slots().stream()).filter(slot -> slot.bytes > 0)
                        .min(COLD_FIRST).orElseThrow().discard();
            }
        }
    }

    final class Slot<S> {
        private final Area<S> area;
        private final ShardId id;
        private volatile @Nullable S value;
        private @Nullable Revision revision;
        private volatile long accessedAt;
        private boolean preferred;
        private long bytes;

        private Slot(Area<S> area, int bucket) {
            this.area = area;
            this.id = new ShardId(area.format.directory(), bucket);
        }

        private void loadRevision(Revision revision) {
            this.revision = revision;
            this.bytes = revision.bytes();
            this.preferred = revision.baseline();
            this.accessedAt = revision.accessedAt();
        }

        S read() {
            var loaded = value;
            return loaded != null ? loaded : load();
        }

        private synchronized S load() {
            if (value != null) return value;
            var source = revision;
            value = source == null ? area.format.empty() : decode(source);
            return value;
        }

        private S decode(Revision source) {
            var path = path(id, source);
            try {
                var tag = NbtIo.readCompressed(path, NbtAccounter.create(area.format.maxShardBytes() * 2));
                if (!tag.contains("format_version", Tag.TAG_INT) || tag.getInt("format_version") != area.format.version()
                        || !tag.hasUUID("revision") || !tag.getUUID("revision").equals(source.id())
                        || !tag.contains("bucket", Tag.TAG_INT) || tag.getInt("bucket") != id.bucket()) {
                    throw new IOException("Invalid shard header");
                }
                var decoded = area.format.decoder().decode(tag, id.bucket());
                if (decoded.bytes() != source.bytes()) throw new IOException("Shard byte ledger does not match");
                return decoded.value();
            } catch (IOException | RuntimeException exception) {
                Constants.LOG.warn("{}Ignoring unreadable loot cache shard {}", Constants.LOG_TAG, path, exception);
                return area.format.empty();
            }
        }

        void touch(long time) {
            accessedAt = time;
        }

        void preferBaseline() {
            preferred = true;
        }

        synchronized void replace(Content<S> content) {
            long delta = content.bytes() - bytes;
            area.bytes += delta;
            LootCacheStorage.this.bytes += delta;
            bytes = content.bytes();
            preferred = content.baseline();
            value = content.value();
            dirty.add(this);
        }

        private void discard() {
            replace(new Content<>(area.format.empty(), 0, false));
        }

        private CompoundTag encode() {
            var tag = area.format.encoder().apply(value);
            tag.putInt("format_version", area.format.version());
            tag.putInt("bucket", id.bucket());
            return tag;
        }
    }

    private record ShardId(String area, int bucket) {}

    private record Revision(UUID id, long bytes, boolean baseline, long accessedAt) {
        private static Revision read(CompoundTag entry, Area<?> area) throws IOException {
            int bucket = entry.getInt("bucket");
            long bytes = entry.getLong("bytes");
            long accessedAt = entry.getLong("accessed_at");
            if (!entry.contains("bucket", Tag.TAG_INT) || bucket < 0 || bucket >= area.format.buckets()
                    || !entry.hasUUID("revision") || bytes > area.format.maxShardBytes()
                    || !entry.contains("baseline", Tag.TAG_BYTE) || !entry.contains("accessed_at", Tag.TAG_LONG)
                    || accessedAt < 0) {
                throw new IOException("Invalid manifest shard metadata");
            }
            return new Revision(entry.getUUID("revision"), bytes, entry.getBoolean("baseline"), accessedAt);
        }
    }
}
