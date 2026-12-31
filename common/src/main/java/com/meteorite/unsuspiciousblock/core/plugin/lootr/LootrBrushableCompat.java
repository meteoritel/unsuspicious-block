package com.meteorite.unsuspiciousblock.core.plugin.lootr;

import com.meteorite.unsuspiciousblock.core.block.UnsuspiciousBlockInteractions;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableBlockEntityScanState.Extraction;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableLootDropHelper;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableLootDropHelper.BrushStroke;
import com.meteorite.unsuspiciousblock.core.blockentity.SuspiciousBlockTargets.ExternalAdapter;
import com.meteorite.unsuspiciousblock.core.journal.tracking.InventoryLootTracking;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncReaderScanResultPayload;
import com.meteorite.unsuspiciousblock.core.plugin.lootr.LootrTrackingSavedData.BrushableScanRecord;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.loot.LootTable;
import noobanidus.mods.lootr.common.api.IBrushable;
import noobanidus.mods.lootr.common.api.LootrAPI;
import noobanidus.mods.lootr.common.api.data.ILootrSavedData;
import noobanidus.mods.lootr.common.api.data.blockentity.ILootrBlockEntity;
import noobanidus.mods.lootr.common.api.data.inventory.ILootrInventory;
import noobanidus.mods.lootr.common.api.registry.LootrRegistry;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 通过 Lootr 公开 API 适配可疑方块的扫描、考古铲提取、Jade 预览与刷拭精掘结算。
 */
public final class LootrBrushableCompat implements ExternalAdapter {
    public static final LootrBrushableCompat INSTANCE = new LootrBrushableCompat();

    private static final int LOOT_SLOT = 0;

    private LootrBrushableCompat() {
    }

    @Override
    public boolean supports(BlockEntity blockEntity) {
        return blockEntity instanceof IBrushable && blockEntity instanceof ILootrBlockEntity;
    }

    @Override
    public boolean isScannedBy(ServerPlayer player, BlockEntity blockEntity) {
        ILootrBlockEntity provider = asLootrBrushable(blockEntity);
        if (provider == null) {
            return false;
        }
        LootrTrackingSavedData data = LootrTrackingSavedData.get(player.server);
        return resolveValidScan(data, provider, player) != null;
    }

    @Override
    public ItemStack scanFor(ServerPlayer player, BlockEntity blockEntity) {
        ILootrBlockEntity provider = asLootrBrushable(blockEntity);
        if (provider == null) {
            return ItemStack.EMPTY;
        }
        ILootrInventory inventory = LootrAPI.getInventory(provider, player);
        if (inventory == null) {
            return ItemStack.EMPTY;
        }

        LootrTrackingSavedData data = LootrTrackingSavedData.get(player.server);
        data.recordBrushableScan(provider.getInfoUUID(), player.getUUID(), lootTableLocation(provider));
        return inventory.getItem(LOOT_SLOT).copy();
    }

    @Override
    public Extraction takeScannedLoot(ServerPlayer player, BlockEntity blockEntity) {
        ILootrBlockEntity provider = asLootrBrushable(blockEntity);
        if (provider == null) {
            return Extraction.EMPTY;
        }

        LootrTrackingSavedData data = LootrTrackingSavedData.get(player.server);
        ValidScan valid = resolveValidScan(data, provider, player);
        if (valid == null) {
            return Extraction.EMPTY;
        }

        ItemStack item = valid.inventory().removeItemNoUpdate(LOOT_SLOT);
        UUID infoUuid = provider.getInfoUUID();
        if (item.isEmpty()) {
            finishExtraction(data, infoUuid, player, blockEntity.getBlockPos());
            return Extraction.EMPTY;
        }

        ItemStack original = item.copy();
        return new Extraction(item, delivered -> {
            if (valid.tracking() != null) {
                valid.tracking().acquireBrushLoot(player, LOOT_SLOT, original, delivered.getCount());
            }
            markOpened(provider, player);
            finishExtraction(data, infoUuid, player, blockEntity.getBlockPos());
        });
    }

    @Override
    public @Nullable ResourceLocation getLootTableName(BlockEntity blockEntity) {
        ILootrBlockEntity provider = asLootrBrushable(blockEntity);
        return provider == null ? null : lootTableLocation(provider);
    }

    @Override
    public void clearScanned(ServerPlayer player, BlockEntity blockEntity) {
        ILootrBlockEntity provider = asLootrBrushable(blockEntity);
        if (provider != null) {
            LootrTrackingSavedData.get(player.server).clearBrushableScan(provider.getInfoUUID(), player.getUUID());
        }
    }

    @Override
    public @Nullable ItemStack getScannedPreview(ServerPlayer player, BlockEntity blockEntity) {
        ILootrBlockEntity provider = asLootrBrushable(blockEntity);
        if (provider == null) {
            return null;
        }
        LootrTrackingSavedData data = LootrTrackingSavedData.get(player.server);
        ValidScan valid = resolveValidScan(data, provider, player);
        return valid == null ? null : valid.inventory().getItem(LOOT_SLOT).copy();
    }

    /** 在 Lootr 可疑方块刷拭弹出前执行精掘翻倍并生成额外掉落。 */
    public static PreparedBrushDrop prepareBrushDrop(
            ILootrBlockEntity provider, @Nullable Direction hitDirection, ServerPlayer player, ItemStack popped) {
        ItemStack original = popped.copy();
        ItemStack tool = resolveBrushTool(player);
        BrushStroke stroke = new BrushStroke(player, provider.asBlockEntity().getBlockPos(), hitDirection, tool);
        var drop = BrushableLootDropHelper.rollBrushItemDrop(stroke, popped);

        int extraSameItemCount = 0;
        for (ItemStack extra : BrushableLootDropHelper.spawnExtraDrops(stroke, drop.extraDrops())) {
            if (ItemStack.isSameItemSameComponents(original, extra)) {
                extraSameItemCount += extra.getCount();
            }
        }
        return new PreparedBrushDrop(drop.rolledItem(), original, extraSameItemCount);
    }

    /** 在 Lootr 可疑方块主掉落实体生成后结算考古笔记并清除扫描授权。 */
    public static void completeBrushDrop(
            ILootrBlockEntity provider, ServerPlayer player, ItemStack original,
            ItemStack spawnedMain, boolean spawned, int extraSameItemCount) {
        LootrTrackingSavedData data = LootrTrackingSavedData.get(player.server);
        UUID infoUuid = provider.getInfoUUID();
        InventoryLootTracking tracking = data.trackingFor(infoUuid, player.getUUID());
        if (tracking != null) {
            int mainCount = spawned && ItemStack.isSameItemSameComponents(original, spawnedMain)
                    ? spawnedMain.getCount() : 0;
            tracking.acquireBrushLoot(player, LOOT_SLOT, original, mainCount + extraSameItemCount);
        }
        finishExtraction(data, infoUuid, player, provider.asBlockEntity().getBlockPos());
    }

    private static void finishExtraction(LootrTrackingSavedData data, UUID infoUuid, ServerPlayer player, BlockPos pos) {
        if (data.scanRecord(infoUuid, player.getUUID()) == null) {
            return;
        }
        data.clearBrushableScan(infoUuid, player.getUUID());
        // Lootr 的方块实体只同步刷拭动画，取空的是这名玩家的库存。
        Services.NETWORK.sendToPlayer(player, new SyncReaderScanResultPayload.Emptied(
                player.level().dimension().location(), pos));
    }

    private static @Nullable ILootrBlockEntity asLootrBrushable(BlockEntity blockEntity) {
        return blockEntity instanceof IBrushable && blockEntity instanceof ILootrBlockEntity provider
                ? provider
                : null;
    }

    private static @Nullable ValidScan resolveValidScan(
            LootrTrackingSavedData data, ILootrBlockEntity provider, ServerPlayer player) {
        UUID infoUuid = provider.getInfoUUID();
        UUID playerUuid = player.getUUID();
        BrushableScanRecord record = data.scanRecord(infoUuid, playerUuid);
        if (record == null) {
            return null;
        }

        ResourceLocation currentTable = lootTableLocation(provider);
        if (!Objects.equals(record.lootTable(), currentTable)) {
            data.clearBrushableScan(infoUuid, playerUuid);
            return null;
        }

        ILootrSavedData savedData = LootrAPI.getData(provider);
        ILootrInventory inventory = savedData == null ? null : savedData.getInventory(player);
        if (inventory == null) {
            data.clearBrushableScan(infoUuid, playerUuid);
            return null;
        }

        InventoryLootTracking tracking = data.trackingFor(infoUuid, playerUuid);
        if (tracking != null && !record.generation().equals(tracking.generation())) {
            data.clearBrushableScan(infoUuid, playerUuid);
            return null;
        }
        return new ValidScan(inventory, tracking);
    }

    private static void markOpened(ILootrBlockEntity provider, ServerPlayer player) {
        provider.performTrigger(player);
        if (!provider.hasServerOpened(player) && LootrRegistry.isReady()) {
            player.awardStat(LootrRegistry.getLootedStat());
            LootrRegistry.getStatTrigger().trigger(player);
        }
        if (provider.addOpener(player)) {
            provider.performOpen(player);
            provider.performUpdate(player);
        }
    }

    private static ItemStack resolveBrushTool(ServerPlayer player) {
        ItemStack mainHand = player.getMainHandItem();
        if (UnsuspiciousBlockInteractions.isBrush(mainHand)) {
            return mainHand;
        }
        ItemStack offHand = player.getOffhandItem();
        return UnsuspiciousBlockInteractions.isBrush(offHand) ? offHand : ItemStack.EMPTY;
    }

    private static @Nullable ResourceLocation lootTableLocation(ILootrBlockEntity provider) {
        ResourceKey<LootTable> table = provider.getInfoLootTable();
        return table == null ? null : table.location();
    }

    /** 刷拭精掘预结算结果，供调用方继续生成主掉落并汇总最终数量。 */
    public record PreparedBrushDrop(ItemStack rolledItem, ItemStack originalLoot, int sameItemExtraCount) {
    }

    private record ValidScan(ILootrInventory inventory, @Nullable InventoryLootTracking tracking) {
    }
}
