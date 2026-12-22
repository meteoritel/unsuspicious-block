package com.meteorite.unsuspiciousblock.core.recipe;

import com.google.common.collect.MapMaker;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.item.UnfiredDecoratedSherdItem;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.block.entity.PotDecorations;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Map;

/** 按本次加载的陶片标签展开固定产物，供熔炉、配方同步和机器导入共用。 */
public final class SherdSmeltingRecipes {
    private static final ResourceLocation BASE_ID =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unfired_decorated_sherd_smelting");
    private static final float EXPERIENCE = 0.1F;
    private static final int COOKING_TIME = 200;
    // 按实例关联原料声明，避免误认同名数据包配方。旧配方随管理器释放。
    private static final Map<SmeltingRecipe, SherdInput> INPUTS = new MapMaker().weakKeys().makeMap();

    private SherdSmeltingRecipes() {}

    /** 烧制和战利品快照使用相同的组件键。缺失与显式空纹饰是不同的输入。 */
    public record SherdInput(@Nullable PotDecorations decorations) {
        /** 从陶片坯件读取匹配键，忽略与纹饰无关的组件。 */
        public static SherdInput from(ItemStack sherd) {
            return new SherdInput(sherd.get(DataComponents.POT_DECORATIONS));
        }
    }

    /** 每次重载使用新配方管理器，保留数据包的同名配方与原有匹配顺序。 */
    public static void register(RecipeManager manager) {
        var recipes = new ArrayList<>(manager.getOrderedRecipes());
        for (var holder : BuiltInRegistries.ITEM.getTagOrEmpty(ItemTags.DECORATED_POT_SHERDS)) {
            Item pattern = holder.value();
            if (!UnfiredDecoratedSherdItem.isPattern(pattern)) {
                continue;
            }

            ResourceLocation key = BuiltInRegistries.ITEM.getKey(pattern);
            ResourceLocation id = BASE_ID.withSuffix("/" + key.getNamespace() + "/" + key.getPath());
            if (manager.byKey(id).isEmpty()) {
                var input = new SherdInput(UnfiredDecoratedSherdItem.decorations(pattern));
                recipes.add(recipe(id, input, pattern));
            }
        }

        // 熔炉会优先尝试上次配方，空白条件必须与所有带组件的坯件互斥。
        if (manager.byKey(BASE_ID).isEmpty()) {
            recipes.add(recipe(BASE_ID, new SherdInput(null), Items.BRICK));
        }
        manager.replaceRecipes(recipes);
    }

    /** 返回生成配方的原料声明，其他来源的配方由其自身规则解释。 */
    public static @Nullable SherdInput inputOf(SmeltingRecipe recipe) {
        return INPUTS.get(recipe);
    }

    private static RecipeHolder<SmeltingRecipe> recipe(ResourceLocation id, SherdInput input, Item output) {
        var ingredient = Services.PLATFORM.sherdIngredient(input.decorations());
        var smelting = new SmeltingRecipe("", CookingBookCategory.MISC, ingredient,
                new ItemStack(output), EXPERIENCE, COOKING_TIME);
        INPUTS.put(smelting, input);
        return new RecipeHolder<>(id, smelting);
    }
}
