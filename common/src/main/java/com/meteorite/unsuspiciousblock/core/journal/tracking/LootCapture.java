package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.ChildCall;
import com.meteorite.unsuspiciousblock.core.journal.tracking.event.LootTrackingEvents;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.LootSettlementTarget;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.PendingTarget;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;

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

    /** 在扫描实际抽取时保留来源，等领取时登记最近遇到。 */
    public static CaptureHandle beginScan(Source source) {
        return beginTracking(source);
    }

    /** 仅供跨既有注入相位的 adapter 持有；close 只终止，不隐式提交。 */
    public static CaptureHandle begin(Source source) {
        LootTrackingContext parent = LootTrackingContextHolder.current();
        LootSession parentSession = LootTrackingContextHolder.currentSession();
        if (parent != null && parentSession != null && parent.player() == source.player()
                && parent.lootSource().equals(source.type()) && !parent.currentTableId().equals(source.table())) {
            var child = parentSession.child(parent, source.table());
            return new CaptureHandle(child == null ? null : new ActiveCapture(parentSession, child, false));
        }
        return beginIndependent(source);
    }

    /** 公共原生入口在调用 raw 前压入子表，上游平台可据此跳过同一入口。 */
    public static void captureChildItems(ResourceLocation tableId, Consumer<ItemStack> output,
                                         Consumer<Consumer<ItemStack>> roll) {
        LootTrackingContext parent = LootTrackingContextHolder.current();
        var session = LootTrackingContextHolder.currentSession();
        if (parent == null || session == null) {
            roll.accept(output);
            return;
        }
        var child = session.child(parent, tableId);
        if (child == null) {
            try (var ignored = LootTrackingContextHolder.suspend()) {
                roll.accept(output);
            }
            return;
        }
        captureChildItems(session, child,
                new ChildCall(parent.currentTableId(), null, tableId, false, true, null, false), output, roll);
    }

    /** 用调用方拥有的子表作用域向 Consumer 传递栈身份，包含随后发生的拆栈。 */
    public static void captureChildItems(LootSession session, LootTrackingContext child, ChildCall call,
                                         Consumer<ItemStack> output, Consumer<Consumer<ItemStack>> roll) {
        var ledger = session.ledger();
        long since = ledger.revision();
        var source = LootStackLedger.Source.nativeLoot(child.tableStack(), child.blackBoxSource());
        boolean succeeded = false;
        try (var ignored = LootTrackingContextHolder.open(session, child)) {
            roll.accept(stack -> {
                ledger.capture(stack, source, since);
                output.accept(stack);
            });
            ledger.recordCall(call);
            succeeded = true;
        } finally {
            if (!succeeded) ledger.fail();
        }
    }

    /** 每份新库存独立提交，即使生成发生在另一份库存的回调中。 */
    public static CaptureHandle beginIndependent(Source source) {
        var player = source.player();
        recordEncounter(player, source.table());
        if (player != null && supportsTableDiscovery(source.type())) {
            ArchaeologyJournalServerCatalog.recordRuntimeEncounter(player.server, source.table());
        }
        return beginTracking(source);
    }

    /** 运行期预热覆盖具备目录玩法宿主的抽取入口。 */
    public static boolean supportsTableDiscovery(LootSourceType source) {
        return source == LootSourceType.LOOT_CONTAINER || source == LootSourceType.ARCHAEOLOGY
                || source == LootSourceType.FISHING || source == LootSourceType.PANNING;
    }

    private static CaptureHandle beginTracking(Source source) {
        ServerPlayer player = source.player();
        if (player == null
                || !ArchaeologyJournalServerCatalog.tracked(player.server, source.table())
                || ArchaeologyJournalStateHolder.getState(player) == null) {
            if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Loot capture inactive: table={} source={} pos={} player={}",
                        Constants.LOG_TAG, source.table(), source.type(), source.pos(),
                        player == null ? null : player.getUUID());
            }
            return new CaptureHandle(null);
        }
        LootTrackingContext context = LootTrackingContext.root(player, source.table(), source.type(),
                source.gameTime(), source.dayTime(), source.pos(), source.block());
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Loot capture started: trace={} table={} source={} pos={} player={}",
                    Constants.LOG_TAG, context.traceId(), source.table(), source.type(), source.pos(), player.getUUID());
        }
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
        private final long since;
        private boolean completed;
        private boolean closed;

        private CaptureHandle(@Nullable ActiveCapture active) {
            this.active = active;
            this.since = active == null ? 0 : active.session().ledger().revision();
        }

        public @Nullable LootTrackingContext context() { return active == null ? null : active.context(); }

        public <T> T roll(Supplier<T> generator) {
            requireOpen();
            try (var ignored = active == null ? LootTrackingContextHolder.suspend()
                    : LootTrackingContextHolder.open(active.session(), active.context())) {
                return generator.get();
            } catch (RuntimeException | Error failure) {
                if (active != null) active.session().ledger().fail();
                close();
                throw failure;
            }
        }

        /** 对象入口保留实际栈引用，避免同组件重建时被签名提前合并。 */
        public void complete(Iterable<ItemStack> stacks, LootSettlementTarget target) {
            requireOpen();
            completed = true;
            if (active == null) return;
            if (active.root()) {
                LootTrackingEvents.submit(active.session(), stacks, target);
            } else {
                var ledger = active.session().ledger();
                var source = LootStackLedger.Source.nativeLoot(active.context().tableStack(), active.context().blackBoxSource());
                for (ItemStack stack : stacks) ledger.capture(stack, source, since);
            }
        }

        public void complete(ItemStack stack, LootSettlementTarget target) { complete(List.of(stack), target); }

        /** 已具备真实容器的入口从最终槽位结算，其他计数提交只归属根表。 */
        public void complete(Map<String, Integer> counts, LootSettlementTarget target) {
            requireOpen();
            if (active != null && active.root()
                    && target instanceof LootSettlementTarget.Deferred(PendingTarget.TrackedContainer(var container))) {
                complete(() -> IntStream.range(0, container.getContainerSize()).mapToObj(container::getItem).iterator(),
                        target);
                return;
            }
            completed = true;
            if (active != null && active.root()) LootTrackingEvents.submit(active.session(), counts, target);
        }


        private void requireOpen() {
            if (closed || completed) throw new IllegalStateException("Loot capture has already ended");
        }

        @Override
        public void close() { closed = true; }
    }
}
