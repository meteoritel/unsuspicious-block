package com.meteorite.unsuspiciousblock.client.plugin.jei;

import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.blockentity.UnfiredDecoratedPotBlockEntity;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.AbstractRecipeCategory;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** 用上下排列的坯件和热源演示世界内烧制，热源只作为催化剂供查询。 */
final class PotFiringJeiCategory extends AbstractRecipeCategory<PotFiringJeiCategory.HeatSources> {
    static final RecipeType<HeatSources> TYPE = RecipeType.create(Constants.MOD_ID, "pot_firing", HeatSources.class);
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "jei/pot_firing");
    private static final String HEAT_SLOT = "heat";
    private static final int WIDTH = 158;
    private static final int INPUT_X = 29;
    private static final int HEAT_Y = 23;
    private static final int ICON_SIZE = 16;
    private final IDrawable slot;
    private final IDrawable arrow;
    private final IDrawable progress;
    private final Component duration = Component.translatable("jei.unsuspiciousblock.pot_firing.duration",
            UnfiredDecoratedPotBlockEntity.FIRING_SECONDS);
    private final Component conditions = Component.translatable("jei.unsuspiciousblock.pot_firing.conditions");

    PotFiringJeiCategory(IGuiHelper gui) {
        super(TYPE, Component.translatable("jei.unsuspiciousblock.category.pot_firing"),
                gui.createDrawableItemStack(Items.DECORATED_POT.getDefaultInstance()), WIDTH, 56);
        slot = gui.getSlotDrawable();
        arrow = gui.getRecipeArrow();
        progress = gui.createAnimatedRecipeArrow(UnfiredDecoratedPotBlockEntity.FIRING_TICKS);
    }

    @Override
    public void setRecipe(@NotNull IRecipeLayoutBuilder builder, HeatSources recipe, @NotNull IFocusGroup focuses) {
        builder.addInputSlot(INPUT_X, 3).setStandardSlotBackground().addItemLike(ModItems.UNFIRED_DECORATED_POT);
        builder.addOutputSlot(113, 13).setOutputSlotBackground().addItemLike(Items.DECORATED_POT);
        var heat = builder.addSlot(RecipeIngredientRole.CATALYST, INPUT_X, HEAT_Y).setSlotName(HEAT_SLOT);
        if (!recipe.items().isEmpty()) heat.addItemStacks(recipe.items());
        // 火等方块没有物品形态，使用 JEI 的空轮播位显示方块图集纹理。
        if (!recipe.itemless().isEmpty()) {
            heat.addOptionalTypedIngredients(Collections.nCopies(recipe.itemless().size(), Optional.empty()));
        }
    }

    @Override
    public void draw(HeatSources recipe, @NotNull IRecipeSlotsView slots, @NotNull GuiGraphics graphics,
                     double mouseX, double mouseY) {
        Minecraft client = Minecraft.getInstance();
        slot.draw(graphics, INPUT_X - 1, HEAT_Y - 1);
        Block block = recipe.displayedBlock(slots);
        if (block != null) {
            // JEI 槽位没有世界坐标，原版入口在 NeoForge 上使用空模型数据。
            @SuppressWarnings({"deprecation", "RedundantSuppression"})
            var sprite = client.getBlockRenderer().getBlockModelShaper().getParticleIcon(block.defaultBlockState());
            graphics.blit(INPUT_X, HEAT_Y, 0, ICON_SIZE, ICON_SIZE, sprite);
        }
        int arrowX = (WIDTH - arrow.getWidth()) / 2;
        arrow.draw(graphics, arrowX, 9);
        progress.draw(graphics, arrowX, 9);
        int color = UiTextScheme.PARCHMENT.body();
        graphics.drawString(client.font, duration, (WIDTH - client.font.width(duration)) / 2, 26, color, false);
        graphics.drawString(client.font, conditions, (WIDTH - client.font.width(conditions)) / 2, 45, color, false);
    }

    @Override
    public void getTooltip(@NotNull ITooltipBuilder tooltip, @NotNull HeatSources recipe, @NotNull IRecipeSlotsView slots,
                           double mouseX, double mouseY) {
        if (mouseX < INPUT_X || mouseX >= INPUT_X + ICON_SIZE || mouseY < HEAT_Y || mouseY >= HEAT_Y + ICON_SIZE) return;
        Block block = recipe.displayedBlock(slots);
        if (block != null) tooltip.add(block.getName());
    }

    @Override
    public @NotNull ResourceLocation getRegistryName(@NotNull HeatSources recipe) {
        return ID;
    }

    record HeatSources(List<ItemStack> items, List<Block> itemless) {
        static HeatSources fromTag() {
            List<ItemStack> items = new ArrayList<>();
            List<Block> itemless = new ArrayList<>();
            for (var holder : BuiltInRegistries.BLOCK.getTagOrEmpty(UnfiredDecoratedPotBlockEntity.HEAT_SOURCES)) {
                var block = holder.value();
                if (block.asItem() == Items.AIR) itemless.add(block);
                else items.add(block.asItem().getDefaultInstance());
            }
            return new HeatSources(items, itemless);
        }

        private @Nullable Block displayedBlock(IRecipeSlotsView slots) {
            if (itemless.isEmpty() || slots.findSlotByName(HEAT_SLOT)
                    .flatMap(IRecipeSlotView::getDisplayedIngredient).isPresent()) return null;
            return itemless.get((int) (Util.getMillis() / 1000 % itemless.size()));
        }
    }
}
