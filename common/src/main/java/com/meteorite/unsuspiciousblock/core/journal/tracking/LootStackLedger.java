package com.meteorite.unsuspiciousblock.core.journal.tracking;

import java.util.function.Function;
import java.util.LinkedHashMap;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.ChildCall;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.Limit;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.MutationSummary;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.NativeInjection;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.NativePathReadability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一次抽取内的栈身份与份额。平台边界共用账本，诊断模式也可独立持有。 */
public final class LootStackLedger {
    private static final int MAX_MODIFIER_STEPS = 1024;
    private static final int MAX_STACK_REFERENCES = 4096;
    private static final int MAX_TABLE_DEPTH = 32;
    private static final int MAX_CHILD_CALLS = 1024;
    private static final Source UNKNOWN = new Source(Kind.UNKNOWN_RUNTIME, List.of(), null, null);

    private static final Source AMBIGUOUS = new Source(Kind.AMBIGUOUS, List.of(), null, null);

    private final ResourceLocation root;
    private final MinecraftServer server;
    private final long generation;
    private final long traceId;
    private final Map<ItemStack, StackLedger> stacks = new IdentityHashMap<>();
    private final Set<ChildCall> calls = new LinkedHashSet<>();
    private long revision;
    private int modifierSteps;
    private int childCalls;
    private boolean truncated;
    private boolean failed;
    private @Nullable Boundary rootOutput;

    public LootStackLedger(MinecraftServer server, ResourceLocation root) {
        this(server, root, LootTrackingContext.nextTraceId());
    }

    public LootStackLedger(MinecraftServer server, ResourceLocation root, long traceId) {
        this.server = server;
        this.root = root;
        this.generation = ArchaeologyJournalServerCatalog.currentGenerationId();
        this.traceId = traceId;
    }

    /** 过期资源的栈和目录不应跨代关联。 */
    public boolean matchesResources() {
        return ArchaeologyJournalServerCatalog.matchesTrackingGeneration(server, generation);
    }

    /** 诊断独立抽取也可在目录完成前采集画像。 */
    public boolean active() {
        return !truncated && !failed;
    }

    /** 若第三方捕获内部异常并继续执行，也不提交该次抽取的半成品。 */
    public void fail() {
        failed = true;
    }

    public boolean failed() {
        return failed;
    }

    /** 每次 apply 占用一步，包括条件未命中或序位无法解析的情况。 */
    public boolean beginModifier() {
        if (active() && ++modifierSteps > MAX_MODIFIER_STEPS) truncate(Limit.MODIFIER_STEPS);
        return active();
    }

    /** 只检查真实调用路径和预算，不查询静态引用。 */
    public boolean beginChild(List<ResourceLocation> path, @Nullable ResourceLocation table) {
        if (!active() || table == null || BuiltInLootTables.EMPTY.location().equals(table)
                || path.contains(table)) return false;
        if (path.size() >= MAX_TABLE_DEPTH) truncate(Limit.TABLE_DEPTH);
        else if (++childCalls > MAX_CHILD_CALLS) truncate(Limit.CHILD_CALLS);
        return active();
    }

    public long revision() {
        return revision;
    }

    /** 在 Consumer 执行前登记，以便已知拆栈边界能找到原栈份额。 */
    public void capture(ItemStack stack, Source source, long since) {
        if (!active() || stack.isEmpty()) return;
        StackLedger prior = stacks.get(stack);
        StackLedger inherited = prior != null && prior.revision() > since ? prior : null;
        save(stack, inherit(stack, inherited, source));
    }

    /** 只为实际来自该子表原生路径的输出应用路径可读性。 */
    public void classifyNativeInjection(ItemStack stack, NativeInjection injection) {
        var prior = stacks.get(stack);
        var readability = injection.unreadableOutputs().get(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        if (prior == null || readability == null) {
            return;
        }
        List<Share> shares = new ArrayList<>();
        for (var share : prior.shares()) {
            var source = share.source();
            if (source.kind() == Kind.CHILD_TABLE && source.blackBoxSource() == null) {
                source = readability == NativePathReadability.MIXED ? AMBIGUOUS
                        : new Source(source.kind(), source.path(), source.modifierId(), injection.owner());
            }
            shares.add(new Share(source, share.count()));
        }
        save(stack, state(stack, shares, prior.transformation()));
    }

    /** 给可解析注入的子表产物补齐修改器来源，供实机来源组取同抽并集。 */
    public void attributeNativeModifier(ItemStack stack, ResourceLocation modifier) {
        var prior = stacks.get(stack);
        if (prior == null) return;
        var shares = new ArrayList<Share>(prior.shares().size());
        boolean changed = false;
        for (var share : prior.shares()) {
            var source = share.source();
            if (source.kind() == Kind.CHILD_TABLE && source.modifierId() == null) {
                source = new Source(source.kind(), source.path(), modifier, source.blackBoxSource());
                changed = true;
            }
            shares.add(new Share(source, share.count()));
        }
        if (changed) save(stack, state(stack, shares, prior.transformation()));
    }

    /** 保留实际调用事实，统一在抽取成功后与目录比对。 */
    public void recordCall(ChildCall call) {
        if (active()) calls.add(call);
    }

    /** 将运行期发现交给诊断消费者，目录完成度仍由静态定义决定。 */
    public void publishDiscoveries() {
        if (failed || !matchesResources()) return;
        for (ChildCall call : calls) {
            ArchaeologyLootRuntimeTracker.recordRuntimeDiscovery(root, call);
        }
    }

    /** 从实际调度输入固定一份快照，后续原地变化仍能与它比较。 */
    public @Nullable Boundary beginDispatch(List<ItemStack> input, Source nativeSource, long since,
                                             @Nullable NativeInjection injection) {
        if (!active()) return null;
        List<ItemStack> order = outputs(input);
        if (order == null) return null;
        Map<ItemStack, StackLedger> observed = new IdentityHashMap<>();
        for (ItemStack stack : order) {
            capture(stack, nativeSource, since);
            if (!active()) return null;
            if (injection != null) {
                classifyNativeInjection(stack, injection);
            }
            observed.put(stack, stacks.get(stack));
        }
        return new Boundary(input, order, observed, revision, null);
    }

    /** 同一列表仍有原引用时，允许按组件唯一配对推断局部拷贝。 */
    public @Nullable Boundary advance(@Nullable Boundary before, List<ItemStack> output, Function<ItemStack, Source> origin) {
        if (before == null || !active()) return null;
        List<ItemStack> order = outputs(output);
        if (order == null) return null;
        return reconcile(before, output, order, origin, false);
    }

    /** 保存宿主交出的列表，供槽位、成功生成的实体等实际交付进一步收口。 */
    public void rootOutput(@Nullable Boundary output) {
        rootOutput = output;
    }

    /** 已知拆栈边界可精确转移份额，即使同组件的多个栈同时存在。 */
    public void transferSlice(ItemStack original, ItemStack part, int offset) {
        if (!active() || original == part || part.isEmpty()) return;
        StackLedger prior = stacks.get(original);
        if (prior == null) return;
        save(part, state(part, slice(prior.shares(), offset, part.getCount(), UNKNOWN), prior.transformation()));
    }

    /** split 消耗原栈尾部，原栈和分出的栈各保留一次份额。 */
    public void transferSplit(ItemStack original, ItemStack part) {
        if (!active() || part.isEmpty()) return;
        StackLedger prior = stacks.get(original);
        if (prior == null) return;
        transferSlice(original, part, original.getCount());
        if (active()) save(original, inherit(original, prior, UNKNOWN));
    }

    /** 仅在根调用正常返回后保存可以确定归属的存活份额。 */
    public void observeRoot() {
        var output = rootOutput;
        if (output == null || !active() || !matchesResources()) {
            if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Runtime observation skipped: trace={} table={} output_available={} ledger_active={} matches_resources={}",
                        Constants.LOG_TAG, traceId, root, output != null, active(), matchesResources());
            }
            return;
        }
        var witnesses = new LinkedHashMap<List<ResourceLocation>, Set<LootResultSignature>>();
        for (var stack : output.order()) {
            for (var share : output.stacks().get(stack).shares()) {
                var source = share.source();
                if (source.uncertain() || source.blackBoxSource() == null) {
                    continue;
                }
                var signature = LootSession.signature(stack, source);
                if (signature.similarInjectionSource() != null) {
                    witnesses.computeIfAbsent(List.of(root), ignored -> new LinkedHashSet<>()).add(signature);
                    if (source.path().size() > 1) {
                        witnesses.computeIfAbsent(source.path(), ignored -> new LinkedHashSet<>()).add(signature);
                    }
                }
            }
        }
        witnesses.forEach((path, hits) ->
                ArchaeologyJournalServerCatalog.recordLootWitnesses(server, path, hits, traceId));
    }

    /** 交付只保留实际存在的栈。在已知的交付边界容许唯一的拷贝或拆栈。 */
    Map<ItemStack, StackLedger> delivered(List<ItemStack> delivered) {
        if (!active()) return Map.of();
        List<ItemStack> order = outputs(delivered);
        if (order == null) return Map.of();
        Boundary before = rootOutput;
        if (before == null) {
            // Fabric 的原生子表直接向 Consumer 发货，公共入口只持有已见的子表栈。
            before = new Boundary(List.of(), List.of(), stacks, revision, null);
        }
        Boundary result = reconcile(before, delivered, order, ignored -> UNKNOWN, true);
        return result == null ? Map.of() : result.stacks();
    }

    private @Nullable Boundary reconcile(Boundary before, List<ItemStack> output, List<ItemStack> order,
                                         Function<ItemStack, Source> origin, boolean delivery) {
        Map<ItemStack, StackLedger> after = new IdentityHashMap<>();
        List<ItemStack> unowned = new ArrayList<>();
        for (ItemStack stack : order) {
            StackLedger previous = before.stacks().get(stack);
            StackLedger captured = stacks.get(stack);
            if (captured != null && captured.revision() > before.revision()
                    && (previous == null || delivery)) previous = captured;
            if (previous == null) unowned.add(stack);
            else after.put(stack, inherit(stack, previous, origin.apply(stack)));
        }

        boolean replaced = before.list() != output;
        int inferred = 0;
        int ambiguous = 0;
        if (!unowned.isEmpty()) {
            Map<Components, CopyCandidates> candidates = new HashMap<>();
            for (ItemStack stack : unowned) {
                candidates.computeIfAbsent(new Components(stack), ignored -> new CopyCandidates()).outputs.add(stack);
            }
            before.stacks().forEach((stack, previous) -> {
                StackLedger captured = stacks.get(stack);
                StackLedger prior = delivery && captured != null && captured.revision() > before.revision()
                        ? captured : previous;
                int retainedCount = after.containsKey(stack) ? stack.getCount() : 0;
                int lost = prior.content().getCount() - retainedCount;
                if (lost <= 0 || retainedCount != 0 && (!delivery
                        || !ItemStack.isSameItemSameComponents(stack, prior.content()))) return;
                var group = candidates.get(new Components(prior.content()));
                if (group != null) group.offer(prior, retainedCount, lost);
            });
            for (CopyCandidates group : candidates.values()) {
                if (group.donor == null) continue;
                var source = origin.apply(group.outputs.getFirst());
                if (!delivery && source.blackBoxSource() != null) {
                    // 跨修改器边界仅能确认超出前序可配对份额的同组件新增数量。
                    long added = Math.max(0, group.units() - group.available);
                    for (var stack : group.outputs) {
                        int confirmed = (int) Math.min(added, stack.getCount());
                        int uncertain = stack.getCount() - confirmed;
                        var shares = new ArrayList<Share>(2);
                        if (confirmed > 0) shares.add(new Share(source, confirmed));
                        if (uncertain > 0) shares.add(new Share(AMBIGUOUS, uncertain));
                        after.put(stack, state(stack, shares, null));
                        added -= confirmed;
                    }
                    ambiguous++;
                    continue;
                }
                boolean unique = delivery && !group.ambiguous && group.units() == group.available;
                int offset = group.offset;
                for (ItemStack stack : group.outputs) {
                    if (unique) {
                        after.put(stack, state(stack, slice(group.donor.shares(), offset, stack.getCount(), UNKNOWN),
                                group.donor.transformation()));
                        inferred++;
                        offset += stack.getCount();
                    } else {
                        after.put(stack, inherit(stack, null, AMBIGUOUS));
                        ambiguous++;
                    }
                }
            }
        }

        if (!delivery) {
            for (var stack : order) {
                var prior = before.stacks().get(stack);
                if (prior == null || stack.getCount() <= prior.content().getCount()) {
                    continue;
                }
                boolean merged = before.order().stream().anyMatch(donor -> donor != stack
                        && !after.containsKey(donor) && ItemStack.isSameItemSameComponents(
                        before.stacks().get(donor).content(), stack));
                if (merged) {
                    after.put(stack, inherit(stack, prior, AMBIGUOUS));
                }
            }
        }
        for (ItemStack stack : unowned) {
            if (!after.containsKey(stack)) after.put(stack, inherit(stack, null, origin.apply(stack)));
        }
        MutationSummary mutation = !delivery && LootRuntimeObservation.enabled()
                ? summarize(before, order, after, inferred, ambiguous, replaced) : null;
        for (ItemStack stack : order) {
            after.put(stack, save(stack, after.get(stack)));
            if (!active()) return null;
        }
        return new Boundary(output, order, after, revision, mutation);
    }

    private static MutationSummary summarize(Boundary before, List<ItemStack> order,
                                              Map<ItemStack, StackLedger> after, int inferred,
                                              int ambiguous, boolean replaced) {
        int added = 0;
        int removed = 0;
        int transformed = 0;
        long grown = 0;
        long shrunk = 0;
        for (ItemStack stack : order) {
            StackLedger previous = before.stacks().get(stack);
            if (previous == null) {
                added++;
                continue;
            }
            int delta = stack.getCount() - previous.content().getCount();
            grown += Math.max(delta, 0);
            shrunk += Math.max(-delta, 0);
            if (!ItemStack.isSameItemSameComponents(previous.content(), stack)) transformed++;
        }
        for (ItemStack stack : before.order()) {
            if (!after.containsKey(stack)) removed++;
        }
        boolean reordered = added == 0 && removed == 0 && !before.order().equals(order);
        return new MutationSummary(added, removed, grown, shrunk, transformed, inferred, ambiguous, replaced, reordered);
    }

    private @Nullable List<ItemStack> outputs(Collection<ItemStack> output) {
        if (output.size() > MAX_STACK_REFERENCES) {
            truncate(Limit.STACK_REFERENCES);
            return null;
        }
        List<ItemStack> order = new ArrayList<>(output.size());
        Map<ItemStack, Boolean> present = new IdentityHashMap<>();
        for (ItemStack stack : output) {
            if (!stack.isEmpty() && present.put(stack, Boolean.TRUE) == null) order.add(stack);
        }
        return order;
    }

    private StackLedger save(ItemStack stack, StackLedger value) {
        if (stacks.size() >= MAX_STACK_REFERENCES && !stacks.containsKey(stack)) {
            truncate(Limit.STACK_REFERENCES);
            return value;
        }
        StackLedger saved = new StackLedger(value.content(), value.shares(), value.transformation(), ++revision);
        stacks.put(stack, saved);
        return saved;
    }

    private void truncate(Limit limit) {
        truncated = true;
        stacks.clear();
        rootOutput = null;
        if (ArchaeologyJournalServerCatalog.markAttributionTruncationLogged(generation, root, limit)) {
            Constants.LOG.warn("{}Loot attribution truncated: trace={} table={} generation={} limit={}",
                    Constants.LOG_TAG, traceId, root, generation, limit);
        } else if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Loot attribution truncated: trace={} table={} generation={} limit={}",
                    Constants.LOG_TAG, traceId, root, generation, limit);
        }
        if (LootRuntimeObservation.enabled()) {
            LootRuntimeObservation.publish(new LootRuntimeObservation.Truncated(root, limit));
        }
    }

    private static StackLedger inherit(ItemStack stack, @Nullable StackLedger prior, Source source) {
        if (prior == null) return state(stack, List.of(new Share(source, stack.getCount())), null);
        boolean transformed = !ItemStack.isSameItemSameComponents(prior.content(), stack);
        if (!transformed && prior.content().getCount() == stack.getCount()) return prior;
        if (transformed && prior.content().getItem() != stack.getItem()) {
            return state(stack, List.of(new Share(source, stack.getCount())), source);
        }
        return state(stack, slice(prior.shares(), 0, stack.getCount(), source),
                transformed ? source : prior.transformation());
    }

    private static StackLedger state(ItemStack stack, List<Share> shares, @Nullable Source transformation) {
        return new StackLedger(stack.copy(), shares, transformation, 0);
    }

    // 先保留较早的份额，缩减和 split 从尾部消费，确保同一数量不会传到两个栈。
    private static List<Share> slice(List<Share> shares, int offset, int count, Source extension) {
        List<Share> result = new ArrayList<>();
        for (Share share : shares) {
            int skipped = Math.min(offset, share.count());
            offset -= skipped;
            int retained = Math.min(count, share.count() - skipped);
            if (retained == 0) continue;
            result.add(new Share(share.source(), retained));
            count -= retained;
            if (count == 0) break;
        }
        if (count > 0) {
            if (!result.isEmpty() && result.getLast().source().equals(extension)) {
                count += result.removeLast().count();
            }
            result.add(new Share(extension, count));
        }
        return List.copyOf(result);
    }

    /** 份额来源取实际边界，无法消歧时使用根表运行期口径。 */
    public enum Kind { ROOT_NATIVE, CHILD_TABLE, MODIFIER, UNRESOLVED_MODIFIER, OUT_OF_BAND, UNKNOWN_RUNTIME, AMBIGUOUS }

    /** 路径保留折叠表和全调用下的中间表，供结算投影使用。 */
    public record Source(Kind kind, List<ResourceLocation> path, @Nullable ResourceLocation modifierId,
                         @Nullable String blackBoxSource) {
        public Source {
            path = List.copyOf(path);
        }

        /** 来源未辨识时，实物可参与全来源事件，不能签发单来源份额。 */
        public boolean uncertain() {
            return kind == Kind.AMBIGUOUS || kind == Kind.UNRESOLVED_MODIFIER || kind == Kind.OUT_OF_BAND;
        }

        /** 根表与子表的原生产物同样可以被后续修改器继承或移除。 */
        public static Source nativeLoot(List<ResourceLocation> path, @Nullable String blackBoxSource) {
            return new Source(path.size() == 1 ? Kind.ROOT_NATIVE : Kind.CHILD_TABLE, path, null, blackBoxSource);
        }
    }

    /** 单个边界的前序输出供平台关联，物品身份和份额只由账本读写。 */
    public static final class Boundary {
        private final List<ItemStack> list;
        private final List<ItemStack> order;
        private final Map<ItemStack, StackLedger> stacks;
        private final long revision;
        private final @Nullable MutationSummary mutation;

        private Boundary(List<ItemStack> list, List<ItemStack> order, Map<ItemStack, StackLedger> stacks,
                         long revision, @Nullable MutationSummary mutation) {
            this.list = list;
            this.order = order;
            this.stacks = stacks;
            this.revision = revision;
            this.mutation = mutation;
        }

        private List<ItemStack> list() { return list; }
        private List<ItemStack> order() { return order; }

        /** 复用边界保存的修改前内容，仅在实际调用子表后读取。 */
        public List<ItemStack> originalStacks() {
            return order.stream().map(stack -> stacks.get(stack).content()).toList();
        }
        private Map<ItemStack, StackLedger> stacks() { return stacks; }
        private long revision() { return revision; }
        public @Nullable MutationSummary mutation() { return mutation; }
    }

    record Share(Source source, int count) {}

    record StackLedger(ItemStack content, List<Share> shares, @Nullable Source transformation, long revision) {}

    private record Components(ItemStack stack) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Components(var candidate) && ItemStack.isSameItemSameComponents(stack, candidate);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(stack);
        }
    }

    private static final class CopyCandidates {
        private final List<ItemStack> outputs = new ArrayList<>();
        private @Nullable StackLedger donor;
        private int offset;
        private int available;
        private boolean ambiguous;

        private void offer(StackLedger source, int retained, int lost) {
            if (donor != null || source.shares().size() != 1) ambiguous = true;
            donor = source;
            offset = retained;
            available += lost;
        }

        private long units() {
            long sum = 0;
            for (ItemStack output : outputs) sum += output.getCount();
            return sum;
        }
    }
}
