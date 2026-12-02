package com.meteorite.unsuspiciousblock.core.world;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.migration.JournalDataVersion;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalLogState;
import com.meteorite.unsuspiciousblock.core.persistence.migration.StorageMigration;
import com.meteorite.unsuspiciousblock.core.persistence.migration.StorageMigration.Pending;
import com.meteorite.unsuspiciousblock.core.persistence.migration.StorageMigration.RecoveryPolicy;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 考古日志分片存储，以每位玩家的提交索引发布完整批次。
 * 所有状态访问和写盘调度都在服务端主线程执行，普通变更延迟合并写入，删除操作立即落盘。
 */
public final class JournalLogStorage {
    private static final int FLUSH_INTERVAL_TICKS = 200;
    private static final int STOP_FLUSH_ATTEMPTS = 2;
    private static final int MAX_SHARDS_PER_FLUSH = 4;
    private static final long MAX_MANIFEST_NBT_BYTES = (long) 1024 * 1024;
    private static final long MAX_INDEX_NBT_BYTES = 8L * 1024 * 1024;
    private static final long MAX_TABLE_NBT_BYTES = 64L * 1024 * 1024;
    private static final String MANIFEST_FILE = "storage.dat";
    private static final String INDEX_FILE = "index.dat";
    private static final String COMMITTED_INDEX_FILE = "committed.dat";
    private static final String PLAYERS_DIR = "players";
    private static final String TABLES_DIR = "tables";
    private static final String REVISIONS_DIR = "revisions";
    private static final String MIGRATION_DIR = "migration";
    private static final String LEGACY_FILE = "unsuspiciousblock_journal_logs.dat";

    private static final String TAG_MIGRATION_COMPLETE = "migration_complete";
    private static final String TAG_COMMITTED_STORAGE_VERSION = "committed_storage_version";
    private static final String TAG_PENDING_FROM_VERSION = "pending_from_version";
    private static final String TAG_PENDING_TO_VERSION = "pending_to_version";
    private static final String TAG_MIGRATED_PLAYERS = "migrated_players";
    private static final String TAG_MIGRATED_TABLES = "migrated_tables";
    private static final String TAG_MIGRATED_ENTRIES = "migrated_entries";
    private static final String TAG_PLAYER_UUID = "player_uuid";
    private static final String TAG_TABLE_ID = "table_id";
    private static final String TAG_HISTORY = "history";
    private static final String TAG_TABLES = "tables";
    private static final String TAG_FILE = "file";

    @Nullable
    private static JournalLogStorage active;

    private final MinecraftServer server;
    private final Path root;
    private final Map<UUID, PlayerLog> loadedPlayers = new HashMap<>();
    private final Map<UUID, Set<ResourceLocation>> dirtyTables = new LinkedHashMap<>();
    private final Set<UUID> dirtyIndexes = new LinkedHashSet<>();
    private final Set<UUID> pendingUnloads = new HashSet<>();
    private int tickCounter;

    private JournalLogStorage(MinecraftServer server) {
        this.server = server;
        this.root = server.getWorldPath(LevelResource.ROOT)
                .resolve("data")
                .resolve(Constants.MOD_ID)
                .resolve("journal_logs")
                .toAbsolutePath()
                .normalize();
    }

    // 启动存储并在需要时执行旧单文件迁移
    public static synchronized void start(MinecraftServer server) {
        if (active != null && active.server == server) {
            return;
        }
        if (active != null) {
            active.flushAll();
        }
        JournalLogStorage storage = new JournalLogStorage(server);
        storage.initialize();
        active = storage;
    }

    // 停服前同步刷新，避免 dirty 分片丢失
    public static synchronized void stop(MinecraftServer server) {
        if (active == null || active.server != server) {
            return;
        }
        active.flushAll();
        active.loadedPlayers.clear();
        active.dirtyTables.clear();
        active.dirtyIndexes.clear();
        active.pendingUnloads.clear();
        active = null;
    }

    // 服务端 tick 驱动少量分片落盘，摊平压缩与 IO 开销
    public static void tick(MinecraftServer server) {
        JournalLogStorage storage = require(server);
        storage.tickCounter++;
        if (storage.tickCounter >= FLUSH_INTERVAL_TICKS) {
            storage.tickCounter = 0;
            storage.flushSome(MAX_SHARDS_PER_FLUSH);
        }
    }

    // 加载玩家的全部表分片；同一会话内复用状态引用
    public static ArchaeologyJournalLogState getPlayerState(MinecraftServer server, UUID playerId) {
        JournalLogStorage storage = require(server);
        storage.pendingUnloads.remove(playerId);
        return storage.loadedPlayers.computeIfAbsent(playerId, storage::loadPlayer).state();
    }

    // 玩家退出时刷新其全部 dirty 分片；失败则保留缓存并交给后续 tick 重试
    public static synchronized void unloadPlayer(MinecraftServer server, UUID playerId) {
        if (active == null || active.server != server) {
            return;
        }
        active.flushAndUnloadPlayer(playerId);
    }

    // 标记单张表为 dirty，稍后合并写入
    public static void markTableDirty(MinecraftServer server, UUID playerId, ResourceLocation tableId) {
        JournalLogStorage storage = require(server);
        storage.requeueDirty(playerId, tableId);
    }

    // 立即入口与 tick 共用同一提交过程，失败修复完全归存储调度。
    public static boolean persistTablesNow(MinecraftServer server, UUID playerId,
                                           Iterable<ResourceLocation> tableIds) {
        return commitTablesNow(server, playerId, tableIds).successful();
    }

    /** 同步提交指定表及玩家索引；失败分片和索引状态分别返回，整个范围排队修复。 */
    public static CommitResult commitTablesNow(MinecraftServer server, UUID playerId,
                                               Iterable<ResourceLocation> tableIds) {
        Set<ResourceLocation> tables = new LinkedHashSet<>();
        tableIds.forEach(tables::add);
        return require(server).commitBatch(Map.of(playerId, tables)).get(playerId);
    }

    /** 单玩家批次结果；indexCommitted 为 false 时整个批次仍留在修复队列。 */
    public record CommitResult(Set<ResourceLocation> failedTables, boolean indexCommitted) {
        public CommitResult {
            failedTables = Set.copyOf(failedTables);
        }

        public boolean successful() {
            return failedTables.isEmpty() && indexCommitted;
        }
    }

    private static synchronized JournalLogStorage require(MinecraftServer server) {
        if (active == null || active.server != server) {
            start(server);
        }
        return active;
    }

    private void initialize() {
        try {
            Files.createDirectories(this.root);
            migrateStorage(loadStorageManifest());
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to initialize archaeology log shard storage", exception);
        }
    }

    private StorageManifest loadStorageManifest() throws IOException {
        Path manifestFile = this.root.resolve(MANIFEST_FILE);
        if (!Files.exists(manifestFile)) {
            return StorageManifest.initial();
        }
        CompoundTag manifestTag;
        try {
            manifestTag = readCompressed(manifestFile, MAX_MANIFEST_NBT_BYTES);
        } catch (IOException | RuntimeException exception) {
            Constants.LOG.warn(Constants.LOG_TAG + "Corrupt archaeology log storage manifest; rebuilding from known sources: {}", manifestFile, exception);
            return StorageManifest.initial();
        }
        return parseStorageManifest(manifestTag);
    }

    private StorageManifest parseStorageManifest(CompoundTag tag) {
        if (tag.contains(TAG_COMMITTED_STORAGE_VERSION, Tag.TAG_INT)) {
            int committedVersion = tag.getInt(TAG_COMMITTED_STORAGE_VERSION);
            boolean hasPendingFrom = tag.contains(TAG_PENDING_FROM_VERSION, Tag.TAG_INT);
            boolean hasPendingTo = tag.contains(TAG_PENDING_TO_VERSION, Tag.TAG_INT);
            if (hasPendingFrom != hasPendingTo) {
                throw new IllegalStateException("The pending migration in the archaeology log storage manifest is incomplete");
            }
            Pending pending = hasPendingFrom
                    ? new Pending(tag.getInt(TAG_PENDING_FROM_VERSION), tag.getInt(TAG_PENDING_TO_VERSION))
                    : null;
            return new StorageManifest(committedVersion, pending, readMigrationResult(tag), false);
        }

        int legacyVersion = JournalDataVersion.readStorageVersion(tag);
        if (tag.getBoolean(TAG_MIGRATION_COMPLETE)) {
            return new StorageManifest(legacyVersion, null, readMigrationResult(tag), true);
        }
        if (legacyVersion == JournalDataVersion.STORAGE_VERSION_SHARDED) {
            Constants.LOG.warn(Constants.LOG_TAG + "Found an unfinished legacy v1 -> v2 migration; replaying the migration from source data");
            return new StorageManifest(
                    JournalDataVersion.STORAGE_VERSION_SINGLE_FILE,
                    new Pending(
                            JournalDataVersion.STORAGE_VERSION_SINGLE_FILE,
                            JournalDataVersion.STORAGE_VERSION_SHARDED),
                    MigrationResult.EMPTY,
                    true);
        }
        throw new IllegalStateException("Could not determine the committed storage version of the legacy manifest: " + legacyVersion);
    }

    private void migrateStorage(StorageManifest manifest) throws IOException {
        StorageMigration<MigrationResult> migration = new StorageMigration<>(
                JournalDataVersion.STORAGE_LAYOUT,
                List.of(new StorageMigration.Step<>(
                        JournalDataVersion.STORAGE_VERSION_SINGLE_FILE,
                        JournalDataVersion.STORAGE_VERSION_SHARDED,
                        RecoveryPolicy.RESTART_FROM_SOURCE,
                        this::copyStorageV1ToV2,
                        this::archiveStorageV1AfterV2Commit),
                        new StorageMigration.Step<>(
                                JournalDataVersion.STORAGE_VERSION_SHARDED,
                                JournalDataVersion.STORAGE_VERSION_COMMITTED_INDEX,
                                RecoveryPolicy.RESTART_FROM_SOURCE,
                                () -> loadStorageManifest().lastResult(),
                                () -> {})));
        StorageMigration.State<MigrationResult> migrated = migration.migrate(
                new StorageMigration.State<>(manifest.committedVersion(), manifest.pending(), manifest.lastResult()),
                new StorageMigration.Checkpoint<>() {
                    @Override
                    public void writePending(Pending pending) throws IOException {
                        writePendingManifest(pending.fromVersion(), pending);
                    }

                    @Override
                    public void writeCommitted(int version, MigrationResult result) throws IOException {
                        writeCommittedManifest(version, result);
                    }
                });
        if (manifest.legacyFormat() && manifest.committedVersion() == migrated.committedVersion()) {
            writeCommittedManifest(migrated.committedVersion(), migrated.result());
        }
    }

    // v1 源文件在提交前保持不变，目标文件名确定，因此中断后可以从源数据重新生成
    private MigrationResult copyStorageV1ToV2() throws IOException {
        Path legacyFile = legacyFile();
        int players = 0;
        int tables = 0;
        int entries = 0;
        if (Files.exists(legacyFile)) {
            JournalLogSavedData legacy = JournalLogSavedData.get(this.server.overworld());
            for (Map.Entry<UUID, ArchaeologyJournalLogState> player : legacy.snapshotStatesForMigration().entrySet()) {
                players++;
                ArchaeologyJournalLogState state = player.getValue();
                for (Map.Entry<ResourceLocation, ArchaeologyJournalLogState.TableLogHistory> table
                        : state.getTables().entrySet()) {
                    writeTable(tableFile(player.getKey(), table.getKey()), player.getKey(), table.getKey(), table.getValue());
                    tables++;
                    entries += table.getValue().getTotalEntryCount();
                }
                writeIndex(playerDir(player.getKey()).resolve(INDEX_FILE), player.getKey(),
                        legacyShards(state), JournalDataVersion.STORAGE_VERSION_SHARDED);
            }
        }
        return new MigrationResult(players, tables, entries);
    }

    private void archiveStorageV1AfterV2Commit() throws IOException {
        Path legacyFile = legacyFile();
        if (!Files.exists(legacyFile)) {
            return;
        }
        Path backupDir = checkedResolve(this.root, MIGRATION_DIR);
        Files.createDirectories(backupDir);
        Path backup = checkedResolve(backupDir, "unsuspiciousblock_journal_logs-v1.dat.bak");
        Files.move(legacyFile, backup, StandardCopyOption.REPLACE_EXISTING);
    }

    private void writePendingManifest(int committedVersion, Pending pending) throws IOException {
        CompoundTag manifest = new CompoundTag();
        putCommittedVersion(manifest, committedVersion);
        manifest.putInt(TAG_PENDING_FROM_VERSION, pending.fromVersion());
        manifest.putInt(TAG_PENDING_TO_VERSION, pending.toVersion());
        putMigrationResult(manifest, loadStorageManifest().lastResult());
        writeCompressedAtomic(this.root.resolve(MANIFEST_FILE), manifest);
    }

    private void writeCommittedManifest(int committedVersion, MigrationResult result) throws IOException {
        CompoundTag manifest = new CompoundTag();
        putCommittedVersion(manifest, committedVersion);
        putMigrationResult(manifest, result);
        writeCompressedAtomic(this.root.resolve(MANIFEST_FILE), manifest);
    }

    private static void putMigrationResult(CompoundTag manifest, MigrationResult result) {
        manifest.putInt(TAG_MIGRATED_PLAYERS, result.players());
        manifest.putInt(TAG_MIGRATED_TABLES, result.tables());
        manifest.putInt(TAG_MIGRATED_ENTRIES, result.entries());
    }

    // 同步保留旧字段，让旧版读取时只看到最后完整提交版本
    private static void putCommittedVersion(CompoundTag manifest, int committedVersion) {
        manifest.putInt(TAG_COMMITTED_STORAGE_VERSION, committedVersion);
        manifest.putInt(JournalDataVersion.STORAGE_VERSION_TAG, committedVersion);
        manifest.putBoolean(TAG_MIGRATION_COMPLETE, true);
    }

    private static MigrationResult readMigrationResult(CompoundTag tag) {
        return new MigrationResult(
                Math.max(0, tag.getInt(TAG_MIGRATED_PLAYERS)),
                Math.max(0, tag.getInt(TAG_MIGRATED_TABLES)),
                Math.max(0, tag.getInt(TAG_MIGRATED_ENTRIES)));
    }

    private PlayerLog loadPlayer(UUID playerId) {
        Path player = playerDir(playerId);
        Path committed = player.resolve(COMMITTED_INDEX_FILE);
        PlayerLog log;
        if (Files.exists(committed)) {
            try {
                log = readPlayer(playerId, readIndex(committed, playerId,
                        JournalDataVersion.STORAGE_VERSION_COMMITTED_INDEX));
            } catch (IOException | RuntimeException exception) {
                throw new IllegalStateException("Failed to read the committed archaeology log index for player " + playerId, exception);
            }
        } else {
            log = loadLegacyPlayer(playerId, player.resolve(INDEX_FILE));
        }
        cleanUnreferencedShards(player, log.shards());
        return log;
    }

    private PlayerLog loadLegacyPlayer(UUID playerId, Path index) {
        Path tables = tablesDir(playerId);
        if (!Files.isDirectory(tables)) {
            return new PlayerLog(new ArchaeologyJournalLogState(), new LinkedHashMap<>());
        }
        if (Files.exists(index)) {
            try {
                return readPlayer(playerId, readIndex(index, playerId, JournalDataVersion.STORAGE_VERSION_SHARDED));
            } catch (IOException | RuntimeException exception) {
                Constants.LOG.error(Constants.LOG_TAG + "Failed to read the legacy archaeology log index for player {}; scanning legacy shards", playerId, exception);
            }
        }

        ArchaeologyJournalLogState state = new ArchaeologyJournalLogState();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(tables, "*.dat")) {
            for (Path file : files) {
                loadTableInto(state, playerId, file);
            }
        } catch (IOException exception) {
            Constants.LOG.error(Constants.LOG_TAG + "Failed to scan archaeology log shards for player {}", playerId, exception);
        }
        Map<ResourceLocation, String> shards = legacyShards(state);
        try {
            writeIndex(index, playerId, shards, JournalDataVersion.STORAGE_VERSION_SHARDED);
        } catch (IOException exception) {
            Constants.LOG.error(Constants.LOG_TAG + "Failed to rebuild the legacy archaeology log index for player {}", playerId, exception);
        }
        return new PlayerLog(state, shards);
    }

    private PlayerLog readPlayer(UUID playerId, Map<ResourceLocation, String> shards) {
        ArchaeologyJournalLogState state = new ArchaeologyJournalLogState();
        Path player = playerDir(playerId);
        for (String file : shards.values()) {
            loadTableInto(state, playerId, checkedResolve(player, file));
        }
        return new PlayerLog(state, shards);
    }

    private static Map<ResourceLocation, String> readIndex(Path file, UUID playerId, int version) throws IOException {
        CompoundTag index = readCompressed(file, MAX_INDEX_NBT_BYTES);
        if (index.getInt(JournalDataVersion.STORAGE_VERSION_TAG) != version
                || !playerId.toString().equals(index.getString(TAG_PLAYER_UUID))
                || !index.contains(TAG_TABLES, Tag.TAG_LIST)) {
            throw new IOException("Player log index has a mismatched version, player ID or shard list");
        }
        Map<ResourceLocation, String> shards = new LinkedHashMap<>();
        ListTag tables = index.getList(TAG_TABLES, Tag.TAG_COMPOUND);
        for (int row = 0; row < tables.size(); row++) {
            CompoundTag table = tables.getCompound(row);
            ResourceLocation id = ResourceLocation.tryParse(table.getString(TAG_TABLE_ID));
            if (id == null) {
                throw new IOException("Player log index contains an invalid loot table ID");
            }
            String name = version == JournalDataVersion.STORAGE_VERSION_SHARDED
                    ? legacyShard(id) : table.getString(TAG_FILE);
            if (!name.equals(legacyShard(id)) && !Path.of(REVISIONS_DIR).equals(Path.of(name).getParent())) {
                throw new IOException("Player log index contains an invalid shard path for table " + id);
            }
            shards.put(id, name);
        }
        return shards;
    }

    private static Map<ResourceLocation, String> legacyShards(ArchaeologyJournalLogState state) {
        Map<ResourceLocation, String> shards = new LinkedHashMap<>();
        state.getTables().keySet().forEach(id -> shards.put(id, legacyShard(id)));
        return shards;
    }

    private static String legacyShard(ResourceLocation tableId) {
        return TABLES_DIR + "/" + shardFileName(tableId);
    }

    private static void cleanUnreferencedShards(Path player, Map<ResourceLocation, String> shards) {
        Set<String> committed = Set.copyOf(shards.values());
        for (String directory : List.of(TABLES_DIR, REVISIONS_DIR)) {
            Path root = player.resolve(directory);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (DirectoryStream<Path> files = Files.newDirectoryStream(root, "*.dat")) {
                for (Path path : files) {
                    if (!committed.contains(directory + "/" + path.getFileName())) {
                        deleteUnusedShard(path);
                    }
                }
            } catch (IOException exception) {
                Constants.LOG.warn(Constants.LOG_TAG + "Failed to remove an unreferenced archaeology log shard: {}", root, exception);
            }
        }
    }

    private void loadTableInto(ArchaeologyJournalLogState state, UUID playerId, Path file) {
        try {
            CompoundTag tag = readCompressed(file, MAX_TABLE_NBT_BYTES);
            if (tag.getInt(JournalDataVersion.STORAGE_VERSION_TAG)
                    != JournalDataVersion.STORAGE_VERSION_SHARDED
                    || !playerId.toString().equals(tag.getString(TAG_PLAYER_UUID))) {
                Constants.LOG.warn(Constants.LOG_TAG + "Skipping archaeology log shard with a mismatched version or player ID: {}", file);
                return;
            }
            ResourceLocation tableId = ResourceLocation.tryParse(tag.getString(TAG_TABLE_ID));
            if (tableId == null || !tag.contains(TAG_HISTORY, Tag.TAG_COMPOUND)) {
                Constants.LOG.warn(Constants.LOG_TAG + "Skipping archaeology log shard without a table ID or history: {}", file);
                return;
            }
            int dataVersion = JournalDataVersion.readNbtVersion(tag, JournalDataVersion.TABLE_LOG_HISTORY_NBT);
            if (dataVersion > JournalDataVersion.TABLE_LOG_HISTORY_NBT.current()) {
                Constants.LOG.warn(Constants.LOG_TAG + "Skipping archaeology log shard {} with an unsupported newer data version: {}", file, dataVersion);
                return;
            }
            CompoundTag historyTag = tag.getCompound(TAG_HISTORY);
            if (!historyTag.contains(JournalDataVersion.NBT_VERSION_TAG, Tag.TAG_INT)) {
                historyTag.putInt(JournalDataVersion.NBT_VERSION_TAG, dataVersion);
            }
            state.putTable(tableId,
                    ArchaeologyJournalLogState.TableLogHistory.fromTag(historyTag));
        } catch (IOException | RuntimeException exception) {
            Constants.LOG.error(Constants.LOG_TAG + "Failed to read an archaeology log shard; the failure is isolated to one table: {}", file, exception);
        }
    }

    private void flushSome(int limit) {
        if (limit <= 0 || this.dirtyTables.isEmpty() && this.dirtyIndexes.isEmpty()) {
            return;
        }
        commitBatch(drainDirtyBatch(limit));
    }

    private void flushAll() {
        for (int attempt = 0; attempt < STOP_FLUSH_ATTEMPTS
                && (!this.dirtyTables.isEmpty() || !this.dirtyIndexes.isEmpty()); attempt++) {
            flushSome(Integer.MAX_VALUE);
        }
        if (!this.dirtyTables.isEmpty() || !this.dirtyIndexes.isEmpty()) {
            Constants.LOG.error(Constants.LOG_TAG + "Log flush failed and retries stopped: shards={}, indexes={}",
                    this.dirtyTables, this.dirtyIndexes);
        }
    }

    private Map<UUID, Set<ResourceLocation>> drainDirtyBatch(int limit) {
        Map<UUID, Set<ResourceLocation>> batch = new LinkedHashMap<>();
        int selected = 0;
        while (selected < limit && !this.dirtyTables.isEmpty()) {
            Iterator<Map.Entry<UUID, Set<ResourceLocation>>> players = this.dirtyTables.entrySet().iterator();
            Map.Entry<UUID, Set<ResourceLocation>> player = players.next();
            players.remove();
            Iterator<ResourceLocation> tables = player.getValue().iterator();
            if (!tables.hasNext()) continue;
            ResourceLocation tableId = tables.next();
            tables.remove();
            batch.computeIfAbsent(player.getKey(), ignored -> new LinkedHashSet<>()).add(tableId);
            selected++;
            if (!player.getValue().isEmpty()) this.dirtyTables.put(player.getKey(), player.getValue());
        }
        Iterator<UUID> indexes = this.dirtyIndexes.iterator();
        while (selected < limit && indexes.hasNext()) {
            UUID playerId = indexes.next();
            indexes.remove();
            batch.computeIfAbsent(playerId, ignored -> new LinkedHashSet<>());
            selected++;
        }
        return batch;
    }

    private Map<UUID, CommitResult> commitBatch(Map<UUID, Set<ResourceLocation>> batch) {
        Map<UUID, CommitResult> results = new LinkedHashMap<>();
        for (Map.Entry<UUID, Set<ResourceLocation>> player : batch.entrySet()) {
            UUID playerId = player.getKey();
            Set<ResourceLocation> tables = player.getValue();
            this.dirtyIndexes.remove(playerId);
            tables.forEach(tableId -> removeDirty(playerId, tableId));
            CommitResult result = commitPlayer(playerId, this.loadedPlayers.get(playerId), tables);
            results.put(playerId, result);
            if (result.successful()) completePendingUnloadIfClean(playerId);
            else {
                tables.forEach(tableId -> requeueDirty(playerId, tableId));
                if (tables.isEmpty()) this.dirtyIndexes.add(playerId);
            }
        }
        return results;
    }

    private CommitResult commitPlayer(UUID playerId, PlayerLog log, Set<ResourceLocation> tables) {
        Path player = playerDir(playerId);
        Map<ResourceLocation, String> next = new LinkedHashMap<>(log.shards());
        List<Path> staged = new ArrayList<>();
        List<Path> superseded = new ArrayList<>();
        Set<ResourceLocation> failedTables = new LinkedHashSet<>();
        for (ResourceLocation tableId : tables) {
            String previous = next.get(tableId);
            if (previous != null) {
                superseded.add(checkedResolve(player, previous));
            }
            ArchaeologyJournalLogState.TableLogHistory history = log.state().getTable(tableId);
            if (history == null) {
                next.remove(tableId);
                continue;
            }
            String revision = REVISIONS_DIR + "/" + UUID.randomUUID() + ".dat";
            Path file = player.resolve(revision);
            staged.add(file);
            try {
                writeTable(file, playerId, tableId, history);
                next.put(tableId, revision);
            } catch (IOException exception) {
                failedTables.add(tableId);
                Constants.LOG.error(Constants.LOG_TAG + "Failed to save player {} archaeology log for table {}", playerId, tableId, exception);
                break;
            }
        }
        if (!failedTables.isEmpty()) {
            staged.forEach(JournalLogStorage::deleteUnusedShard);
            return new CommitResult(failedTables, false);
        }

        try {
            writeIndex(player.resolve(COMMITTED_INDEX_FILE), playerId, next,
                    JournalDataVersion.STORAGE_VERSION_COMMITTED_INDEX);
        } catch (IOException exception) {
            Constants.LOG.error(Constants.LOG_TAG + "Failed to commit the archaeology log index for player {}", playerId, exception);
            staged.forEach(JournalLogStorage::deleteUnusedShard);
            return new CommitResult(Set.of(), false);
        }

        log.shards().clear();
        log.shards().putAll(next);
        superseded.forEach(JournalLogStorage::deleteUnusedShard);
        return new CommitResult(Set.of(), true);
    }

    private static void deleteUnusedShard(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException exception) {
            Constants.LOG.warn(Constants.LOG_TAG + "Failed to remove an unreferenced archaeology log shard: {}", file, exception);
        }
    }

    private void flushAndUnloadPlayer(UUID playerId) {
        this.pendingUnloads.add(playerId);
        Set<ResourceLocation> tables = this.dirtyTables.remove(playerId);
        if ((tables == null || tables.isEmpty()) && !this.dirtyIndexes.contains(playerId)) {
            completePendingUnloadIfClean(playerId);
            return;
        }
        commitBatch(Map.of(playerId, tables == null ? Set.of() : tables));
    }

    private void completePendingUnloadIfClean(UUID playerId) {
        if (this.pendingUnloads.contains(playerId) && !this.dirtyTables.containsKey(playerId)
                && !this.dirtyIndexes.contains(playerId)) {
            this.pendingUnloads.remove(playerId);
            this.loadedPlayers.remove(playerId);
        }
    }

    private void requeueDirty(UUID playerId, ResourceLocation tableId) {
        this.dirtyTables.computeIfAbsent(playerId, ignored -> new LinkedHashSet<>()).add(tableId);
    }

    private void removeDirty(UUID playerId, ResourceLocation tableId) {
        Set<ResourceLocation> tables = this.dirtyTables.get(playerId);
        if (tables == null) {
            return;
        }
        tables.remove(tableId);
        if (tables.isEmpty()) {
            this.dirtyTables.remove(playerId);
        }
    }

    private static void writeTable(Path file, UUID playerId, ResourceLocation tableId,
                                   ArchaeologyJournalLogState.TableLogHistory history) throws IOException {
        CompoundTag tag = new CompoundTag();
        tag.putInt(JournalDataVersion.STORAGE_VERSION_TAG, JournalDataVersion.STORAGE_VERSION_SHARDED);
        tag.putInt(JournalDataVersion.NBT_VERSION_TAG, JournalDataVersion.TABLE_LOG_HISTORY_NBT.current());
        tag.putString(TAG_PLAYER_UUID, playerId.toString());
        tag.putString(TAG_TABLE_ID, tableId.toString());
        tag.put(TAG_HISTORY, history.toTag());
        Files.createDirectories(file.getParent());
        NbtIo.writeCompressed(tag, file);
    }

    private static void writeIndex(Path file, UUID playerId, Map<ResourceLocation, String> shards,
                                   int version) throws IOException {
        CompoundTag index = new CompoundTag();
        index.putInt(JournalDataVersion.STORAGE_VERSION_TAG, version);
        index.putString(TAG_PLAYER_UUID, playerId.toString());
        ListTag tables = new ListTag();
        shards.forEach((tableId, path) -> {
            CompoundTag table = new CompoundTag();
            table.putString(TAG_TABLE_ID, tableId.toString());
            table.putString(TAG_FILE, version == JournalDataVersion.STORAGE_VERSION_SHARDED
                    ? Path.of(path).getFileName().toString() : path);
            tables.add(table);
        });
        index.put(TAG_TABLES, tables);
        if (version == JournalDataVersion.STORAGE_VERSION_COMMITTED_INDEX) {
            Files.createDirectories(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            NbtIo.writeCompressed(index, temporary);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } else {
            writeCompressedAtomic(file, index);
        }
    }

    private record PlayerLog(ArchaeologyJournalLogState state, Map<ResourceLocation, String> shards) {
    }

    private Path legacyFile() {
        return this.server.getWorldPath(LevelResource.ROOT)
                .resolve("data")
                .resolve(LEGACY_FILE)
                .toAbsolutePath()
                .normalize();
    }

    private Path playerDir(UUID playerId) {
        return checkedResolve(checkedResolve(this.root, PLAYERS_DIR), playerId.toString());
    }

    private Path tablesDir(UUID playerId) {
        return checkedResolve(playerDir(playerId), TABLES_DIR);
    }

    private Path tableFile(UUID playerId, ResourceLocation tableId) {
        return checkedResolve(tablesDir(playerId), shardFileName(tableId));
    }

    private static String shardFileName(ResourceLocation tableId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(tableId.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(hash.length * 2 + 4);
            for (byte value : hash) {
                result.append(String.format("%02x", value & 0xff));
            }
            return result.append(".dat").toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable in this JVM", exception);
        }
    }

    private static Path checkedResolve(Path parent, String child) {
        Path normalizedParent = parent.toAbsolutePath().normalize();
        Path resolved = normalizedParent.resolve(child).toAbsolutePath().normalize();
        if (!resolved.startsWith(normalizedParent)) {
            throw new IllegalArgumentException("Archaeology log path escapes the storage directory: " + child);
        }
        return resolved;
    }

    private static CompoundTag readCompressed(Path path, long maxBytes) throws IOException {
        return NbtIo.readCompressed(path, NbtAccounter.create(maxBytes));
    }

    private static void writeCompressedAtomic(Path target, CompoundTag tag) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        NbtIo.writeCompressed(tag, temporary);
        try {
            Files.move(temporary, target,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 最近一次迁移写入的数据统计。
     */
    private record MigrationResult(int players, int tables, int entries) {
        private static final MigrationResult EMPTY = new MigrationResult(0, 0, 0);
    }

    /**
     * 存储 manifest 的解析结果。
     */
    private record StorageManifest(
            int committedVersion,
            @Nullable Pending pending,
            MigrationResult lastResult,
            boolean legacyFormat) {
        private static StorageManifest initial() {
            return new StorageManifest(
                    JournalDataVersion.LEGACY_STORAGE_VERSION,
                    null,
                    MigrationResult.EMPTY,
                    false);
        }
    }

}
