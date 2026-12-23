package com.meteorite.unsuspiciousblock.client.plugin.jei;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.client.ui.screen.PotteryWheelScreen;
import com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen;
import com.meteorite.unsuspiciousblock.client.state.ArchaeologyJournalKeyHandler;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.recipe.UnsuspiciousCreationRecipe;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.gui.ingredient.ICraftingGridHelper;
import mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.category.extensions.vanilla.crafting.ICraftingCategoryExtension;
import mezz.jei.api.registration.IExtraIngredientRegistration;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.ISubtypeRegistration;
import mezz.jei.api.registration.IVanillaCategoryExtensionRegistration;
import mezz.jei.api.runtime.IClickableIngredient;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/** JEI 联动入口，注册合成扩展、陶轮台和世界内陶罐烧制指引。 */
@mezz.jei.api.JeiPlugin
public class JeiPlugin implements IModPlugin {
    private static final ResourceLocation PLUGIN_UID =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "jei_plugin");

    @Override
    public @NotNull ResourceLocation getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void registerItemSubtypes(@NotNull ISubtypeRegistration registration) {
        registration.registerSubtypeInterpreter(ModItems.UNFIRED_DECORATED_SHERD, new ISubtypeInterpreter<>() {
            @Override
            public @Nullable Object getSubtypeData(@NotNull ItemStack stack, @NotNull UidContext context) {
                return stack.get(DataComponents.POT_DECORATIONS);
            }

            // JEI 19 的子类型接口要求实现旧配置读取方法，陶片没有旧版字符串标识。
            @Override
            @SuppressWarnings({"deprecation", "RedundantSuppression"})
            public @NotNull String getLegacyStringSubtypeInfo(@NotNull ItemStack stack, @NotNull UidContext context) {
                return "";
            }
        });
    }

    @Override
    public void registerExtraIngredients(@NotNull IExtraIngredientRegistration registration) {
        registration.addExtraItemStacks(PotteryWheelJeiRecipe.createSherdRecipe().outputs());
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        var gui = registration.getJeiHelpers().getGuiHelper();
        registration.addRecipeCategories(new PotteryWheelJeiCategory(gui), new PotFiringJeiCategory(gui));
    }

    @Override
    public void registerVanillaCategoryExtensions(IVanillaCategoryExtensionRegistration registration) {
        registration.getCraftingCategory().addExtension(
                UnsuspiciousCreationRecipe.class,
                new UnsuspiciousCreationCategoryExtension());
    }

    @Override
    public void registerRecipes(@NotNull IRecipeRegistration registration) {
        var heat = PotFiringJeiCategory.HeatSources.fromTag();
        if (!heat.items().isEmpty() || !heat.itemless().isEmpty()) {
            registration.addRecipes(PotFiringJeiCategory.TYPE, List.of(heat));
        }
        registration.addRecipes(PotteryWheelJeiCategory.TYPE, List.of(
                PotteryWheelJeiRecipe.createPotRecipe(),
                PotteryWheelJeiRecipe.createSherdRecipe()));
    }

    @Override
    public void registerRecipeCatalysts(IRecipeCatalystRegistration registration) {
        registration.addRecipeCatalyst(ModItems.POTTERY_WHEEL, PotteryWheelJeiCategory.TYPE);
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        PotteryWheelJeiGuiHandler potteryWheel = new PotteryWheelJeiGuiHandler();
        registration.addGuiScreenHandler(PotteryWheelScreen.class, potteryWheel);
        registration.addGuiContainerHandler(PotteryWheelScreen.class, potteryWheel);
        registration.addGlobalGuiHandler(new JournalJeiGuiHandler(
                registration.getJeiHelpers().getIngredientManager()));
        registration.addGuiScreenHandler(ArchaeologyJournalScreen.class, screen -> {
            // JEI 可能在 Screen.init 完成前查询属性，此时 Screen 的宽高仍为 0。
            int windowWidth = Minecraft.getInstance().getWindow().getGuiScaledWidth();
            int windowHeight = Minecraft.getInstance().getWindow().getGuiScaledHeight();
            int screenWidth = Math.max(2, screen.width > 1 ? screen.width : windowWidth);
            int screenHeight = Math.max(2, screen.height > 1 ? screen.height : windowHeight);
            return new IGuiProperties() {
                @Override
                public @NotNull Class<? extends Screen> screenClass() {
                    return ArchaeologyJournalScreen.class;
                }

                @Override
                public int guiLeft() {
                    return 0;
                }

                @Override
                public int guiTop() {
                    return 0;
                }

                @Override
                public int guiXSize() {
                    return screenWidth;
                }

                @Override
                public int guiYSize() {
                    return screenHeight;
                }

                @Override
                public int screenWidth() {
                    return screenWidth;
                }

                @Override
                public int screenHeight() {
                    return screenHeight;
                }
            };
        });
    }

    @Override
    public void onRuntimeAvailable(@NotNull IJeiRuntime jeiRuntime) {
        ArchaeologyJournalKeyHandler.registerHoveredItemProvider((screen, mouseX, mouseY) -> {
            if (jeiRuntime.getIngredientListOverlay().hasKeyboardFocus()) {
                return Optional.of(ItemStack.EMPTY);
            }
            ItemStack ingredient = jeiRuntime.getIngredientListOverlay()
                    .getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
            if (ingredient == null) {
                ingredient = jeiRuntime.getBookmarkOverlay().getItemStackUnderMouse();
            }
            if (ingredient != null && !ingredient.isEmpty()) {
                return Optional.of(ingredient);
            }
            return jeiRuntime.getScreenHelper()
                    .getClickableIngredientUnderMouse(screen, mouseX, mouseY)
                    .map(IClickableIngredient::getIngredient)
                    .filter(ItemStack.class::isInstance)
                    .map(ItemStack.class::cast)
                    .findFirst();
        });
    }

    @Override
    public void onRuntimeUnavailable() {
        ArchaeologyJournalKeyHandler.clearHoveredItemProvider();
    }

    /** 为不可疑方块特殊配方提供原版工作台布局。 */
    private static final class UnsuspiciousCreationCategoryExtension
            implements ICraftingCategoryExtension<UnsuspiciousCreationRecipe> {
        @Override
        public void setRecipe(RecipeHolder<UnsuspiciousCreationRecipe> recipeHolder,
                              @NotNull IRecipeLayoutBuilder builder,
                              ICraftingGridHelper craftingGridHelper,
                              @NotNull IFocusGroup focuses) {
            UnsuspiciousCreationRecipe recipe = recipeHolder.value();
            List<List<ItemStack>> inputs = List.of(
                    List.of(recipe.getBaseItem().getDefaultInstance()),
                    List.of(ModItems.ARCHAEOLOGICAL_SHOVEL.getDefaultInstance()));
            craftingGridHelper.createAndSetInputs(builder, inputs, 0, 0);
            craftingGridHelper.createAndSetOutputs(
                    builder,
                    List.of(recipe.getOutputItem().getDefaultInstance()));
            builder.setShapeless();
        }
    }
}
