package com.meteorite.unsuspiciousblock.core.blockentity;

import com.meteorite.unsuspiciousblock.core.blockentity.BrushableBlockEntityScanState.Extraction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * 统一访问原版可疑方块、不可疑封存方块与外部模组可疑方块目标。
 * <p>
 * 外部模组通过公开 API 适配器接入，避免对第三方方块实体实施接口侵入。
 */
public final class SuspiciousBlockTargets {
    private static volatile @Nullable ExternalAdapter externalAdapter;

    private SuspiciousBlockTargets() {
    }

    /** 安装外部可疑方块适配器（仅由已激活的第三方联动注册）。 */
    public static void registerExternalAdapter(ExternalAdapter adapter) {
        externalAdapter = Objects.requireNonNull(adapter, "adapter");
    }

    /** 判断方块实体是否属于本模组支持的可疑方块或封存方块。 */
    public static boolean isSuspicious(@Nullable BlockEntity blockEntity) {
        return blockEntity instanceof BrushableBlockEntityScanState || isExternal(blockEntity);
    }

    /** 判断方块实体是否由外部模组适配器接管。 */
    public static boolean isExternal(@Nullable BlockEntity blockEntity) {
        ExternalAdapter adapter = externalAdapter;
        return blockEntity != null && adapter != null && adapter.supports(blockEntity);
    }

    /** 在服务端判断目标方块当前是否已由指定玩家扫描授权。 */
    public static boolean isScannedBy(ServerPlayer player, BlockEntity blockEntity) {
        if (blockEntity instanceof BrushableBlockEntityScanState scanState) {
            return scanState.unsuspiciousblock$isScanner(player.getUUID());
        }
        ExternalAdapter adapter = externalAdapter;
        return adapter != null && adapter.supports(blockEntity) && adapter.isScannedBy(player, blockEntity);
    }

    /** 在服务端为指定玩家扫描目标方块并返回内部战利品副本。 */
    public static ItemStack scanFor(ServerPlayer player, BlockEntity blockEntity) {
        if (blockEntity instanceof BrushableBlockEntityScanState scanState) {
            return scanState.unsuspiciousblock$scanFor(player);
        }
        ExternalAdapter adapter = externalAdapter;
        if (adapter != null && adapter.supports(blockEntity)) {
            return adapter.scanFor(player, blockEntity);
        }
        return ItemStack.EMPTY;
    }

    /** 在服务端提取指定玩家已扫描授权的战利品。 */
    public static Extraction takeScannedLoot(ServerPlayer player, BlockEntity blockEntity) {
        if (blockEntity instanceof BrushableBlockEntityScanState scanState) {
            return scanState.unsuspiciousblock$takeScannedLoot(player);
        }
        ExternalAdapter adapter = externalAdapter;
        if (adapter != null && adapter.supports(blockEntity)) {
            return adapter.takeScannedLoot(player, blockEntity);
        }
        return Extraction.EMPTY;
    }

    /** 读取目标方块当前关联的战利品表 ID；封存方块或无表时返回 {@code null}。 */
    public static @Nullable ResourceLocation getLootTableName(BlockEntity blockEntity) {
        if (blockEntity instanceof BrushableBlockEntityScanState scanState) {
            return scanState.unsuspiciousblock$getLootTableName();
        }
        ExternalAdapter adapter = externalAdapter;
        return adapter != null && adapter.supports(blockEntity) ? adapter.getLootTableName(blockEntity) : null;
    }

    /** 在服务端清除指定玩家在目标方块上的扫描授权。 */
    public static void clearScanned(ServerPlayer player, BlockEntity blockEntity) {
        if (blockEntity instanceof BrushableBlockEntityScanState scanState) {
            scanState.unsuspiciousblock$clearScanned();
            return;
        }
        ExternalAdapter adapter = externalAdapter;
        if (adapter != null && adapter.supports(blockEntity)) {
            adapter.clearScanned(player, blockEntity);
        }
    }

    /**
     * 在服务端查询指定玩家的已扫描预览物品（供 Jade 等信息展示使用）。
     * 返回 {@code null} 表示该玩家尚未扫描此方块；返回 {@link ItemStack#EMPTY} 表示已扫出为空。
     */
    public static @Nullable ItemStack getScannedPreview(ServerPlayer player, @Nullable BlockEntity blockEntity) {
        if (blockEntity == null) {
            return null;
        }
        if (blockEntity instanceof BrushableBlockEntityScanState scanState) {
            return scanState.unsuspiciousblock$isScanner(player.getUUID())
                    ? scanState.unsuspiciousblock$getItem().copy()
                    : null;
        }
        ExternalAdapter adapter = externalAdapter;
        return adapter != null && adapter.supports(blockEntity)
                ? adapter.getScannedPreview(player, blockEntity)
                : null;
    }

    /** 外部模组可疑方块适配契约。 */
    public interface ExternalAdapter {
        /** 双端安全判断该方块实体是否属于本适配器管辖的外部可疑方块。 */
        boolean supports(BlockEntity blockEntity);

        /** 判断服务端玩家当前是否持有该方块的有效扫描授权。 */
        boolean isScannedBy(ServerPlayer player, BlockEntity blockEntity);

        /** 触发或读取该玩家的库存并绑定扫描授权，返回战利品副本。 */
        ItemStack scanFor(ServerPlayer player, BlockEntity blockEntity);

        /** 核验扫描授权后从该玩家库存中取出战利品，并返回交付回调。 */
        Extraction takeScannedLoot(ServerPlayer player, BlockEntity blockEntity);

        /** 返回目标方块关联的战利品表 ID。 */
        @Nullable ResourceLocation getLootTableName(BlockEntity blockEntity);

        /** 清除指定玩家在该方块上的扫描授权。 */
        void clearScanned(ServerPlayer player, BlockEntity blockEntity);

        /** 查询指定玩家的已扫描预览物品；未扫描返回 {@code null}，空物品返回 {@link ItemStack#EMPTY}。 */
        @Nullable ItemStack getScannedPreview(ServerPlayer player, BlockEntity blockEntity);
    }
}
