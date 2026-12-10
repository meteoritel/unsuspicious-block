package com.meteorite.unsuspiciousblock.core.plugin.lootr;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.journal.tracking.GeneratedLootInventory;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture.CaptureHandle;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.LootSettlementTarget.Deferred;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.PendingTarget;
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
import noobanidus.mods.lootr.common.api.data.ILootrInfoProvider;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** 接入 Lootr 的一次实际抽取，并以最终库存完成笔记发现。 */
@SuppressWarnings("UnstableApiUsage")
public final class LootrTrackingBridge {
    private LootrTrackingBridge() {
    }

    /** 引用库存等非抽取路径由 Lootr 直接处理。 */
    public static @Nullable CaptureHandle prepare(ILootrInfoProvider provider, Player player,
                                                  ResourceKey<LootTable> table, LootSourceType source) {
        if (!(player instanceof ServerPlayer serverPlayer) || !(provider.getInfoLevel() instanceof ServerLevel level)
                || provider.isInfoReferenceInventory()) {
            if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Lootr capture skipped: table={} source={} host={}",
                        Constants.LOG_TAG, table.location(), source, provider.getClass().getSimpleName());
            }
            return null;
        }
        Object host = provider instanceof BlockEntity ? provider : provider.getInfoContainer();
        ResourceLocation block = host instanceof BlockEntity blockEntity
                ? BuiltInRegistries.BLOCK.getKey(blockEntity.getBlockState().getBlock()) : null;
        var pos = provider.getInfoPos();
        CaptureHandle capture = LootCapture.beginIndependent(new LootCapture.Source(
                serverPlayer, table.location(), source, level, pos, block));
        if (Constants.LOOT_TRACE_ENABLED) {
            var context = capture.context();
            Constants.LOG.info("{}Lootr roll: trace={} table={} source={} pos={} captured={}",
                    Constants.LOG_TAG, context == null ? 0L : context.traceId(), table.location(),
                    source, pos, context != null);
        }
        return capture;
    }

    /** 读取 Lootr 已经完成筛选和写槽的实际物品。 */
    public static void complete(@Nullable CaptureHandle capture, Container inventory) {
        if (capture == null) return;
        var context = capture.context();
        if (context == null) return;
        if (!(inventory instanceof GeneratedLootInventory tracked)) {
            String inventoryType = inventory == null ? "null" : inventory.getClass().getName();
            if (ArchaeologyJournalServerCatalog.markLootrUnavailableLogged(context.rootTableId(), inventoryType)) {
                Constants.LOG.warn("{}Lootr tracking unavailable: trace={} table={} pos={} inventory_type={}",
                        Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.pos(), inventoryType);
            } else if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Lootr tracking unavailable: trace={} table={} pos={} inventory_type={}",
                        Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.pos(), inventoryType);
            }
            return;
        }
        List<ItemStack> stacks = new ArrayList<>();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty()) stacks.add(stack);
        }
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Lootr filled: trace={} table={} pos={} stacks={}",
                    Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.pos(), stacks.size());
        }
        capture.complete(stacks, new Deferred(new PendingTarget.Inventory(tracked)));
    }
}
