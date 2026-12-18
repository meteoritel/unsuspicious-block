package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.ChildContextKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Slot;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildCallTrace;
import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Origin;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootContextAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootParamsAccess;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.storage.loot.LootTable;
import java.util.Objects;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootScope;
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
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.NativeInjection;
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
    public static ObjectArrayList<ItemStack> drawFull(LootTable source,
                                                      LootContext context, Operation<ObjectArrayList<ItemStack>> original) {
        var trial = BlackboxLootScope.calls();
        if (trial != null) {
            boolean direct = trial.direct();
            if (direct) record(trial, source, context, LootCallSite.Kind.MODIFIER_FULL);
            trial.enter(source, true);
            try {
                var result = original.call(context);
                if (direct) result.forEach(trial::emit);
                return result;
            } finally {
                trial.leave(source);
            }
        }
        if (BlackboxLootScope.active()) return original.call(context);
        var table = namedId(source);
        var trace = liveTrace();
        if (trace != null) {
            record(trace, source, context, LootCallSite.Kind.MODIFIER_FULL);
            var result = trackFull(table, context, original);
            result.forEach(trace::emit);
            return result;
        }
        boolean newDiscoveryScope = DISCOVER_TABLES.get() == null && supportedHost(source.getParamSet(), context);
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
        if (table == null) return original.call(context);

        LootSession session = LootTrackingContextHolder.currentSession();
        if (tracking != null && session != null && table.equals(tracking.currentTableId())
                && session.ledger().active() && session.ledger().matchesResources()) {
            return runFull(new Roll(tracking.tableStack(), session.ledger(), session, tracking, tracking.blackBoxSource()), context, original);
        }
        if (parent == null && (LootRuntimeObservation.enabled() || DISCOVER_TABLES.get() != null
                && ArchaeologyJournalServerCatalog.observesLoot(context.getLevel().getServer(), table))) {
            var ledger = new LootStackLedger(context.getLevel().getServer(), table);
            var result = runFull(new Roll(List.of(table), ledger, null, null, null), context, original);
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
        String owner = blackBoxSource(parent, caller.step, caller.context, table);
        if (child != null) {
            child = child.withBlackBoxSource(owner);
        }
        Roll nested = new Roll(path, parent.ledger, parent.session, child, owner);
        if (owner == null) {
            nested.nativeInjection = nativeInjection(parent, caller.step, context, table, true);
        }
        try (var ignored = LootTrackingContextHolder.open(parent.session, child)) {
            ObjectArrayList<ItemStack> result = runFull(nested, context, original);
            var modifier = caller.step == null ? null : caller.step.modifierId();
            if (modifier != null) {
                result.forEach(stack -> parent.ledger.attributeNativeModifier(stack, modifier));
            }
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
            boolean root = previous == null && (roll.session == null || roll.tracking == roll.session.rootContext());
            if (root) {
                roll.ledger.rootOutput(roll.last);
                if (DISCOVER_TABLES.get() != null
                        && ArchaeologyJournalServerCatalog.observesLoot(context.getLevel().getServer(), roll.table())) {
                    roll.ledger.observeRoot();
                }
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
        if (BlackboxLootScope.active()) {
            var active = (ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
            BlackboxLootScope.requireAllowed(active.unsuspiciousblock$rules().keySet());
            return original.call(table, loot, context);
        }
        Roll roll = CURRENT.get();
        if (roll == null || roll.suspended || !roll.ledger.active() || !roll.table().equals(table)
                || roll.tracking != LootTrackingContextHolder.current()) {
            return original.call(table, loot, context);
        }
        var manager = (ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        var dispatch = new Dispatch(context, List.copyOf(manager.unsuspiciousblock$rules().entrySet()),
                roll.ledger.beginDispatch(loot, Source.nativeLoot(roll.path, roll.blackBoxSource), roll.since, roll.nativeInjection));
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
        if (roll == null || BlackboxLootScope.active()) return original.call(modifier, loot, context);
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
        var server = context.getLevel().getServer();
        var query = context.getQueriedLootTableId();
        var origins = modifierId == null ? null : ArchaeologyJournalServerCatalog.outputOrigins(server, query, modifierId);
        ChildCallTrace trace = null;
        if (origins != null && origins.opaque()) {
            trace = new ChildCallTrace();
            trace.begin(new Slot(roll.table(), query, modifierId), context);
        }
        var step = new Step(modifierId, observe ? new ArrayList<>() : null, trace);
        host.step = step;
        boolean succeeded = false;
        try {
            ObjectArrayList<ItemStack> result = original.call(modifier, loot, context);
            Kind kind = modifierId == null ? Kind.UNRESOLVED_MODIFIER : Kind.MODIFIER;
            var inherited = new Source(kind, roll.path, modifierId, roll.blackBoxSource);
            if (trace != null && !trace.counts().isEmpty()) {
                var effect = trace.classify(before.originalStacks(), result);
                var calls = trace.recursive() ? trace.cyclicCalls() : trace.counts().keySet();
                ArchaeologyJournalServerCatalog.observeChildCalls(server, trace.slot(), calls, effect, Origin.RUNTIME, trace.recursive());
            }
            host.last = roll.ledger.advance(before, result, stack -> {
                if (origins == null || roll.blackBoxSource != null) {
                    return inherited;
                }
                return switch (origins.classify(stack)) {
                    case NORMAL -> inherited;
                    case SIMILAR -> new Source(kind, roll.path, modifierId, origins.owner());
                    case AMBIGUOUS -> new Source(Kind.AMBIGUOUS, roll.path, modifierId, null);
                };
            });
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
        var source = new Source(Kind.OUT_OF_BAND, roll.path, null, roll.blackBoxSource);
        roll.last = roll.ledger.advance(before, output, ignored -> source);
        var delta = roll.last == null ? null : roll.last.mutation();
        if (delta != null && delta.changed()) {
            LootRuntimeObservation.publish(new LootRuntimeObservation.DispatchDelta(
                    roll.table(), context.getQueriedLootTableId(), delta));
        }
    }

    /** 公共 NestedLootTable 已切换父表上下文时，平台 raw 直接透传。 */
    public static void drawRaw(LootTable source, LootContext context, Consumer<ItemStack> output,
                               Operation<Void> original) {
        var trial = BlackboxLootScope.calls();
        if (trial != null) {
            if (trial.consumeBody(source)) {
                original.call(context, output);
                return;
            }
            var sink = trial.direct() ? observeRaw(trial, source, context, output) : output;
            trial.enter(source, false);
            try {
                original.call(context, sink);
            } finally {
                trial.leave(source);
            }
            return;
        }
        if (BlackboxLootScope.active()) {
            original.call(context, output);
            return;
        }
        var table = namedId(source);
        var trace = liveTrace();
        var sink = trace == null ? output : observeRaw(trace, source, context, output);
        trackRaw(table, context, sink, original);
        if (table != null && DISCOVER_TABLES.get() != null
                && !context.hasParam(LootContextParams.DAMAGE_SOURCE)) {
            ArchaeologyJournalServerCatalog.recordRuntimeEncounter(context.getLevel().getServer(), table);
        }
    }

    private static @Nullable ChildCallTrace liveTrace() {
        var roll = CURRENT.get();
        if (roll == null || roll.suspended || roll.dispatch == null || roll.dispatch.step == null
                || roll.tracking != LootTrackingContextHolder.current()) return null;
        return roll.dispatch.step.trace();
    }

    private static Consumer<ItemStack> observeRaw(ChildCallTrace trace, LootTable table, LootContext context,
                                                   Consumer<ItemStack> output) {
        if (output instanceof StackSplitter splitter) {
            record(trace, table, context, LootCallSite.Kind.MODIFIER_SPLIT_RAW);
            return splitter.observed(trace);
        }
        record(trace, table, context, LootCallSite.Kind.MODIFIER_RAW);
        return stack -> {
            trace.emit(stack);
            output.accept(stack);
        };
    }

    // NeoForge 在注册时才写入 ID，匿名表的字段仍为空。
    private static @Nullable ResourceLocation namedId(LootTable table) {
        var id = table.getLootTableId();
        return BuiltInLootTables.EMPTY.location().equals(id) ? null : id;
    }

    private static void record(ChildCallTrace trace, LootTable table, LootContext context, LootCallSite.Kind mode) {
        var id = namedId(table);
        var registries = context.getLevel().getServer().reloadableRegistries();
        if (id == null || registries.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id)) != table) {
            trace.record(null);
            return;
        }
        var key = new ChildCallKey(id, mode, contextKey(trace.parent(), context));
        trace.record(key);
        if (trace.recursive() && BlackboxLootScope.active()) throw new ChildCallTrace.Recursion();
    }

    private static ChildContextKey contextKey(LootContext parent, LootContext child) {
        if (parent == child) return ChildContextKey.INHERITED;
        var before = ((LootContextAccess) parent).unsuspiciousblock$params();
        var after = ((LootContextAccess) child).unsuspiciousblock$params();
        if (before.getLevel() != after.getLevel()) return ChildContextKey.UNREPRESENTABLE;
        if (before.getLuck() != after.getLuck()) return ChildContextKey.CHANGED_LUCK;
        if (before != after) {
            var left = ((LootParamsAccess) before).unsuspiciousblock$params();
            var right = ((LootParamsAccess) after).unsuspiciousblock$params();
            if (!left.keySet().equals(right.keySet())) return ChildContextKey.UNREPRESENTABLE;
            for (var parameter : left.keySet()) {
                if (parameter == LootContextParams.TOOL) {
                    if (!ItemStack.matches(before.getParameter(LootContextParams.TOOL), after.getParameter(LootContextParams.TOOL))) {
                        return ChildContextKey.CHANGED_TOOL;
                    }
                } else if (!Objects.equals(left.get(parameter), right.get(parameter))) {
                    return parameter == LootContextParams.ORIGIN ? ChildContextKey.CHANGED_ORIGIN : ChildContextKey.UNREPRESENTABLE;
                }
            }
        }
        var query = child.getQueriedLootTableId();
        if (query.equals(parent.getQueriedLootTableId())) return ChildContextKey.INHERITED;
        return query.equals(Services.PLATFORM.initialLootQueryId()) ? ChildContextKey.CHILD_QUERY : ChildContextKey.UNREPRESENTABLE;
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
        String owner = blackBoxSource(roll, caller.step, caller.context, table);
        var injection = owner == null ? nativeInjection(roll, caller.step, context, table, false) : null;
        var modifier = caller.step == null ? null : caller.step.modifierId();
        Consumer<ItemStack> classifiedOutput = modifier == null ? output : stack -> {
            if (injection != null) roll.ledger.classifyNativeInjection(stack, injection);
            roll.ledger.attributeNativeModifier(stack, modifier);
            output.accept(stack);
        };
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
                    LootCapture.captureChildItems(roll.session, child.withBlackBoxSource(owner), call, classifiedOutput,
                            sink -> original.call(context, sink));
                    addStepCall(caller, call);
                }
            } else if (roll.ledger.beginChild(roll.path, table)) {
                List<ResourceLocation> path = new ArrayList<>(roll.path);
                path.add(table);
                var source = Source.nativeLoot(path, owner);
                long since = roll.ledger.revision();
                original.call(context, (Consumer<ItemStack>) stack -> {
                    roll.ledger.capture(stack, source, since);
                    classifiedOutput.accept(stack);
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

    private static @Nullable String blackBoxSource(Roll roll, @Nullable Step step,
                                                   LootContext context, @Nullable ResourceLocation child) {
        if (roll.blackBoxSource != null || step == null || step.modifierId() == null || child == null) {
            return roll.blackBoxSource;
        }
        return ArchaeologyJournalServerCatalog.blackBoxOwner(context.getLevel().getServer(), context.getQueriedLootTableId(),
                step.modifierId(), child);
    }

    private static @Nullable NativeInjection nativeInjection(Roll roll, @Nullable Step step, LootContext context,
                                                            @Nullable ResourceLocation child, boolean full) {
        if (child == null || step == null || step.modifierId() == null) {
            return null;
        }
        return ArchaeologyJournalServerCatalog.nativeInjection(context.getLevel().getServer(), roll.table(),
                step.modifierId(), child, full);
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
        if (!BlackboxLootScope.active() && (roll == null || roll.suspended || !roll.ledger.active())) {
            return original.call(level, output);
        }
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
        private final @Nullable String blackBoxSource;
        private @Nullable NativeInjection nativeInjection;
        private @Nullable Dispatch dispatch;
        private @Nullable Boundary last;
        private boolean suspended;

        private Roll(List<ResourceLocation> path, LootStackLedger ledger, @Nullable LootSession session,
                     @Nullable LootTrackingContext tracking, @Nullable String blackBoxSource) {
            this.path = path;
            this.ledger = ledger;
            this.session = session;
            this.tracking = tracking;
            this.since = ledger.revision();
            this.blackBoxSource = blackBoxSource;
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

    private record Step(@Nullable ResourceLocation modifierId, @Nullable List<ChildCall> calls,
                        @Nullable ChildCallTrace trace) {}

    private static final class StackSplitter implements Consumer<ItemStack> {
        private static final ThreadLocal<Emission> EMITTING = new ThreadLocal<>();
        private final Consumer<ItemStack> output;
        private final Consumer<ItemStack> splitter;
        private @Nullable ChildCallTrace trace;

        private Consumer<ItemStack> observed(ChildCallTrace observer) {
            return stack -> {
                trace = observer;
                try {
                    accept(stack);
                } finally {
                    trace = null;
                }
            };
        }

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
            if (trace != null) trace.emit(part);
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
