package com.meteorite.unsuspiciousblock.platform.loot;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.ChildCall;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootSession;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootStackLedger;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootStackLedger.Boundary;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootStackLedger.Kind;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootStackLedger.Source;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootTrackingContext;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootTrackingContextHolder;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 用真实 NeoForge 调用栈关联逐条修改器、子表 raw 入口和完整调度。 */
public final class NeoForgeLootTracking {
    private static final ThreadLocal<Roll> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> DISCOVER_TABLES = new ThreadLocal<>();

    private NeoForgeLootTracking() {}

    /** 在 raw 之前建立完整抽取帧，避免将它自身的 raw 误判为 GLM 子表调用。 */
    public static ObjectArrayList<ItemStack> drawFull(@Nullable ResourceLocation table, LootContextParamSet parameters,
                                                      LootContext context, Operation<ObjectArrayList<ItemStack>> original) {
        boolean newDiscoveryScope = DISCOVER_TABLES.get() == null && supportedHost(parameters, context);
        if (!newDiscoveryScope) {
            return trackFull(table, context, original);
        }
        DISCOVER_TABLES.set(true);
        try {
            return trackFull(table, context, original);
        } finally {
            DISCOVER_TABLES.remove();
        }
    }

    private static boolean supportedHost(LootContextParamSet parameters, LootContext context) {
        if (context.hasParam(LootContextParams.DAMAGE_SOURCE)) {
            return false;
        }
        var tracking = LootTrackingContextHolder.current();
        if (tracking != null) {
            return LootCapture.supportsTableDiscovery(tracking.lootSource());
        }
        if (context.getParamOrNull(LootContextParams.THIS_ENTITY) instanceof FishingHook) {
            return true;
        }
        return (parameters == LootContextParamSets.CHEST || parameters == LootContextParamSets.ARCHAEOLOGY)
                && context.hasParam(LootContextParams.ORIGIN) && !context.hasParam(LootContextParams.TOOL);
    }

    private static ObjectArrayList<ItemStack> trackFull(@Nullable ResourceLocation table, LootContext context,
                                                        Operation<ObjectArrayList<ItemStack>> original) {
        Roll parent = CURRENT.get();
        if (parent != null && parent.suspended) return original.call(context);
        LootTrackingContext tracking = LootTrackingContextHolder.current();
        Dispatch caller = parent != null && parent.tracking == tracking ? parent.dispatch : null;
        if (caller != null) return drawFullChild(parent, caller, table, context, original);
        if (table == null || BuiltInLootTables.EMPTY.location().equals(table)) return original.call(context);

        LootSession session = LootTrackingContextHolder.currentSession();
        if (tracking != null && session != null && table.equals(tracking.currentTableId())
                && session.ledger().active() && session.ledger().matchesResources()) {
            return runFull(new Roll(tracking.tableStack(), session.ledger(), session, tracking), context, original);
        }
        if (parent == null && LootRuntimeObservation.enabled()) {
            var ledger = new LootStackLedger(context.getLevel().getServer(), table);
            var result = runFull(new Roll(List.of(table), ledger, null, null), context, original);
            ledger.publishDiscoveries();
            return result;
        }
        return original.call(context);
    }

    private static ObjectArrayList<ItemStack> drawFullChild(Roll parent, Dispatch caller,
                                                            @Nullable ResourceLocation table, LootContext context,
                                                            Operation<ObjectArrayList<ItemStack>> original) {
        LootTrackingContext child = parent.session == null || parent.tracking == null ? null
                : parent.session.child(parent.tracking, table);
        boolean admitted = parent.session == null ? parent.ledger.beginChild(parent.path, table) : child != null;
        if (!admitted) {
            parent.suspended = true;
            try (var ignored = LootTrackingContextHolder.suspend()) {
                return original.call(context);
            } finally {
                parent.suspended = false;
            }
        }

        List<ResourceLocation> path = new ArrayList<>(parent.path);
        path.add(table);
        Roll nested = new Roll(path, parent.ledger, parent.session, child);
        try (var ignored = LootTrackingContextHolder.open(parent.session, child)) {
            ObjectArrayList<ItemStack> result = runFull(nested, context, original);
            recordCall(parent, caller, table, context, true);
            return result;
        }
    }

    private static ObjectArrayList<ItemStack> runFull(Roll roll, LootContext context,
                                                      Operation<ObjectArrayList<ItemStack>> original) {
        Roll previous = CURRENT.get();
        CURRENT.set(roll);
        boolean succeeded = false;
        try {
            ObjectArrayList<ItemStack> result = original.call(context);
            // 完整入口可能还有独立于 CommonHooks 的返回注入。
            if (roll.last != null) finishOutside(roll, context, result, roll.last);
            if (roll.session != null && roll.tracking == roll.session.rootContext()) {
                roll.ledger.rootOutput(roll.last);
            }
            succeeded = true;
            return result;
        } finally {
            if (!succeeded) roll.ledger.fail();
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    /** 固定当代调度次序，并在 CommonHooks 的返回注入之后收口。 */
    public static ObjectArrayList<ItemStack> dispatch(@Nullable ResourceLocation table, ObjectArrayList<ItemStack> loot,
                                                      LootContext context, Operation<ObjectArrayList<ItemStack>> original) {
        Roll roll = CURRENT.get();
        if (roll == null || roll.suspended || !roll.ledger.active() || !roll.table().equals(table)
                || roll.tracking != LootTrackingContextHolder.current()) {
            return original.call(table, loot, context);
        }
        var manager = (ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        var dispatch = new Dispatch(context, List.copyOf(manager.unsuspiciousblock$rules().entrySet()),
                roll.ledger.beginDispatch(loot, Source.nativeLoot(roll.path), roll.since));
        Dispatch previous = roll.dispatch;
        roll.dispatch = dispatch;
        try {
            ObjectArrayList<ItemStack> result = original.call(table, loot, context);
            finishOutside(roll, context, result, dispatch.last);
            return result;
        } finally {
            roll.dispatch = previous;
        }
    }

    /** 非观测态只读取一次 ThreadLocal，观测时按实际序位和实例共同定位。 */
    public static ObjectArrayList<ItemStack> apply(IGlobalLootModifier modifier, ObjectArrayList<ItemStack> loot,
                                                   LootContext context, Operation<ObjectArrayList<ItemStack>> original) {
        Roll roll = CURRENT.get();
        if (roll == null) return original.call(modifier, loot, context);
        Dispatch host = roll.dispatch;
        if (host == null || roll.suspended || host.context != context || host.step != null || !roll.ledger.beginModifier()) {
            return original.call(modifier, loot, context);
        }
        int index = host.index++;
        var slot = index < host.slots.size() ? host.slots.get(index) : null;
        ResourceLocation modifierId = slot != null && slot.getValue() == modifier ? slot.getKey() : null;
        finishOutside(roll, context, loot, host.last);
        Boundary before = roll.last;
        if (before == null) return original.call(modifier, loot, context);

        boolean observe = LootRuntimeObservation.enabled();
        var step = new Step(modifierId, observe ? new ArrayList<>() : null);
        host.step = step;
        boolean succeeded = false;
        try {
            ObjectArrayList<ItemStack> result = original.call(modifier, loot, context);
            Kind kind = modifierId == null ? Kind.UNRESOLVED_MODIFIER : Kind.MODIFIER;
            host.last = roll.ledger.advance(before, result, new Source(kind, roll.path, modifierId));
            if (step.calls() != null && host.last != null && host.last.mutation() != null) {
                LootRuntimeObservation.publish(new LootRuntimeObservation.Step(roll.table(), context.getQueriedLootTableId(),
                        index, modifierId, modifierId == null, host.last.mutation(), step.calls()));
            }
            succeeded = true;
            return result;
        } finally {
            host.step = null;
            if (!succeeded) roll.ledger.fail();
        }
    }

    private static void finishOutside(Roll roll, LootContext context, ObjectArrayList<ItemStack> output,
                                      @Nullable Boundary before) {
        roll.last = roll.ledger.advance(before, output, new Source(Kind.OUT_OF_BAND, roll.path, null));
        var delta = roll.last == null ? null : roll.last.mutation();
        if (delta != null && delta.changed()) {
            LootRuntimeObservation.publish(new LootRuntimeObservation.DispatchDelta(
                    roll.table(), context.getQueriedLootTableId(), delta));
        }
    }

    /** 公共 NestedLootTable 已切换父表上下文时，平台 raw 直接透传。 */
    public static void drawRaw(@Nullable ResourceLocation table, LootContext context, Consumer<ItemStack> output,
                               Operation<Void> original) {
        trackRaw(table, context, output, original);
        if (table != null && !BuiltInLootTables.EMPTY.location().equals(table) && DISCOVER_TABLES.get() != null
                && !context.hasParam(LootContextParams.DAMAGE_SOURCE)) {
            ArchaeologyJournalServerCatalog.recordRuntimeEncounter(context.getLevel().getServer(), table);
        }
    }

    private static void trackRaw(@Nullable ResourceLocation table, LootContext context, Consumer<ItemStack> output,
                                 Operation<Void> original) {
        Roll roll = CURRENT.get();
        if (roll == null || roll.suspended || roll.dispatch == null
                || roll.tracking != LootTrackingContextHolder.current()) {
            original.call(context, output);
            return;
        }
        Dispatch caller = roll.dispatch;
        roll.dispatch = null;
        boolean succeeded = false;
        try {
            if (roll.session != null && roll.tracking != null) {
                LootTrackingContext child = roll.session.child(roll.tracking, table);
                if (child == null) {
                    try (var ignored = LootTrackingContextHolder.suspend()) {
                        original.call(context, output);
                    }
                } else {
                    ChildCall call = childCall(roll, caller, child.currentTableId(), context, false);
                    LootCapture.captureChildItems(roll.session, child, call, output,
                            sink -> original.call(context, sink));
                    addStepCall(caller, call);
                }
            } else if (roll.ledger.beginChild(roll.path, table)) {
                List<ResourceLocation> path = new ArrayList<>(roll.path);
                path.add(table);
                var source = Source.nativeLoot(path);
                long since = roll.ledger.revision();
                original.call(context, (Consumer<ItemStack>) stack -> {
                    roll.ledger.capture(stack, source, since);
                    output.accept(stack);
                });
                recordCall(roll, caller, table, context, false);
            } else {
                original.call(context, output);
            }
            succeeded = true;
        } finally {
            roll.dispatch = caller;
            if (!succeeded) roll.ledger.fail();
        }
    }

    private static ChildCall childCall(Roll roll, Dispatch caller, ResourceLocation table,
                                       LootContext context, boolean full) {
        Step step = caller.step;
        ResourceLocation modifier = step == null ? null : step.modifierId();
        return new ChildCall(roll.table(), context.getQueriedLootTableId(), table, full, false,
                modifier, step != null && modifier == null);
    }

    private static void recordCall(Roll roll, Dispatch caller, ResourceLocation table,
                                   LootContext context, boolean full) {
        ChildCall call = childCall(roll, caller, table, context, full);
        roll.ledger.recordCall(call);
        addStepCall(caller, call);
    }

    private static void addStepCall(Dispatch caller, ChildCall call) {
        if (caller.step != null && caller.step.calls() != null) caller.step.calls().add(call);
    }

    /** 让原版拆栈器继续负责特性过滤，只观察实际送出的副本。 */
    public static Consumer<ItemStack> stackSplitter(ServerLevel level, Consumer<ItemStack> output,
                                                      Operation<Consumer<ItemStack>> original) {
        Roll roll = CURRENT.get();
        if (roll == null || roll.suspended || !roll.ledger.active()) return original.call(level, output);
        return new StackSplitter(level, output, original);
    }

    /** 容器洗牌拆分会消耗原栈数量，按明确的原栈与新栈关系移动份额。 */
    public static ItemStack splitForContainer(ItemStack stack, int count, Operation<ItemStack> original) {
        ItemStack part = original.call(stack, count);
        var session = LootTrackingContextHolder.currentSession();
        if (session != null) session.ledger().transferSplit(stack, part);
        return part;
    }

    private static final class Roll {
        private final List<ResourceLocation> path;
        private final LootStackLedger ledger;
        private final @Nullable LootSession session;
        private final @Nullable LootTrackingContext tracking;
        private final long since;
        private @Nullable Dispatch dispatch;
        private @Nullable Boundary last;
        private boolean suspended;

        private Roll(List<ResourceLocation> path, LootStackLedger ledger, @Nullable LootSession session,
                     @Nullable LootTrackingContext tracking) {
            this.path = path;
            this.ledger = ledger;
            this.session = session;
            this.tracking = tracking;
            this.since = ledger.revision();
        }

        private ResourceLocation table() { return path.getLast(); }
    }

    private static final class Dispatch {
        private final LootContext context;
        private final List<Map.Entry<ResourceLocation, IGlobalLootModifier>> slots;
        private @Nullable Boundary last;
        private @Nullable Step step;
        private int index;

        private Dispatch(LootContext context, List<Map.Entry<ResourceLocation, IGlobalLootModifier>> slots,
                         @Nullable Boundary last) {
            this.context = context;
            this.slots = slots;
            this.last = last;
        }
    }

    private record Step(@Nullable ResourceLocation modifierId, @Nullable List<ChildCall> calls) {}

    private static final class StackSplitter implements Consumer<ItemStack> {
        private static final ThreadLocal<Emission> EMITTING = new ThreadLocal<>();
        private final Consumer<ItemStack> output;
        private final Consumer<ItemStack> splitter;

        private StackSplitter(ServerLevel level, Consumer<ItemStack> output,
                              Operation<Consumer<ItemStack>> original) {
            this.output = output;
            this.splitter = original.call(level, (Consumer<ItemStack>) this::emit);
        }

        @Override
        public void accept(ItemStack stack) {
            Emission previous = EMITTING.get();
            Roll roll = CURRENT.get();
            if (roll == null || roll.suspended || !roll.ledger.active()) EMITTING.remove();
            else EMITTING.set(new Emission(this, roll.ledger, stack));
            try {
                splitter.accept(stack);
            } finally {
                if (previous == null) EMITTING.remove();
                else EMITTING.set(previous);
            }
        }

        private void emit(ItemStack part) {
            Emission current = EMITTING.get();
            if (current != null && current.splitter == this) {
                current.ledger.transferSlice(current.stack, part, current.offset);
                current.offset += part.getCount();
            }
            output.accept(part);
        }
    }

    private static final class Emission {
        private final StackSplitter splitter;
        private final LootStackLedger ledger;
        private final ItemStack stack;
        private int offset;

        private Emission(StackSplitter splitter, LootStackLedger ledger, ItemStack stack) {
            this.splitter = splitter;
            this.ledger = ledger;
            this.stack = stack;
        }
    }
}
