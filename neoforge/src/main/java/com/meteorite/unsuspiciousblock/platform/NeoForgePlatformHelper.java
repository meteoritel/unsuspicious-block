package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootProbabilityRules;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import com.meteorite.unsuspiciousblock.platform.services.IPlatformHelper;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ItemAbilities;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;

import java.nio.file.Path;

/** NeoForge 平台实现 */
public class NeoForgePlatformHelper implements IPlatformHelper {

    @Override
    public boolean ingredientMatchesByItem(Ingredient ingredient) {
        return ingredient.isSimple();
    }

    @Override
    public int lootSmeltingYield(int recipeCount) {
        return recipeCount;
    }

    @Override
    public LootRuleCapture captureLootRules(MinecraftServer server) {
        return NeoForgeLootProbabilityRules.capture(server);
    }

    @Override
    public @Nullable ResourceLocation lootSimulationTableCondition(LootItemCondition condition) {
        return NeoForgeLootProbabilityRules.tableCondition(condition);
    }

    @Override
    public ResourceLocation initialLootQueryId() {
        return LootTableIdCondition.UNKNOWN_LOOT_TABLE;
    }

    @Override
    public @Nullable Double lootConfigurationChance(LootItemCondition condition) {
        return NeoForgeLootProbabilityRules.configurationChance(condition);
    }

    @Override
    public String getPlatformName() {
        return "NeoForge";
    }

    @Override
    public boolean isModLoaded(String modId) {
        return ModList.get().isLoaded(modId);
    }

    @Override
    public String getModDisplayName(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getDisplayName())
                .filter(name -> !name.isBlank())
                .orElse(IPlatformHelper.super.getModDisplayName(modId));
    }

    @Override
    public Path getGameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    @Override
    public boolean canShearBlock(ItemStack stack) {
        return stack.canPerformAction(ItemAbilities.SHEARS_HARVEST)
                || stack.canPerformAction(ItemAbilities.SHEARS_TRIM);
    }

}
