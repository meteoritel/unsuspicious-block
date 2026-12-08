package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.core.loottable.signature.LootCounts;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 一次真实抽取共用一个存活账本，根入口完成交付后才产生玩家进度。 */
public final class LootSession {
    private final LootTrackingContext rootContext;
    private final LootStackLedger ledger;
    private boolean completed;

    public LootSession(LootTrackingContext rootContext) {
        this.rootContext = Objects.requireNonNull(rootContext, "rootContext");
        this.ledger = new LootStackLedger(rootContext.player().server, rootContext.rootTableId());
    }

    /** 以实物的当前组件识别签名，用同一栈的存活份额累计目录子表。 */
    public Commit complete(Iterable<ItemStack> delivered) {
        claimCompletion();
        Map<String, Integer> finalCounts = new LinkedHashMap<>();
        List<ItemStack> stacks = new ArrayList<>();
        Map<ItemStack, String> signatures = new IdentityHashMap<>();
        for (ItemStack stack : delivered) {
            if (stack.isEmpty()) continue;
            String key = ArchaeologyLootRuntimeTracker.identify(stack).toStoredKey();
            if (ledger.canCollect(stacks.size())) {
                stacks.add(stack);
                signatures.put(stack, key);
            }
            finalCounts.merge(key, stack.getCount(), Integer::sum);
        }

        Map<String, Integer> normalized = LootCounts.normalize(finalCounts);
        Map<ResourceLocation, Map<String, Integer>> discoveries = new LinkedHashMap<>();
        if (!normalized.isEmpty()) discoveries.put(rootContext.rootTableId(), normalized);
        if (!normalized.isEmpty() && ledger.matchesResources() && ledger.active()) {
            recordSurvivors(stacks, discoveries, signatures);
        }
        ledger.publishDiscoveries();
        return new Commit(rootContext, List.copyOf(discoveries.keySet()), discoveries, normalized);
    }

    /** 仅有计数的入口没有物品身份，直接以根表清单提交。 */
    public Commit complete(Map<String, Integer> finalItemCounts) {
        claimCompletion();
        Map<String, Integer> counts = LootCounts.normalize(finalItemCounts);
        if (counts.isEmpty()) return new Commit(rootContext, List.of(), Map.of(), counts);
        ResourceLocation root = rootContext.rootTableId();
        return new Commit(rootContext, List.of(root), Map.of(root, counts), counts);
    }

    private void recordSurvivors(List<ItemStack> delivered, Map<ResourceLocation, Map<String, Integer>> discoveries,
                                 Map<ItemStack, String> signatures) {
        var survivors = ledger.delivered(delivered);
        Map<List<ResourceLocation>, List<ResourceLocation>> paths = new HashMap<>();
        for (ItemStack stack : delivered) {
            var survivor = survivors.get(stack);
            if (survivor == null) continue;
            // 同一个引用即使异常地出现在多处槽位，也只消费一次已知份额。
            survivors.remove(stack);
            String key = signatures.get(stack);
            for (var share : survivor.shares()) {
                var tables = paths.computeIfAbsent(share.source().path(), ArchaeologyLootRuntimeTracker::runtimeSettlementPath);
                if (tables.isEmpty()) continue;
                for (ResourceLocation table : tables) {
                    discoveries.computeIfAbsent(table, ignored -> new LinkedHashMap<>())
                            .merge(key, share.count(), Integer::sum);
                }
            }
        }
    }

    /** 只在资源匹配和预算允许时建立具名子表作用域。 */
    public @Nullable LootTrackingContext child(LootTrackingContext parent, @Nullable ResourceLocation table) {
        return ledger.matchesResources() && ledger.beginChild(parent.tableStack(), table)
                ? parent.descend(table) : null;
    }

    public LootTrackingContext rootContext() { return rootContext; }

    /** 平台锚点与公共原生入口共用同一组栈身份。 */
    public LootStackLedger ledger() { return ledger; }

    private void claimCompletion() {
        if (completed) throw new IllegalStateException("LootSession has already been submitted");
        completed = true;
    }

    /** 提交只包含最终可交付的逐表计数，沿用待定日志的公开形态。 */
    public record Commit(LootTrackingContext rootContext,
                         List<ResourceLocation> tableStack,
                         Map<ResourceLocation, Map<String, Integer>> discoveredLoot,
                         Map<String, Integer> finalItemCounts) {
        public Commit {
            Objects.requireNonNull(rootContext, "rootContext");
            tableStack = List.copyOf(tableStack);
            Map<ResourceLocation, Map<String, Integer>> immutableDiscoveries = new LinkedHashMap<>();
            discoveredLoot.forEach((tableId, itemCounts) ->
                    immutableDiscoveries.put(tableId, Map.copyOf(itemCounts)));
            discoveredLoot = Map.copyOf(immutableDiscoveries);
            finalItemCounts = Map.copyOf(finalItemCounts);
        }
    }
}
