package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootCounts;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Collections;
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
        this.ledger = new LootStackLedger(rootContext.player().server, rootContext.rootTableId(), rootContext.traceId());
    }

    /** 以实物的当前组件识别签名，用同一栈的存活份额累计目录子表。 */
    public Commit complete(Iterable<ItemStack> delivered) {
        claimCompletion();
        List<ItemStack> stacks = new ArrayList<>();
        for (ItemStack stack : delivered) {
            if (!stack.isEmpty()) {
                stacks.add(stack);
            }
        }

        ResourceLocation rootTableId = rootContext.rootTableId();
        Map<ResourceLocation, Map<String, Integer>> discoveries = new LinkedHashMap<>();
        // 根表必须最先写入以固定 tableStack 首元素：欢迎页“最近发现”、来源累计次数、
        // 待定容器结算表及预览定位均以 tableStack.getFirst() 判定父表（根表）归属，
        // 若让子表先入表会导致“最近发现”错误展示子表名称与子表掉落。
        discoveries.put(rootTableId, Map.of());
        Map<String, Integer> finalCounts = new LinkedHashMap<>();
        var survivors = ledger.matchesResources() ? ledger.delivered(stacks) : Map.<ItemStack, LootStackLedger.StackLedger>of();
        Map<ItemStack, Map<String, Integer>> attributed = new IdentityHashMap<>();
        long uncertainItems = 0;
        for (ItemStack stack : stacks) {
            if (attributed.containsKey(stack)) {
                continue;
            }
            Map<String, Integer> stackCounts = new LinkedHashMap<>();
            attributed.put(stack, stackCounts);
            var survivor = survivors.get(stack);
            if (survivor == null) {
                stackCounts.put(ArchaeologyLootRuntimeTracker.identify(stack).toStoredKey(), stack.getCount());
            } else {
                for (var share : survivor.shares()) {
                    if (share.source().uncertain()) {
                        if (Constants.LOOT_TRACE_ENABLED) uncertainItems += share.count();
                        continue;
                    }
                    String key = signature(stack, share.source()).toStoredKey();
                    stackCounts.merge(key, share.count(), Integer::sum);
                    for (var table : ArchaeologyLootRuntimeTracker.runtimeSettlementPath(share.source().path())) {
                        if (!table.equals(rootTableId)) {
                            discoveries.computeIfAbsent(table, ignored -> new LinkedHashMap<>())
                                    .merge(key, share.count(), Integer::sum);
                        }
                    }
                }
            }
            stackCounts.forEach((key, count) -> finalCounts.merge(key, count, Integer::sum));
        }

        Map<String, Integer> normalized = LootCounts.normalize(finalCounts);
        if (normalized.isEmpty()) {
            discoveries.remove(rootTableId);
        } else {
            // LinkedHashMap 覆写既有键时保持插入顺序，根表仍留在首位。
            discoveries.put(rootTableId, normalized);
        }
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Loot resolved: trace={} table={} source={} pos={} player={} stacks={} attributed={} uncertain={} signatures={} discovery_tables={}",
                    Constants.LOG_TAG, rootContext.traceId(), rootContext.rootTableId(), rootContext.lootSource(),
                    rootContext.pos(), rootContext.player().getUUID(), stacks.size(), survivors.size(),
                    uncertainItems, normalized.size(), discoveries.keySet());
            Constants.LOG.debug("{}Loot signatures: trace={} table={} discoveries={}",
                    Constants.LOG_TAG, rootContext.traceId(), rootContext.rootTableId(), discoveries);
        }
        ledger.publishDiscoveries();
        return new Commit(rootContext, List.copyOf(discoveries.keySet()), discoveries, normalized, attributed);
    }

    static LootResultSignature signature(ItemStack stack, LootStackLedger.Source source) {
        if (source.blackBoxSource() != null) {
            return LootResultSignature.similarInjection(BuiltInRegistries.ITEM.getKey(stack.getItem()), source.blackBoxSource());
        }
        return ArchaeologyLootRuntimeTracker.identify(stack);
    }

    /** 仅有计数的入口没有物品身份，直接以根表清单提交。 */
    public Commit complete(Map<String, Integer> finalItemCounts) {
        claimCompletion();
        Map<String, Integer> counts = LootCounts.normalize(finalItemCounts);
        if (counts.isEmpty()) return new Commit(rootContext, List.of(), Map.of(), counts, Map.of());
        ResourceLocation root = rootContext.rootTableId();
        return new Commit(rootContext, List.of(root), Map.of(root, counts), counts, Map.of());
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

    /**
     * 提交只包含最终可交付的逐表计数，沿用待定日志的公开形态。
     * {@code tableStack} 非空时首元素固定为根表（父表），与 {@code discoveredLoot} 键序一致，
     * 供下游统一判定父表归属。
     */
    public record Commit(LootTrackingContext rootContext,
                         List<ResourceLocation> tableStack,
                         Map<ResourceLocation, Map<String, Integer>> discoveredLoot,
                         Map<String, Integer> finalItemCounts, Map<ItemStack, Map<String, Integer>> attributedStacks) {
        public Commit {
            Objects.requireNonNull(rootContext, "rootContext");
            tableStack = List.copyOf(tableStack);
            Map<ResourceLocation, Map<String, Integer>> immutableDiscoveries = new LinkedHashMap<>();
            discoveredLoot.forEach((tableId, itemCounts) ->
                    immutableDiscoveries.put(tableId, Map.copyOf(itemCounts)));
            discoveredLoot = Map.copyOf(immutableDiscoveries);
            finalItemCounts = Map.copyOf(finalItemCounts);
            var immutableStacks = new IdentityHashMap<ItemStack, Map<String, Integer>>();
            attributedStacks.forEach((stack, counts) ->
                    immutableStacks.put(stack, Collections.unmodifiableMap(new LinkedHashMap<>(counts))));
            attributedStacks = Collections.unmodifiableMap(immutableStacks);
        }
    }
}
