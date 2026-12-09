package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.core.loottable.source.LootPredicateReferences;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 本代目录的只读预览上下文；配方、物品修饰器与战利品条件引用均取服务器当前加载结果。 */
public final class LootFunctionPreviewContext {
    private final ServerLevel level;
    private final LootPredicateReferences predicates;
    private final Map<Item, List<ItemStack>> smelting = new IdentityHashMap<>();

    /** 同一代次的描述与原料预览使用同一服务器资源视图。 */
    public LootFunctionPreviewContext(ServerLevel level) {
        this.level = level;
        var registries = level.getServer().reloadableRegistries().get();
        this.predicates = new LootPredicateReferences(id -> registries.lookup(Registries.PREDICATE)
                .flatMap(registry -> registry.get(ResourceKey.create(Registries.PREDICATE, id)))
                .map(Holder::value).orElse(null));
    }

    /** 只读本代条目，供函数引用复用其静态语义。 */
    @Nullable
    public LootItemFunction modifier(ResourceLocation id) {
        return level.getServer().reloadableRegistries().get().lookup(Registries.ITEM_MODIFIER)
                .flatMap(registry -> registry.get(ResourceKey.create(Registries.ITEM_MODIFIER, id)))
                .map(Holder::value).orElse(null);
    }

    /** 描述过程中使用的具名谓词路径。 */
    public LootPredicateReferences predicates() {
        return predicates;
    }

    /** 多个可能产物并存时，目录保留组件身份待定。 */
    public @Nullable ItemStack smelt(ItemStack stack) {
        var results = smeltingResults(stack.getItem());
        if (results.size() != 1) return null;
        var result = results.getFirst();
        return result.isEmpty() ? stack : result.copyWithCount(stack.getCount() * LootSmelting.yieldPerInput(result));
    }

    /** 复用本代原料的候选结果，使组件预览与数量范围基于同一证据。 */
    public List<ItemStack> smeltingResults(Item item) {
        return smelting.computeIfAbsent(item, input -> LootSmelting.catalogResults(level, input));
    }

    /** 仅验证目录实际用过的原料。 */
    public boolean smeltingChanged() {
        for (var entry : smelting.entrySet()) {
            var previous = entry.getValue();
            var current = LootSmelting.catalogResults(level, entry.getKey());
            if (current.size() != previous.size()) return true;
            for (int index = 0; index < current.size(); index++) {
                if (!ItemStack.matches(previous.get(index), current.get(index))) return true;
            }
        }
        return false;
    }
}
