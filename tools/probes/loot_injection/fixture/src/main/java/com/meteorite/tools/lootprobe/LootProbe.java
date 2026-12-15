package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.event.LootTableLoadEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

import java.util.List;

/** 提供同一结构不同运行行为的 GLM 和加载期追加夹具。 */
@Mod(LootProbe.ID)
public final class LootProbe {
    static final String ID = "usb_loot_probe";

    public LootProbe(IEventBus bus, ModContainer container) {
        var config = new ModConfigSpec.Builder();
        config.defineInRange("compatChance", 0.25, 0.0, 1.0);
        container.registerConfig(ModConfig.Type.COMMON, config.build());
        var components = DeferredRegister.create(Registries.DATA_COMPONENT_TYPE, ID);
        components.register("field_mark", () -> DataComponentType.<String>builder()
                .persistent(Codec.STRING)
                .networkSynchronized(ByteBufCodecs.STRING_UTF8)
                .build());
        components.register(bus);

        var modifiers = DeferredRegister.<MapCodec<? extends IGlobalLootModifier>>create(
                NeoForgeRegistries.Keys.GLOBAL_LOOT_MODIFIER_SERIALIZERS, ID);
        modifiers.register("roll", () -> RenamedDraw.CODEC);
        modifiers.register("changed", () -> ChangedDraw.CODEC);
        modifiers.register("direct", () -> DirectDraw.CODEC);
        modifiers.register("observed_clear", () -> ObservedClear.CODEC);
        modifiers.register("observed_filter", () -> ObservedFilter.CODEC);
        modifiers.register("fill_empty", () -> FillEmpty.CODEC);
        modifiers.register("observed_multi_branch", () -> ObservedMultiBranch.CODEC);
        modifiers.register("observed_replacement", () -> ObservedReplacement.CODEC);
        modifiers.register("random_branches", () -> RandomBranches.CODEC);
        modifiers.register("seeded_selection", () -> SeededSelection.CODEC);
        modifiers.register("scope_recovery", () -> ScopeRecovery.CODEC);
        modifiers.register("ability_rewards", () -> AbilityRewards.CODEC);
        modifiers.register("ability_choice", () -> AbilityChoice.CODEC);
        modifiers.register("fresh_draw", () -> FreshDraw.CODEC);
        modifiers.register("unknown_append", () -> ResilienceFixtures.Append.CODEC);
        modifiers.register("unknown_rewrite", () -> ResilienceFixtures.Rewrite.CODEC);
        modifiers.register("world_replacement", () -> ResilienceFixtures.WorldReplacement.CODEC);
        modifiers.register("structure_piece", () -> ResilienceFixtures.Piece.CODEC);
        modifiers.register("deep_paths", () -> DeepPaths.CODEC);
        modifiers.register("declaration_scope", () -> DeclarationScope.CODEC);
        modifiers.register("fallback_draws", () -> FallbackDraws.CODEC);
        modifiers.register("personal_clear", () -> PersonalClear.CODEC);
        LootSemanticsRegistry.registerPersonal(new PersonalClear.Provider());
        modifiers.register("spi_append", () -> SpiAppend.CODEC);
        LootSemanticsRegistry.registerModifier(new SpiAppend.Provider());
        modifiers.register("evolution", () -> EvolutionModifier.CODEC);
        modifiers.register(bus);
        for (var namespace : List.of(ID, "second_probe")) {
            var entries = DeferredRegister.create(Registries.LOOT_POOL_ENTRY_TYPE, namespace);
            var functions = DeferredRegister.create(Registries.LOOT_FUNCTION_TYPE, namespace);
            EvolutionNodes.register(namespace, (name, type) -> entries.register(name, () -> type),
                    (name, type) -> functions.register(name, () -> type));
            entries.register(bus);
            functions.register(bus);
        }
        var conditions = DeferredRegister.create(Registries.LOOT_CONDITION_TYPE, ID);
        conditions.register("guarded_trial", () -> GuardedTrialCondition.TYPE);
        CompatibilityCondition.register(conditions);
        conditions.register(bus);
        var opaque = DeferredRegister.<MapCodec<? extends IGlobalLootModifier>>create(
                NeoForgeRegistries.Keys.GLOBAL_LOOT_MODIFIER_SERIALIZERS, OpaqueDraw.ID);
        opaque.register("draw", () -> OpaqueDraw.CODEC);
        opaque.register(bus);
        NeoForge.EVENT_BUS.addListener(OpaqueDraw::chunkLoaded);
        NeoForge.EVENT_BUS.addListener(this::loaded);
    }

    /** 更新本轮已经装载的实例，保留原集合及资源代身份。 */
    public static void selectFixtureTables(IGlobalLootModifier modifier, List<ResourceLocation> ids) {
        ((DeepPaths) modifier).selectTables(ids);
    }

    private void loaded(LootTableLoadEvent event) {
        if (!event.getName().getNamespace().equals(ID)) return;
        if (event.getName().getPath().equals("archaeology/load")) event.getTable().addPool(gold().build());
        if (event.getName().getPath().equals("archaeology/load_replace")) {
            event.setTable(LootTable.lootTable().setParamSet(LootContextParamSets.CHEST).withPool(gold()).build());
        }
    }

    private LootPool.Builder gold() {
        return LootPool.lootPool().setRolls(ConstantValue.exactly(1)).add(LootItem.lootTableItem(Items.GOLD_INGOT));
    }
}
