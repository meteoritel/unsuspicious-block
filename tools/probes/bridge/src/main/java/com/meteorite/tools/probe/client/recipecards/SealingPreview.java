package com.meteorite.tools.probe.client.recipecards;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapelessRecipe;

/** 为 Wiki 生成基于实际合成结果的封装配方示例。 */
final class SealingPreview {
    static final ResourceLocation PAYLOAD_ID = BuiltInRegistries.ITEM.getKey(Items.DIAMOND);

    private SealingPreview() {
    }

    /** 在已加入世界的客户端用钻石试合成，将有效输入与真实产物交给 JEI 展示。 */
    static RecipeHolder<CraftingRecipe> create(ResourceLocation id, ResourceLocation carrierId) {
        var client = Minecraft.getInstance();
        var connection = client.getConnection();
        var recipe = connection.getRecipeManager().byKey(id).orElseThrow().value();
        var carrier = BuiltInRegistries.ITEM.get(carrierId).getDefaultInstance();
        var payload = Items.DIAMOND.getDefaultInstance();
        var input = CraftingInput.of(2, 1, List.of(carrier, payload));
        if (!(recipe instanceof CraftingRecipe crafting) || !crafting.matches(input, client.level)) {
            throw new IllegalStateException("封装配方拒绝示例输入：" + id);
        }

        var result = crafting.assemble(input, connection.registryAccess());
        var contents = NonNullList.withSize(1, ItemStack.EMPTY);
        result.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).copyInto(contents);
        if (!result.is(carrier.getItem()) || !ItemStack.matches(contents.getFirst(), payload)) {
            throw new IllegalStateException("封装配方产物与示例输入不一致：" + id);
        }

        var ingredients = NonNullList.of(Ingredient.EMPTY, Ingredient.of(carrier), Ingredient.of(payload));
        return new RecipeHolder<>(id,
                new ShapelessRecipe("", CraftingBookCategory.MISC, result, ingredients));
    }
}
