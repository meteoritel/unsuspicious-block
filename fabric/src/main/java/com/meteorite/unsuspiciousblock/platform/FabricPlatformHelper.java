package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.platform.plugin.artifacts.ArtifactsLootConditions;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootInjection;
import net.minecraft.world.item.Item;
import java.util.Set;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.fabricmc.fabric.api.item.v1.EnchantingContext;
import net.fabricmc.fabric.api.recipe.v1.ingredient.DefaultCustomIngredients;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.entity.PotDecorations;
import com.meteorite.unsuspiciousblock.platform.services.IPlatformHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.SemanticVersion;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

/** Fabric 平台实现 */
public class FabricPlatformHelper implements IPlatformHelper {
    private static final int SUPPORTED_ARTIFACTS_MAJOR = 13;

    private static final class ArtifactsLoot {
        private static final boolean ENABLED = FabricLoader.getInstance()
                .getModContainer(ArtifactsLootConditions.MOD_ID)
                .map(container -> container.getMetadata().getVersion())
                .map(version -> version instanceof SemanticVersion semantic
                        && semantic.getVersionComponent(0) == SUPPORTED_ARTIFACTS_MAJOR)
                .orElse(false);
    }

    @Override
    public boolean supportsLootEnchantment(ItemStack stack, Holder<Enchantment> enchantment) {
        return stack.canBeEnchantedWith(enchantment, EnchantingContext.ACCEPTABLE);
    }

    @Override
    public boolean isPrimaryLootEnchantmentItem(ItemStack stack, Holder<Enchantment> enchantment) {
        return stack.canBeEnchantedWith(enchantment, EnchantingContext.PRIMARY) || stack.is(Items.BOOK);
    }

    @Override
    public int effectiveEnchantmentLevel(ItemStack stack, Holder<Enchantment> enchantment) {
        return EnchantmentHelper.getItemEnchantmentLevel(enchantment, stack);
    }

    @Override
    public int lootEnchantability(ItemStack stack) {
        return stack.getItem().getEnchantmentValue();
    }

    @Override
    public String getPlatformName() {
        return "Fabric";
    }

    @Override
    public Ingredient sherdIngredient(@Nullable PotDecorations decorations) {
        var base = Ingredient.of(ModItems.UNFIRED_DECORATED_SHERD);
        if (decorations == null) {
            return DefaultCustomIngredients.components(base, patch -> patch.remove(DataComponents.POT_DECORATIONS));
        }
        return DefaultCustomIngredients.components(base, patch -> patch.set(DataComponents.POT_DECORATIONS, decorations));
    }

    @Override
    public boolean ingredientMatchesByItem(Ingredient ingredient) {
        return !ingredient.requiresTesting();
    }

    @Override
    public LootRuleCapture captureLootRules(MinecraftServer server) {
        var rules = List.of(
                archaeologyReplacement(LootInjection.TRAIL_RUINS_COMMON_ID, ModItems.ANCIENT_COIN, LootInjection.ANCIENT_COIN_CHANCE),
                archaeologyReplacement(LootInjection.TRAIL_RUINS_RARE_ID, ModItems.LOST_PAGE, LootInjection.LOST_PAGE_CHANCE));
        return ArtifactsLoot.ENABLED ? captureArtifactStates(rules) : new LootRuleCapture(rules);
    }

    private static LootRuleCapture captureArtifactStates(List<LootModifierRule> rules) {
        Set<DynamicStateToken> states = ConcurrentHashMap.newKeySet();
        return new LootRuleCapture(rules, (condition, ops) -> {
            var semantic = ArtifactsLootConditions.resolve(condition, ops);
            if (semantic != null && semantic.stateToken() != null) {
                states.add(semantic.stateToken());
            }
            return semantic;
        },
                () -> states.stream().anyMatch(state -> !state.equals(ArtifactsLootConditions.currentState(state))),
                ignored -> captureArtifactStates(rules), ArtifactsLootConditions.STATE_USAGE);
    }

    private static LootModifierRule archaeologyReplacement(ResourceLocation table, Item item, float chance) {
        var id = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "replace/" + table.getPath());
        var scope = new TableScope.ExactTables(Set.of(table));
        var provenance = new RuleProvenance(RuleProvenance.Tier.BUILTIN, id.toString(), "1");
        var branch = new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(), List.of(), List.of(),
                TriggerSpec.ExactChance.fromFloat(chance), new RuleEffect.ReplaceAll(List.of(new ItemStack(item))),
                RuleBranch.BranchNotes.DEFAULT);
        return new LootModifierRule(id, id.getNamespace(), List.of(), new LootModifierRule.Domain(provenance, scope,
                new BranchModel.Sequential(List.of(branch))), List.of(), null);
    }

    @Override
    public boolean isModLoaded(String modId) {
        return FabricLoader.getInstance().isModLoaded(modId);
    }

    @Override
    public @Nullable String getModVersion(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse(null);
    }

    @Override
    public String getModDisplayName(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(container -> container.getMetadata().getName())
                .filter(name -> !name.isBlank())
                .orElse(IPlatformHelper.super.getModDisplayName(modId));
    }

    @Override
    public Path getGameDir() {
        return FabricLoader.getInstance().getGameDir();
    }

}
