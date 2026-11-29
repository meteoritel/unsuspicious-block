package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.platform.loot.LootInjectionDescriptions;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootProbabilityRules;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import net.minecraft.world.item.ItemStack;
import com.meteorite.unsuspiciousblock.platform.services.IPlatformHelper;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ItemAbilities;

import java.nio.file.Path;

/** NeoForge 平台实现 */
public class NeoForgePlatformHelper implements IPlatformHelper {

    @Override
    public List<LootModifierRule> lootSimulationModifiers(MinecraftServer server, ResourceLocation root) {
        return NeoForgeLootProbabilityRules.capture(server);
    }

    @Override
    public @Nullable ResourceLocation lootSimulationTableCondition(LootItemCondition condition) {
        return NeoForgeLootProbabilityRules.tableCondition(condition);
    }

    @Override
    public String getPlatformName() {
        return "NeoForge";
    }

    @Override
    public List<DeclaredLootInjection> describeLootInjections(
            ResourceLocation table) {
        return LootInjectionDescriptions.activeFor(table);
    }

    @Override
    public List<InjectionEdge> activeLootTableInjections(MinecraftServer server) {
        var edges = new ArrayList<>(LootInjectionDescriptions.activeTableEdges());
        edges.addAll(NeoForgeLootProbabilityRules.tableEdges(server));
        return List.copyOf(edges);
    }

    @Override
    public List<String> lootInjectionHashInputs(ResourceManager resources)
            throws IOException {
        var input = new ArrayList<>(NeoForgeLootProbabilityRules.orderedIdentity());
        var entries = resources.listResources("loot_modifiers", location -> location.getPath().endsWith(".json"));
        for (var location : entries.keySet().stream().sorted(Comparator.comparing(Object::toString)).toList()) {
            for (var resource : resources.getResourceStack(location)) {
                try (var reader = resource.openAsReader()) {
                    input.add(location + "|" + resource.sourcePackId() + "|"
                            + JsonParser.parseReader(reader).toString());
                }
            }
        }
        return List.copyOf(input);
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
