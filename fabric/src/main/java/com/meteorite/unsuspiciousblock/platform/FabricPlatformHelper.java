package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.platform.loot.FabricLootInjectionDescriptions;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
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
    public List<DeclaredLootInjection> describeLootInjections(
            ResourceLocation table) {
        return FabricLootInjectionDescriptions.describe(table);
    }

    @Override
    public List<LootModifierRule> lootSimulationModifiers(MinecraftServer server, ResourceLocation root) {
        return FabricLootInjectionDescriptions.describe(root).stream()
                .filter(injection -> injection.mode().equals("replace"))
                .map(injection -> new LootModifierRule(root, List.of(), Operation.REPLACE, injection.chance(),
                        List.of(new ItemStack(BuiltInRegistries.ITEM.get(injection.item()))), null))
                .toList();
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
