package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.core.recipe.PotterySmeltingRecipe;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 战利品熔炼的首个匹配语义及其可交给求值线程的配方快照。 */
public final class LootSmelting {
    private LootSmelting() {}

    /** 查询原生函数同样读取的预览产物，未转化时返回空栈。 */
    public static ItemStack preview(ServerLevel level, ItemStack stack) {
        return level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, new SingleRecipeInput(stack), level)
                .map(recipe -> recipe.value().getResultItem(level.registryAccess()))
                .filter(result -> !result.isEmpty())
                .map(result -> result.copyWithCount(stack.getCount() * yieldPerInput(result)))
                .orElse(ItemStack.EMPTY);
    }

    /** 返回每份输入的产量，空配方结果会保留输入。 */
    public static int yieldPerInput(ItemStack result) {
        return result.isEmpty() ? 1 : Services.PLATFORM.lootSmeltingYield(result.getCount());
    }

    /** 在服务器线程按原始匹配次序捕获首个确定匹配与之前可能拦截的配方。 */
    public static Matches capture(ServerLevel level) {
        Map<Item, Match> first = new LinkedHashMap<>();
        List<Match> conditional = new ArrayList<>();
        var recipes = level.getRecipeManager().getAllRecipesFor(RecipeType.SMELTING);
        for (int position = 0; position < recipes.size(); position++) {
            var recipe = recipes.get(position).value();
            var result = recipe.getResultItem(level.registryAccess()).copy();
            var match = new Match(position, result);
            if (recipe.getClass() == SmeltingRecipe.class || recipe instanceof PotterySmeltingRecipe) {
                var ingredient = recipe.getIngredients().getFirst();
                if (Services.PLATFORM.ingredientMatchesByItem(ingredient)) {
                    for (var input : ingredient.getItems()) first.putIfAbsent(input.getItem(), match);
                    continue;
                }
            }
            conditional.add(match);
        }
        return new Matches(Map.copyOf(first), List.copyOf(conditional));
    }

    /** 配方位置及原生战利品熔炼读取的固定产物。 */
    public record Match(int position, ItemStack result) {}

    /** 按输入物品读取冻结后的结论，空栈候选表示输入原样保留。 */
    public record Matches(Map<Item, Match> first, List<Match> conditional) {
        public List<ItemStack> results(Item item) {
            var match = first.get(item);
            var fallback = match == null ? ItemStack.EMPTY : match.result();
            if (conditional.isEmpty() || match != null && match.position() < conditional.getFirst().position()) {
                return List.of(fallback);
            }
            List<ItemStack> results = new ArrayList<>();
            results.add(fallback);
            for (var candidate : conditional) {
                if (match != null && candidate.position() > match.position()) break;
                if (results.stream().noneMatch(stack -> ItemStack.matches(stack, candidate.result()))) {
                    results.add(candidate.result());
                }
            }
            return results;
        }
    }
}
