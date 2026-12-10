package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.Constants;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import com.meteorite.unsuspiciousblock.platform.services.IPlatformHelper;
import net.fabricmc.loader.api.FabricLoader;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/** Fabric 平台实现 */
public class FabricPlatformHelper implements IPlatformHelper {

    @Override
    public String getPlatformName() {
        return "Fabric";
    }

    @Override
    public boolean ingredientMatchesByItem(Ingredient ingredient) {
        return !ingredient.requiresTesting();
    }

    @Override
    public LootRuleCapture captureLootRules(MinecraftServer server) {
        return new LootRuleCapture(List.of(
                archaeologyReplacement(LootInjection.TRAIL_RUINS_COMMON_ID, ModItems.ANCIENT_COIN, LootInjection.ANCIENT_COIN_CHANCE),
                archaeologyReplacement(LootInjection.TRAIL_RUINS_RARE_ID, ModItems.LOST_PAGE, LootInjection.LOST_PAGE_CHANCE)));
    }

    private static LootModifierRule archaeologyReplacement(ResourceLocation table, Item item, float chance) {
        var id = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "replace/" + table.getPath());
        var scope = new TableScope.ExactTables(Set.of(table));
        var provenance = new RuleProvenance(RuleProvenance.Tier.BUILTIN, id.toString(), "1");
        var branch = new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(), List.of(), List.of(),
                TriggerSpec.ExactChance.fromFloat(chance), new RuleEffect.ReplaceAll(List.of(new ItemStack(item))),
                RuleBranch.BranchNotes.DEFAULT);
        return new LootModifierRule(id, id.getNamespace(), List.of(), new LootModifierRule.Domain(provenance, scope,
                new BranchModel.Sequential(List.of(branch))), List.of());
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
