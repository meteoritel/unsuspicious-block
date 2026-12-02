package com.meteorite.unsuspiciousblock.core.journal.migration;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalLogState;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.journal.sync.ArchaeologyJournalLogSyncSession;
import com.meteorite.unsuspiciousblock.core.journal.tracking.ArchaeologyLootRuntimeTracker;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.world.JournalLogStorage;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 玩家考古手册数据迁移的统一入口。
 * <p>
 * 负责玩家旧日志迁移和目录签名迁移；具体文件读写仍由 {@link JournalLogStorage}
 * 负责，NBT 字段转换统一委托给 {@link JournalNbtMigrator}。
 */
public final class JournalDataMigrationManager {
    private JournalDataMigrationManager() {
    }

    // 按固定顺序执行当前玩家的全部语义迁移
    public static void migratePlayerData(ServerPlayer player,
                                         ArchaeologyJournalLogSyncSession session) {
        migrateLegacyPlayerLog(player, session);
        migrateProgressSignatures(player);
    }

    // 将玩家 NBT 中的旧日志合并到当前分片布局；全部持久化成功后才确认清理源数据
    private static void migrateLegacyPlayerLog(ServerPlayer player,
                                               ArchaeologyJournalLogSyncSession session) {
        if (!(player instanceof LegacyJournalLogAccess access)) {
            return;
        }
        CompoundTag legacyTag = access.unsuspiciousblock$peekLegacyJournalLogTag();
        if (legacyTag == null) {
            return;
        }
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }

        try {
            ArchaeologyJournalLogState migrated = new ArchaeologyJournalLogState();
            migrated.readFrom(legacyTag);
            mergeLegacyLog(session.mirroredState(), migrated);
            Set<ResourceLocation> migratedTables = Set.copyOf(migrated.getTables().keySet());
            if (!JournalLogStorage.persistTablesNow(server, player.getUUID(), migratedTables)) {
                Constants.LOG.warn(Constants.LOG_TAG + "Legacy archaeology log for player {} was only partially saved; retaining the source NBT for retry",
                        player.getGameProfile().getName());
                return;
            }
            access.unsuspiciousblock$acknowledgeLegacyJournalLogMigration();
            Constants.LOG.info(Constants.LOG_TAG + "Migrated legacy archaeology log for player {}: {} tables",
                    player.getGameProfile().getName(), migratedTables.size());
        } catch (RuntimeException exception) {
            Constants.LOG.error(Constants.LOG_TAG + "Failed to migrate the legacy archaeology log for player {}; source NBT retained",
                    player.getGameProfile().getName(), exception);
        }
    }

    private static void mergeLegacyLog(ArchaeologyJournalLogState persisted, ArchaeologyJournalLogState legacy) {
        for (var entry : legacy.getTables().entrySet()) {
            ResourceLocation tableId = entry.getKey();
            ArchaeologyJournalLogState.TableLogHistory legacyHistory = entry.getValue();
            // 合并首次解锁时间（取最小值）
            if (legacyHistory.getFirstUnlockedGameTime() != null) {
                persisted.setFirstUnlockMetaMin(tableId,
                        legacyHistory.getFirstUnlockLootSource(),
                        legacyHistory.getFirstUnlockedGameTime(),
                        legacyHistory.getFirstUnlockedDayTime() != null
                                ? legacyHistory.getFirstUnlockedDayTime()
                                : legacyHistory.getFirstUnlockedGameTime());
            }
            // 合并发掘条目
            for (ExcavationLogEntry logEntry : legacyHistory.getEntries()) {
                if (!persisted.containsEntry(tableId, logEntry.entryId())) {
                    persisted.upsertEntry(tableId, logEntry);
                }
            }
        }
    }

    // 将历史回退签名迁移为当前目录中的规范签名
    private static int migrateProgressSignatures(ServerPlayer player) {
        if (!ArchaeologyJournalServerCatalog.canExecute(player.server)) return 0;
        ArchaeologyJournalState state = ArchaeologyJournalStateHolder.getState(player);
        if (state == null) {
            return 0;
        }

        int migrated = 0;
        Map<ResourceLocation, TableDefinition> catalog = ArchaeologyJournalServerCatalog.staticTables();
        for (Map.Entry<ResourceLocation, ArchaeologyJournalState.TableProgress> progressEntry
                : state.getTables().entrySet()) {
            ResourceLocation tableId = progressEntry.getKey();
            TableDefinition table = catalog.get(tableId);
            if (table == null || table.items().isEmpty()) {
                continue;
            }

            LinkedHashSet<LootResultSignature> catalogSignatures = new LinkedHashSet<>();
            for (ItemDefinition item : table.items()) {
                catalogSignatures.add(item.signature());
            }
            for (LootResultSignature stored : progressEntry.getValue().getItemSignatures()) {
                // 旧版把随机数量也标为近似；只在当前目录唯一归属时合并，歧义记录保持原样。
                boolean legacyQuantityFallback = stored.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY
                        && "function".equals(stored.data());
                if (catalogSignatures.contains(stored)
                        || stored.type() != LootResultSignature.SignatureType.PLAIN && !legacyQuantityFallback) {
                    continue;
                }
                LootResultSignature canonical = ArchaeologyLootRuntimeTracker.canonicalizeSignature(tableId, stored);
                if (!canonical.equals(stored)
                        && state.remapItemSignature(tableId, stored, canonical)) {
                    migrated++;
                }
            }
        }

        if (migrated > 0) {
            Constants.LOG.info(Constants.LOG_TAG + "Migrated archaeology progress for player {}: {} signatures",
                    player.getGameProfile().getName(), migrated);
        }
        return migrated;
    }
}
