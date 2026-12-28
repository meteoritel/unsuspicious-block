package com.meteorite.unsuspiciousblock.core.plugin.lootr;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.tracking.InventoryLootTracking;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture.CaptureHandle;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.LootSettlementTarget.Deferred;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.PendingTarget;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import noobanidus.mods.lootr.common.api.data.ILootrSavedData;
import noobanidus.mods.lootr.common.api.data.inventory.ILootrInventory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 本模组自管的 Lootr 追踪与可疑方块扫描授权持久化存储。
 * <p>
 * 存放于主世界存档存储（DimensionDataStorage），
 * 以 {@code (infoUUID, playerUUID)} 关联 Lootr 公开容器标识，避免向 Lootr 内部存档或方块实体 NBT 寄生写入。
 */
public final class LootrTrackingSavedData extends SavedData {
    private static final String FILE_NAME = "unsuspiciousblock_lootr_tracking";
    private static final int SCHEMA_VERSION = 1;

    private static final String TAG_SCHEMA_VERSION = "schema_version";
    private static final String TAG_INVENTORIES = "inventories";
    private static final String TAG_BRUSHABLE_SCANS = "brushable_scans";
    private static final String TAG_INFO_UUID = "info_uuid";
    private static final String TAG_PLAYER_UUID = "player_uuid";
    private static final String TAG_TRACKING = "tracking";
    private static final String TAG_GENERATION = "generation";
    private static final String TAG_TABLE = "table";

    private static final SavedData.Factory<LootrTrackingSavedData> FACTORY = new SavedData.Factory<>(
            LootrTrackingSavedData::new, LootrTrackingSavedData::load, null);

    private final Map<InventoryKey, InventoryLootTracking> inventories = new HashMap<>();
    private final Map<InventoryKey, BrushableScanRecord> brushableScans = new HashMap<>();
    // 运行期按对象身份映射活跃库存，支持团队共享同一 ILootrInventory 实例时的直接命中。
    private final Map<ILootrInventory, InventoryKey> liveInventories = new WeakHashMap<>();
    private @Nullable ServerLevel overworld;

    private LootrTrackingSavedData() {
    }

    /** 获取当前服务器对应的外置 Lootr 追踪存储。 */
    public static LootrTrackingSavedData get(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        LootrTrackingSavedData data = overworld.getDataStorage().computeIfAbsent(FACTORY, FILE_NAME);
        data.overworld = overworld;
        return data;
    }

    /** 容器重新生成前清除旧追踪，避免 Lootr 刷新或清空后残留过期来源。 */
    public void invalidateInventory(UUID infoUuid, UUID playerUuid) {
        InventoryKey key = new InventoryKey(infoUuid, playerUuid);
        if (inventories.remove(key) != null) {
            removeLiveKey(key);
            setDirty();
        }
    }

    /** 可疑方块重新生成前清除旧追踪与旧扫描授权。 */
    public void invalidateBrushable(UUID infoUuid, UUID playerUuid) {
        InventoryKey key = new InventoryKey(infoUuid, playerUuid);
        boolean removedTracking = inventories.remove(key) != null;
        boolean removedScan = brushableScans.remove(key) != null;
        if (removedTracking) {
            removeLiveKey(key);
        }
        if (removedTracking || removedScan) {
            setDirty();
        }
    }

    /** 提交一次新填充的 Lootr 库存追踪，仅当存在待领取战利品时保留条目。 */
    public void stageInventory(UUID infoUuid, UUID playerUuid, ILootrInventory inventory,
                               CaptureHandle capture, List<ItemStack> stacks) {
        InventoryKey key = new InventoryKey(infoUuid, playerUuid);
        InventoryLootTracking tracking = createTracking(key);
        capture.complete(stacks, new Deferred(new PendingTarget.Inventory(inventory, tracking)));
        if (tracking.isEmpty()) {
            inventories.remove(key);
            removeLiveKey(key);
            return;
        }
        inventories.put(key, tracking);
        liveInventories.put(inventory, key);
        setDirty();
    }

    /** 校验菜单容器当前仍分配给指定玩家后，解析对应的外置库存追踪状态。 */
    public @Nullable InventoryLootTracking resolveForMenu(ServerPlayer player, Container container) {
        if (!(container instanceof ILootrInventory lootrInventory)) {
            return null;
        }
        if (!(lootrInventory.getInfo() instanceof ILootrSavedData savedData)
                || savedData.getInventory(player) != lootrInventory) {
            return null;
        }

        InventoryKey liveKey = liveInventories.get(lootrInventory);
        if (liveKey != null) {
            InventoryLootTracking liveTracking = inventories.get(liveKey);
            if (liveTracking != null) {
                return liveTracking;
            }
            liveInventories.remove(lootrInventory);
        }

        UUID infoUuid = savedData.getInfoUUID();
        InventoryKey ownKey = new InventoryKey(infoUuid, player.getUUID());
        InventoryLootTracking ownTracking = inventories.get(ownKey);
        if (ownTracking != null) {
            liveInventories.put(lootrInventory, ownKey);
            return ownTracking;
        }

        return resolveSharedInventory(player, infoUuid, savedData, lootrInventory);
    }

    /** 查询指定容器与玩家对应的外置库存追踪状态。 */
    public @Nullable InventoryLootTracking trackingFor(UUID infoUuid, UUID playerUuid) {
        return inventories.get(new InventoryKey(infoUuid, playerUuid));
    }

    /** 记录或更新指定玩家对 Lootr 可疑方块的扫描授权。 */
    public BrushableScanRecord recordBrushableScan(UUID infoUuid, UUID playerUuid, @Nullable ResourceLocation lootTable) {
        InventoryKey key = new InventoryKey(infoUuid, playerUuid);
        InventoryLootTracking tracking = inventories.get(key);
        BrushableScanRecord existing = brushableScans.get(key);
        UUID generation = tracking != null
                ? tracking.bindGeneration()
                : existing != null && Objects.equals(existing.lootTable(), lootTable)
                        ? existing.generation()
                        : UUID.randomUUID();
        BrushableScanRecord next = new BrushableScanRecord(generation, lootTable);
        if (!next.equals(existing)) {
            brushableScans.put(key, next);
            setDirty();
        }
        return next;
    }

    /** 读取指定玩家在 Lootr 可疑方块上的扫描授权记录。 */
    public @Nullable BrushableScanRecord scanRecord(UUID infoUuid, UUID playerUuid) {
        return brushableScans.get(new InventoryKey(infoUuid, playerUuid));
    }

    /** 清除指定玩家在 Lootr 可疑方块上的扫描授权记录。 */
    public void clearBrushableScan(UUID infoUuid, UUID playerUuid) {
        if (brushableScans.remove(new InventoryKey(infoUuid, playerUuid)) != null) {
            setDirty();
        }
    }

    private @Nullable InventoryLootTracking resolveSharedInventory(
            ServerPlayer player, UUID infoUuid, ILootrSavedData savedData, ILootrInventory lootrInventory) {
        MinecraftServer server = player.server;
        for (Map.Entry<InventoryKey, InventoryLootTracking> entry : inventories.entrySet()) {
            InventoryKey candidate = entry.getKey();
            if (!candidate.infoUuid().equals(infoUuid)) {
                continue;
            }
            boolean sameInstance = savedData.getInventory(candidate.playerUuid()) == lootrInventory;
            if (!sameInstance) {
                ServerPlayer owner = server.getPlayerList().getPlayer(candidate.playerUuid());
                sameInstance = owner != null && savedData.getInventory(owner) == lootrInventory;
            }
            if (sameInstance) {
                liveInventories.put(lootrInventory, candidate);
                return entry.getValue();
            }
        }
        return null;
    }

    private InventoryLootTracking createTracking(InventoryKey key) {
        InventoryLootTracking[] holder = new InventoryLootTracking[1];
        InventoryLootTracking tracking = new InventoryLootTracking(() -> onTrackingChanged(key, holder[0]));
        holder[0] = tracking;
        return tracking;
    }

    private void onTrackingChanged(InventoryKey key, InventoryLootTracking tracking) {
        if (inventories.get(key) != tracking) {
            return;
        }
        if (tracking.isEmpty()) {
            inventories.remove(key);
            removeLiveKey(key);
        }
        setDirty();
    }

    private void removeLiveKey(InventoryKey key) {
        liveInventories.values().removeIf(key::equals);
    }

    private void pruneExpiredContainers() {
        if (overworld == null || inventories.isEmpty()) {
            return;
        }
        long gameTime = overworld.getGameTime();
        long timeoutTicks = ServerLootTableConfigManager.effectiveSettings().timeoutTicks();
        Iterator<Map.Entry<InventoryKey, InventoryLootTracking>> iterator = inventories.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<InventoryKey, InventoryLootTracking> entry = iterator.next();
            InventoryLootTracking tracking = entry.getValue();
            if (tracking.isEmpty() || tracking.isExpiredContainer(gameTime, timeoutTicks)) {
                iterator.remove();
                removeLiveKey(entry.getKey());
            }
        }
    }

    private static LootrTrackingSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        LootrTrackingSavedData data = new LootrTrackingSavedData();
        if (tag.isEmpty()) {
            return data;
        }

        int version = tag.contains(TAG_SCHEMA_VERSION, Tag.TAG_INT) ? tag.getInt(TAG_SCHEMA_VERSION) : -1;
        if (version != SCHEMA_VERSION) {
            Constants.LOG.error("{}Unsupported Lootr tracking schema_version: {} (expected {})",
                    Constants.LOG_TAG, version, SCHEMA_VERSION);
            throw new IllegalStateException("Unsupported Lootr tracking schema_version: " + version);
        }

        ListTag savedInventories = tag.getList(TAG_INVENTORIES, Tag.TAG_COMPOUND);
        for (Tag raw : savedInventories) {
            if (!(raw instanceof CompoundTag entry)
                    || !entry.hasUUID(TAG_INFO_UUID)
                    || !entry.hasUUID(TAG_PLAYER_UUID)
                    || !entry.contains(TAG_TRACKING, Tag.TAG_COMPOUND)) {
                continue;
            }
            InventoryKey key = new InventoryKey(entry.getUUID(TAG_INFO_UUID), entry.getUUID(TAG_PLAYER_UUID));
            InventoryLootTracking tracking = data.createTracking(key);
            tracking.read(entry.getCompound(TAG_TRACKING), registries);
            if (!tracking.isEmpty()) {
                data.inventories.put(key, tracking);
            }
        }

        ListTag savedScans = tag.getList(TAG_BRUSHABLE_SCANS, Tag.TAG_COMPOUND);
        for (Tag raw : savedScans) {
            if (!(raw instanceof CompoundTag entry)
                    || !entry.hasUUID(TAG_INFO_UUID)
                    || !entry.hasUUID(TAG_PLAYER_UUID)
                    || !entry.hasUUID(TAG_GENERATION)) {
                continue;
            }
            ResourceLocation table = entry.contains(TAG_TABLE, Tag.TAG_STRING)
                    ? ResourceLocation.tryParse(entry.getString(TAG_TABLE))
                    : null;
            InventoryKey key = new InventoryKey(entry.getUUID(TAG_INFO_UUID), entry.getUUID(TAG_PLAYER_UUID));
            data.brushableScans.put(key, new BrushableScanRecord(entry.getUUID(TAG_GENERATION), table));
        }

        return data;
    }

    @Override
    public @NotNull CompoundTag save(@NotNull CompoundTag tag, HolderLookup.@NotNull Provider registries) {
        pruneExpiredContainers();
        tag.putInt(TAG_SCHEMA_VERSION, SCHEMA_VERSION);

        ListTag savedInventories = new ListTag();
        inventories.forEach((key, tracking) -> {
            if (tracking.isEmpty()) {
                return;
            }
            CompoundTag entry = new CompoundTag();
            entry.putUUID(TAG_INFO_UUID, key.infoUuid());
            entry.putUUID(TAG_PLAYER_UUID, key.playerUuid());
            CompoundTag trackingTag = new CompoundTag();
            tracking.write(trackingTag, registries);
            entry.put(TAG_TRACKING, trackingTag);
            savedInventories.add(entry);
        });
        tag.put(TAG_INVENTORIES, savedInventories);

        ListTag savedScans = new ListTag();
        brushableScans.forEach((key, record) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID(TAG_INFO_UUID, key.infoUuid());
            entry.putUUID(TAG_PLAYER_UUID, key.playerUuid());
            entry.putUUID(TAG_GENERATION, record.generation());
            if (record.lootTable() != null) {
                entry.putString(TAG_TABLE, record.lootTable().toString());
            }
            savedScans.add(entry);
        });
        tag.put(TAG_BRUSHABLE_SCANS, savedScans);

        return tag;
    }

    /** 以 Lootr 容器全局 UUID 与玩家 UUID 组成的稳定外置主键。 */
    public record InventoryKey(UUID infoUuid, UUID playerUuid) {
    }

    /** 单个玩家对 Lootr 可疑方块的扫描授权与表校验快照。 */
    public record BrushableScanRecord(UUID generation, @Nullable ResourceLocation lootTable) {
    }
}
