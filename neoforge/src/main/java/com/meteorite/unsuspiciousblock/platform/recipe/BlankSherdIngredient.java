package com.meteorite.unsuspiciousblock.platform.recipe;

import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.crafting.ICustomIngredient;
import net.neoforged.neoforge.common.crafting.IngredientType;
import org.jetbrains.annotations.NotNull;

import java.util.stream.Stream;

/** NeoForge 的组件谓词只能声明已有值，空白陶片需要单独检查组件缺失。 */
public enum BlankSherdIngredient implements ICustomIngredient {
    INSTANCE;

    public static final IngredientType<BlankSherdIngredient> TYPE =
            new IngredientType<>(MapCodec.unit(INSTANCE), StreamCodec.unit(INSTANCE));

    @Override
    public boolean test(@NotNull ItemStack stack) {
        return stack.is(ModItems.UNFIRED_DECORATED_SHERD) && !stack.has(DataComponents.POT_DECORATIONS);
    }

    @Override
    public @NotNull Stream<ItemStack> getItems() {
        return Stream.of(ModItems.UNFIRED_DECORATED_SHERD.getDefaultInstance());
    }

    @Override
    public boolean isSimple() {
        return false;
    }

    @Override
    public @NotNull IngredientType<?> getType() {
        return TYPE;
    }
}
