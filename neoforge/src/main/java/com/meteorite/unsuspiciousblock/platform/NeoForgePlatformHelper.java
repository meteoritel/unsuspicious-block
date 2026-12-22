package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import java.util.function.Function;
import java.util.Optional;
import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics;
import com.meteorite.unsuspiciousblock.core.loottable.rules.ConfigBinding;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootConditionSemantics;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootProbabilityRules;
import com.meteorite.unsuspiciousblock.platform.recipe.BlankSherdIngredient;
import com.meteorite.unsuspiciousblock.platform.services.IPlatformHelper;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.entity.PotDecorations;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ItemAbilities;
import net.neoforged.neoforge.common.ItemAbility;
import net.neoforged.neoforge.common.crafting.DataComponentIngredient;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;

/** NeoForge 平台实现 */
public class NeoForgePlatformHelper implements IPlatformHelper {

    @Override
    public Ingredient sherdIngredient(@Nullable PotDecorations decorations) {
        if (decorations == null) {
            return BlankSherdIngredient.INSTANCE.toVanilla();
        }
        return DataComponentIngredient.of(false, DataComponents.POT_DECORATIONS, decorations,
                ModItems.UNFIRED_DECORATED_SHERD);
    }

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
    public List<LootModifierDiagnostics.Slot> inspectLootModifiers(MinecraftServer server, ResourceLocation target) {
        return NeoForgeLootProbabilityRules.inspect(server, target);
    }

    @Override
    public @Nullable LootModifierDiagnostics.DraftSource lootModifierDraft(MinecraftServer server,
                                                                            ResourceLocation identifier) {
        return NeoForgeLootProbabilityRules.draft(server, identifier);
    }

    @Override
    public Optional<Function<BlackboxLootTrial, Optional<List<ItemStack>>>> isolatedLootReplay() {
        return Optional.of(NeoForgeLootProbabilityRules::probe);
    }

    @Override
    public ResourceLocation initialLootQueryId() {
        return LootTableIdCondition.UNKNOWN_LOOT_TABLE;
    }

    @Override
    public void bindLootTrialQuery(LootContext.Builder builder, ResourceLocation queryId) {
        builder.withQueriedLootTableId(queryId);
    }

    @Override
    public boolean fishingBindsOwnerAsAttacker() {
        return true;
    }

    /** 与全局修改器共用本代声明和 SPI，目录中的普通战利品条件也可登记动态依赖。 */
    @Override
    public boolean canPerformLootAbility(ItemStack stack, String ability) {
        return stack.canPerformAction(ItemAbility.get(ability));
    }

    @Override
    public @Nullable LootConditionSemanticResult resolveLootCondition(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        var semantics = NeoForgeLootProbabilityRules.conditions();
        return semantics == null ? null : semantics.authority().semantic(condition);
    }

    /** 公共声明通过平台读取生效的标准配置。 */
    @Override
    public @Nullable LootConditionSemanticResult resolveLootConfig(ConfigBinding binding) {
        return NeoForgeLootConditionSemantics.resolveConfig(binding);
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
    public @Nullable String getModVersion(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getVersion().toString())
                .orElse(null);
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
    public boolean supportsLootEnchantment(ItemStack stack, Holder<Enchantment> enchantment) {
        return stack.supportsEnchantment(enchantment);
    }

    @Override
    public boolean isPrimaryLootEnchantmentItem(ItemStack stack, Holder<Enchantment> enchantment) {
        return stack.isPrimaryItemFor(enchantment);
    }

    @Override
    public int lootEnchantability(ItemStack stack) {
        return stack.getEnchantmentValue();
    }

    @Override
    public int effectiveEnchantmentLevel(ItemStack stack, Holder<Enchantment> enchantment) {
        return stack.getEnchantmentLevel(enchantment);
    }

    @Override
    public boolean canShearBlock(ItemStack stack) {
        return stack.canPerformAction(ItemAbilities.SHEARS_HARVEST)
                || stack.canPerformAction(ItemAbilities.SHEARS_TRIM);
    }

}
