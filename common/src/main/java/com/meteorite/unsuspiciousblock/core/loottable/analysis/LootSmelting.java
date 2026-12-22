package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.recipe.SherdSmeltingRecipes;
import com.meteorite.unsuspiciousblock.core.recipe.SherdSmeltingRecipes.SherdInput;
import com.meteorite.unsuspiciousblock.core.recipe.UnfiredDecoratedPotSmeltingRecipe;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 战利品熔炼的首个匹配语义及其可交给求值线程的配方快照。 */
public final class LootSmelting {
    private LootSmelting() {}

    /** 原料和配方产物一致时才可在目录静态预览中确定变换。 */
    public static List<ItemStack> catalogResults(ServerLevel level, Item item) {
        var recipes = level.getRecipeManager().getAllRecipesFor(RecipeType.SMELTING).stream()
                .sorted(Comparator.comparing(RecipeHolder::id)).toList();
        var input = new ItemStack(item);
        List<ItemStack> results = new ArrayList<>();
        boolean guaranteed = false;
        for (var holder : recipes) {
            var recipe = holder.value();
            if (SherdSmeltingRecipes.inputOf(recipe) != null && !input.is(ModItems.UNFIRED_DECORATED_SHERD)) {
                continue;
            }
            var ingredient = fixedIngredient(recipe);
            if (ingredient != null && !ingredient.test(input)) continue;
            guaranteed |= ingredient != null;
            var result = recipe.getResultItem(level.registryAccess());
            if (results.stream().noneMatch(stack -> ItemStack.matches(stack, result))) results.add(result.copy());
        }
        if (!guaranteed && results.stream().noneMatch(ItemStack::isEmpty)) results.add(ItemStack.EMPTY);
        return List.copyOf(results);
    }

    /** 返回每份输入的产量，空配方结果会保留输入。 */
    public static int yieldPerInput(ItemStack result) {
        return result.isEmpty() ? 1 : Services.PLATFORM.lootSmeltingYield(result.getCount());
    }

    /** 在服务器线程按原始匹配次序捕获首个确定匹配与之前可能拦截的配方。 */
    public static Matches capture(ServerLevel level) {
        Map<Item, Match> first = new LinkedHashMap<>();
        Map<SherdInput, Match> sherds = new LinkedHashMap<>();
        List<Match> conditional = new ArrayList<>();
        var recipes = level.getRecipeManager().getAllRecipesFor(RecipeType.SMELTING);
        for (int position = 0; position < recipes.size(); position++) {
            var recipe = recipes.get(position).value();
            var result = recipe.getResultItem(level.registryAccess()).copy();
            var match = new Match(position, result);
            var sherd = SherdSmeltingRecipes.inputOf(recipe);
            if (sherd != null) {
                sherds.putIfAbsent(sherd, match);
                continue;
            }
            var ingredient = fixedIngredient(recipe);
            if (ingredient == null) {
                conditional.add(match);
            } else {
                for (var input : ingredient.getItems()) first.putIfAbsent(input.getItem(), match);
            }
        }
        return new Matches(Map.copyOf(first), Map.copyOf(sherds), List.copyOf(conditional));
    }

    private static @Nullable Ingredient fixedIngredient(SmeltingRecipe recipe) {
        if (recipe.getClass() != SmeltingRecipe.class && !(recipe instanceof UnfiredDecoratedPotSmeltingRecipe)) {
            return null;
        }
        var ingredient = recipe.getIngredients().getFirst();
        return Services.PLATFORM.ingredientMatchesByItem(ingredient) ? ingredient : null;
    }

    /** 配方位置及原生战利品熔炼读取的固定产物。 */
    public record Match(int position, ItemStack result) {}

    /** 按输入物品和已知组件条件读取冻结后的结论，空栈候选表示输入原样保留。 */
    public record Matches(Map<Item, Match> first, Map<SherdInput, Match> sherds,
                          List<Match> conditional) {
        /** 只有物品身份的缓存键无法区分不同纹饰。 */
        public boolean requiresComponents(Item item) {
            return item == ModItems.UNFIRED_DECORATED_SHERD && !sherds.isEmpty();
        }

        /** 组件匹配和物品匹配均按配方管理器的顺序取首个结果。 */
        public @Nullable Match firstMatch(ItemStack input) {
            var match = first.get(input.getItem());
            if (requiresComponents(input.getItem())) {
                var decorated = sherds.get(SherdInput.from(input));
                if (decorated != null && (match == null || decorated.position() < match.position())) {
                    return decorated;
                }
            }
            return match;
        }

        /** 确定匹配的最大单位产量，供抽样预算及其缓存键共用。 */
        public int maxYield() {
            return first.values().stream().mapToInt(match -> yieldPerInput(match.result())).reduce(1, Math::max);
        }

        public List<ItemStack> results(ItemStack input) {
            var match = firstMatch(input);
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
