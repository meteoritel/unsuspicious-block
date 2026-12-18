package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Effect;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 单次修改器调用的只读旁路。回调交出栈之前复制，以便识别就地改写。 */
public final class ChildCallTrace {
    private final Set<LootTable> active = new HashSet<>();
    private final Map<ChildCallKey, Integer> counts = new HashMap<>();
    private final Map<Stack, Integer> emitted = new HashMap<>();
    private final Set<ChildCallKey> nonEmpty = new HashSet<>();
    private final Map<Stack, ArrayDeque<ChildCallKey>> origins = new HashMap<>();
    private Slot slot;
    private LootContext parent;
    private @Nullable LootTable fullBody;
    private boolean unsupported;
    private @Nullable ChildCallKey current;
    private boolean recursive;

    public void begin(Slot slot, LootContext parent) {
        this.slot = slot;
        this.parent = parent;
        counts.clear();
        emitted.clear();
        nonEmpty.clear();
        origins.clear();
        unsupported = false;
        current = null;
        recursive = false;
    }

    public Slot slot() { return slot; }
    public LootContext parent() { return parent; }
    public Map<ChildCallKey, Integer> counts() { return counts; }
    public boolean direct() { return active.isEmpty(); }
    public boolean recursive() { return recursive; }

    /** FULL 的内部 raw 只消费一次标记。独立于 LootContext 的活动表集合拦截跨上下文重入。 */
    public boolean consumeBody(LootTable table) {
        if (fullBody != table) return false;
        fullBody = null;
        return true;
    }

    public void enter(LootTable table, boolean full) {
        if (!active.add(table)) {
            recursive = true;
            throw new Recursion();
        }
        if (full) fullBody = table;
    }

    public void leave(LootTable table) {
        active.remove(table);
        if (fullBody == table) fullBody = null;
    }

    public void record(@Nullable ChildCallKey call) {
        current = call;
        if (call == null) {
            unsupported = true;
            return;
        }
        counts.merge(call, 1, Math::addExact);
        unsupported |= !call.context().supported();
        if (call.tableId().equals(slot.host())) recursive = true;
    }

    /** 环中止只影响当前直接调用，之前成功的兄弟调用继续可用。 */
    public Set<ChildCallKey> cyclicCalls() {
        return current == null ? Set.of() : Set.of(current);
    }

    public void emit(ItemStack stack) {
        if (stack.isEmpty()) return;
        var snapshot = new Stack(stack.copy());
        emitted.merge(snapshot, 1, Integer::sum);
        if (current != null && BlackboxLootScope.active()) {
            nonEmpty.add(current);
            origins.computeIfAbsent(snapshot, ignored -> new ArrayDeque<>()).add(current);
        }
    }

    Set<ChildCallKey> nonEmpty() {
        return nonEmpty;
    }

    /** 多重集已确认透传，按出现次数匹配复制后的子栈。 */
    ChildCallKey takeOrigin(Stack stack) {
        return origins.get(stack).removeFirst();
    }

    /** 以每栈数量、物品和组件为多重集键，区分拆分、数量改写和重复产物。 */
    public Effect classify(List<ItemStack> before, List<ItemStack> after) {
        if (unsupported || recursive) return Effect.NON_PASSTHROUGH;
        for (var stack : before) {
            if (!stack.isEmpty()) emitted.merge(new Stack(stack), 1, Integer::sum);
        }
        for (var stack : after) {
            if (stack.isEmpty()) continue;
            var key = new Stack(stack);
            var remaining = emitted.get(key);
            if (remaining == null) return Effect.NON_PASSTHROUGH;
            if (remaining == 1) emitted.remove(key);
            else emitted.put(key, remaining - 1);
        }
        return emitted.isEmpty() ? Effect.APPEND_VERBATIM : Effect.NON_PASSTHROUGH;
    }

    /** 只中止试抽，丢弃整个受递归污染的样本。 */
    public static final class Recursion extends RuntimeException {}

    /** 受限修改器阻止完整子链执行。 */
    public static final class Blocked extends RuntimeException {}

    record Stack(ItemStack stack) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Stack(var candidate) && ItemStack.matches(stack, candidate);
        }

        @Override
        public int hashCode() {
            return 31 * ItemStack.hashItemAndComponents(stack) + stack.getCount();
        }
    }
}
