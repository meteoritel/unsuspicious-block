package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.journal.tracking.event.LootTrackingEvents;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.LootSettlementTarget;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 拥有根生成的会话与作用域；未跟踪时仍执行生成，异常时不提交半成品。 */
public final class LootCapture {
    private LootCapture() {}

    /** 生成入口的宿主事实；刷拭可传入原始触发时间。 */
    public record Source(@Nullable ServerPlayer player, ResourceLocation table, LootSourceType type,
            BlockPos pos, @Nullable ResourceLocation block, long gameTime, long dayTime) {
        public Source(@Nullable ServerPlayer player, ResourceLocation table, LootSourceType type,
                ServerLevel level, BlockPos pos, @Nullable ResourceLocation block) {
            this(player, table, type, pos, block, level.getGameTime(), level.getDayTime());
        }
    }

    public static <T extends Iterable<ItemStack>> T capture(Source source, LootSettlementTarget target,
            Supplier<T> generator) {
        try (CaptureHandle handle = begin(source)) {
            T generated = handle.roll(generator);
            handle.complete(generated, target);
            return generated;
        }
    }

    /** 已确定最终结果的来源直接提交，不再次生成。 */
    public static void submitFinal(Source source, ItemStack stack, LootSettlementTarget target) {
        try (CaptureHandle handle = begin(source)) {
            handle.complete(List.of(stack), target);
        }
    }

    /** 扫描暂存预期战利品，等玩家领取时登记最近遇到。 */
    public static void stageScanned(Source source, ItemStack stack, LootSettlementTarget target) {
        try (CaptureHandle handle = beginTracking(source)) {
            handle.complete(stack, target);
        }
    }

    /** 仅供跨既有注入相位的 adapter 持有；close 只终止，不隐式提交。 */
    public static CaptureHandle begin(Source source) {
        LootTrackingContext parent = LootTrackingContextHolder.current();
        LootSession parentSession = LootTrackingContextHolder.currentSession();
        if (parent != null && parentSession != null && parent.player() == source.player()
                && parent.lootSource().equals(source.type()) && !parent.currentTableId().equals(source.table())) {
            return new CaptureHandle(new ActiveCapture(parentSession, parent.descend(source.table()), false));
        }
        return beginIndependent(source);
    }

    /** 平台注入只在已有根会话中追加子表，根表资格决定本次追踪。 */
    public static CaptureHandle beginInjectedChild(ServerPlayer player, ResourceLocation tableId) {
        LootTrackingContext parent = LootTrackingContextHolder.current();
        LootSession session = LootTrackingContextHolder.currentSession();
        if (session == null || parent == null || parent.player() != player
                || ArchaeologyJournalServerCatalog.blocksTraversal(player.server, parent.tableStack(), tableId)) {
            return new CaptureHandle(null);
        }
        return new CaptureHandle(new ActiveCapture(session, parent.descend(tableId), false));
    }

    /** 每份新库存独立提交，即使生成发生在另一份库存的回调中。 */
    public static CaptureHandle beginIndependent(Source source) {
        recordEncounter(source.player(), source.table());
        return beginTracking(source);
    }

    private static CaptureHandle beginTracking(Source source) {
        ServerPlayer player = source.player();
        if (player == null
                || !ArchaeologyJournalServerCatalog.tracked(player.server, source.table())
                || ArchaeologyJournalStateHolder.getState(player) == null) {
            return new CaptureHandle(null);
        }
        LootTrackingContext context = LootTrackingContext.root(player, source.table(), source.type(),
                source.gameTime(), source.dayTime(), source.pos(), source.block());
        return new CaptureHandle(new ActiveCapture(new LootSession(context), context, true));
    }

    /** 记录玩家领取已经生成的扫描来源。 */
    public static void recordEncounter(@Nullable ServerPlayer player, ResourceLocation tableId) {
        RecentLootTableService.record(player, tableId);
    }

    private record ActiveCapture(LootSession session, LootTrackingContext context, boolean root) {}

    /** 每个根入口独占一个句柄；嵌套表继续使用栈顶会话。 */
    public static final class CaptureHandle implements AutoCloseable {
        private final @Nullable ActiveCapture active;
        private boolean completed;
        private boolean closed;

        private CaptureHandle(@Nullable ActiveCapture active) {
            this.active = active;
        }

        public @Nullable LootTrackingContext context() { return active == null ? null : active.context(); }

        public <T> T roll(Supplier<T> generator) {
            requireOpen();
            try (var ignored = active == null ? LootTrackingContextHolder.suspend()
                    : LootTrackingContextHolder.open(active.session(), active.context())) {
                return generator.get();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void complete(Iterable<ItemStack> stacks, LootSettlementTarget target) {
            requireOpen();
            Map<String, Integer> counts = new LinkedHashMap<>();
            if (active != null
                    && (active.root() || ArchaeologyJournalServerCatalog.tracked(active.context().currentTableId()))) {
                for (ItemStack stack : stacks) {
                    if (stack.isEmpty()) continue;
                    LootResultSignature signature = resolveSignature(active, stack);
                    counts.merge(signature.toStoredKey(), stack.getCount(), Integer::sum);
                }
            }
            complete(counts, target);
        }

        public void complete(ItemStack stack, LootSettlementTarget target) { complete(List.of(stack), target); }

        public void complete(Map<String, Integer> counts, LootSettlementTarget target) {
            requireOpen();
            completed = true;
            if (active == null) return;
            if (active.root()) LootTrackingEvents.submit(active.session(), counts, target);
            else active.session().capture(active.context(), counts);
        }

        private static LootResultSignature resolveSignature(ActiveCapture capture, ItemStack stack) {
            if (!capture.root()) {
                LootResultSignature local = ArchaeologyLootRuntimeTracker.resolveSignature(
                        capture.context().currentTableId(), stack);
                if (local != null) return local;
            }
            for (ResourceLocation table : capture.session().discoveredTableIds()) {
                LootResultSignature signature = ArchaeologyLootRuntimeTracker.resolveSignature(table, stack);
                if (signature != null) return signature;
            }
            return LootResultSignature.plain(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        }

        private void requireOpen() {
            if (closed || completed) throw new IllegalStateException("Loot capture has already ended");
        }

        @Override
        public void close() { closed = true; }
    }
}
