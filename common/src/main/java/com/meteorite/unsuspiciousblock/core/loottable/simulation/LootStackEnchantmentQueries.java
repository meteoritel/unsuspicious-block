package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;

/** 让求值按实际中间栈请求原生判定，由现有服务端切片答复。 */
final class LootStackEnchantmentQueries {
    private static final int MAX_STACK_QUERIES = 256;
    private final MinecraftServer server;
    private final Map<Query, CompletableFuture<Selection>> selections = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Pending> pending = new ConcurrentLinkedQueue<>();

    LootStackEnchantmentQueries(MinecraftServer server) {
        this.server = server;
    }

    Selection resolve(LootItemFunction function, ItemStack stack, Function<ItemStack, Selection> lookup) {
        var key = new Query(function, stack.getItem(), stack.getCount(), stack.getComponentsPatch());
        var selection = selections.get(key);
        if (server.isSameThread()) {
            // 黑箱试抽已在服务端线程执行，复用已完成缓存，未命中或未完成项直接就地判定以免误中止或死锁。
            if (selection != null && selection.isDone()) {
                return unwrap(selection);
            }
            var resolved = lookup.apply(stack.copy());
            if (selections.size() < MAX_STACK_QUERIES) {
                selections.putIfAbsent(key, CompletableFuture.completedFuture(resolved));
            }
            return resolved;
        }
        if (selection == null) {
            if (selections.size() >= MAX_STACK_QUERIES) {
                throw new LootProgramCompiler.UnsupportedRule("Enchantment stack query budget exhausted");
            }
            selection = new CompletableFuture<>();
            selections.put(key, selection);
            pending.add(new Pending(stack.copy(), lookup, selection));
        }
        return unwrap(selection);
    }

    private static Selection unwrap(CompletableFuture<Selection> selection) {
        try {
            return selection.get();
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (ExecutionException failure) {
            throw new LootProgramCompiler.UnsupportedRule("Platform enchantment query failed");
        }
    }

    void advance(long deadlineNanos) {
        while (System.nanoTime() < deadlineNanos) {
            var query = pending.poll();
            if (query == null) {
                return;
            }
            try {
                query.selection().complete(query.lookup().apply(query.stack()));
            } catch (RuntimeException failure) {
                Constants.LOG.debug("{}Platform enchantment query failed", Constants.LOG_TAG, failure);
                query.selection().completeExceptionally(failure);
            }
        }
    }

    record Selection(int enchantability, List<Holder<Enchantment>> candidates) {}

    private record Query(LootItemFunction function, Item item, int count, DataComponentPatch components) {}

    private record Pending(ItemStack stack, Function<ItemStack, Selection> lookup,
                           CompletableFuture<Selection> selection) {}
}
