package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Scope;
import com.meteorite.unsuspiciousblock.platform.loot.LootInjection;
import net.minecraft.world.item.Item;
import java.util.Set;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import com.meteorite.unsuspiciousblock.platform.services.IPlatformHelper;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;

/** Fabric 平台实现 */
public class FabricPlatformHelper implements IPlatformHelper {

    @Override
    public String getPlatformName() {
        return "Fabric";
    }

    @Override
    public List<LootModifierRule> captureLootRules(MinecraftServer server) {
        return List.of(
                archaeologyReplacement(LootInjection.TRAIL_RUINS_COMMON_ID, ModItems.ANCIENT_COIN, LootInjection.ANCIENT_COIN_CHANCE),
                archaeologyReplacement(LootInjection.TRAIL_RUINS_RARE_ID, ModItems.LOST_PAGE, LootInjection.LOST_PAGE_CHANCE));
    }

    private static LootModifierRule archaeologyReplacement(ResourceLocation table, Item item, float chance) {
        return new LootModifierRule(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "replace/" + table.getPath()),
                List.of(), Operation.REPLACE, chance, List.of(new ItemStack(item)), null,
                new Scope(false, Set.of(table), ""));
    }

    @Override
    public boolean isModLoaded(String modId) {
        return FabricLoader.getInstance().isModLoaded(modId);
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
