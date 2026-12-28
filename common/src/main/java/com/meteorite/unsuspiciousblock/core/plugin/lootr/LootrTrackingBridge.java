package com.meteorite.unsuspiciousblock.core.plugin.lootr;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture.CaptureHandle;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.LootSettlementTarget;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.loot.LootTable;
import noobanidus.mods.lootr.common.api.BuiltInLootrTypes;
import noobanidus.mods.lootr.common.api.ILootrType;
import noobanidus.mods.lootr.common.api.data.ILootrInfoProvider;
import noobanidus.mods.lootr.common.api.data.inventory.ILootrInventory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 接入 Lootr 的每玩家抽取边界，并以最终库存完成笔记发现与结算。 */
public final class LootrTrackingBridge {
    private static final int MAX_LOGGED_UNSUPPORTED_CONTAINERS = 64;
    private static final Set<UnsupportedContainerKey> LOGGED_UNSUPPORTED = ConcurrentHashMap.newKeySet();

    private LootrTrackingBridge() {
    }

    /** 准备普通容器或装饰陶罐的抽取追踪；刷新重建前先失效该玩家旧记录。 */
    public static @Nullable CaptureHandle prepareContainer(
            ILootrInfoProvider provider, Player player, @Nullable ResourceKey<LootTable> table) {
        if (table == null || !(player instanceof ServerPlayer serverPlayer)
                || !(provider.getInfoLevel() instanceof ServerLevel level)
                || provider.isInfoReferenceInventory()) {
            logSkipped(table, LootSourceType.LOOT_CONTAINER, provider);
            return null;
        }

        boolean pot = isDecoratedPot(provider);
        if (!pot) {
            LootrTrackingSavedData.get(serverPlayer.server)
                    .invalidateInventory(provider.getInfoUUID(), serverPlayer.getUUID());
        }
        LootSourceType source = pot ? LootSourceType.DECORATED_POT : LootSourceType.LOOT_CONTAINER;
        return beginCapture(provider, serverPlayer, level, table, source);
    }

    /** 提交普通容器或装饰陶罐的最终槽位产物；装饰陶罐生成后即刻掉出，直接立即结算。 */
    public static void completeContainer(
            @Nullable CaptureHandle capture, ILootrInfoProvider provider, Player player, Container container) {
        if (capture == null || capture.context() == null || !(player instanceof ServerPlayer serverPlayer)) {
            return;
        }

        List<ItemStack> stacks = collectStacks(container);
        if (isDecoratedPot(provider)) {
            if (Constants.LOOT_TRACE_ENABLED) {
                var context = capture.context();
                Constants.LOG.info("{}Lootr pot filled: trace={} table={} pos={} stacks={}",
                        Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.pos(), stacks.size());
            }
            capture.complete(stacks, LootSettlementTarget.IMMEDIATE);
            return;
        }

        stageLootrInventory(capture, provider, serverPlayer, container, stacks);
    }

    /** 准备 Lootr 可疑方块的抽取追踪；重建库存前先失效旧追踪与旧扫描授权。 */
    public static @Nullable CaptureHandle prepareBrushable(
            ILootrInfoProvider provider, Player player, @Nullable ResourceKey<LootTable> table) {
        if (table == null || !(player instanceof ServerPlayer serverPlayer)
                || !(provider.getInfoLevel() instanceof ServerLevel level)
                || provider.isInfoReferenceInventory()) {
            logSkipped(table, LootSourceType.ARCHAEOLOGY, provider);
            return null;
        }

        LootrTrackingSavedData.get(serverPlayer.server)
                .invalidateBrushable(provider.getInfoUUID(), serverPlayer.getUUID());
        return beginCapture(provider, serverPlayer, level, table, LootSourceType.ARCHAEOLOGY);
    }

    /** 提交 Lootr 可疑方块完成筛选与写槽后的最终产物。 */
    public static void completeBrushable(
            @Nullable CaptureHandle capture, ILootrInfoProvider provider, Player player, Container inventory) {
        if (capture == null || capture.context() == null || !(player instanceof ServerPlayer serverPlayer)) {
            return;
        }

        List<ItemStack> stacks = collectStacks(inventory);
        stageLootrInventory(capture, provider, serverPlayer, inventory, stacks);
    }

    private static CaptureHandle beginCapture(
            ILootrInfoProvider provider, ServerPlayer player, ServerLevel level,
            ResourceKey<LootTable> table, LootSourceType source) {
        Object host = provider instanceof BlockEntity ? provider : provider.getInfoContainer();
        ResourceLocation block = host instanceof BlockEntity blockEntity
                ? BuiltInRegistries.BLOCK.getKey(blockEntity.getBlockState().getBlock())
                : null;
        var pos = provider.getInfoPos();
        CaptureHandle capture = LootCapture.beginIndependent(new LootCapture.Source(
                player, table.location(), source, level, pos, block));
        if (Constants.LOOT_TRACE_ENABLED) {
            var context = capture.context();
            Constants.LOG.info("{}Lootr roll: trace={} table={} source={} pos={} captured={}",
                    Constants.LOG_TAG, context == null ? 0L : context.traceId(), table.location(),
                    source, pos, context != null);
        }
        return capture;
    }

    private static void stageLootrInventory(
            CaptureHandle capture, ILootrInfoProvider provider, ServerPlayer player,
            Container container, List<ItemStack> stacks) {
        var context = capture.context();
        if (context == null) {
            return;
        }
        if (!(container instanceof ILootrInventory lootrInventory)) {
            String inventoryType = container == null ? "null" : container.getClass().getName();
            if (markUnsupportedLogged(context.rootTableId(), inventoryType)) {
                Constants.LOG.warn("{}Lootr tracking skipped non-ILootrInventory: trace={} table={} pos={} inventory_type={}",
                        Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.pos(), inventoryType);
            } else if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Lootr tracking skipped non-ILootrInventory: trace={} table={} pos={} inventory_type={}",
                        Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.pos(), inventoryType);
            }
            return;
        }

        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Lootr filled: trace={} table={} pos={} stacks={}",
                    Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.pos(), stacks.size());
        }
        LootrTrackingSavedData.get(player.server)
                .stageInventory(provider.getInfoUUID(), player.getUUID(), lootrInventory, capture, stacks);
    }

    private static List<ItemStack> collectStacks(Container container) {
        List<ItemStack> stacks = new ArrayList<>();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty()) {
                stacks.add(stack);
            }
        }
        return stacks;
    }

    private static boolean isDecoratedPot(ILootrInfoProvider provider) {
        ILootrType type = provider.getInfoNewType();
        return type != null && BuiltInLootrTypes.TYPE_POT.equals(type.getName());
    }

    private static void logSkipped(@Nullable ResourceKey<LootTable> table, LootSourceType source,
                                   ILootrInfoProvider provider) {
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Lootr capture skipped: table={} source={} host={}",
                    Constants.LOG_TAG, table == null ? null : table.location(), source,
                    provider.getClass().getSimpleName());
        }
    }

    private static boolean markUnsupportedLogged(ResourceLocation table, String inventoryType) {
        if (LOGGED_UNSUPPORTED.size() >= MAX_LOGGED_UNSUPPORTED_CONTAINERS) {
            return false;
        }
        return LOGGED_UNSUPPORTED.add(new UnsupportedContainerKey(table, inventoryType));
    }

    private record UnsupportedContainerKey(ResourceLocation table, String inventoryType) {
    }
}
