package com.meteorite.tools.lootprobe;

import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootModifierSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.List;
import java.util.function.Supplier;

/** 原生追加与公开 SPI 语义独立构造，便于在有低层声明时验证绑定次序。 */
final class SpiAppend extends LootModifier {
    static final MapCodec<SpiAppend> CODEC = RecordCodecBuilder.mapCodec(instance ->
            codecStart(instance).apply(instance, SpiAppend::new));

    private SpiAppend(LootItemCondition[] conditions) {
        super(conditions);
    }

    @Override
    public MapCodec<SpiAppend> codec() {
        return CODEC;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        drops.add(new ItemStack(Items.LAPIS_LAZULI));
        return drops;
    }

    static final class Provider implements LootModifierSemanticsProvider {
        @Override
        public LootSemanticsRegistry.Target target() {
            return new LootSemanticsRegistry.Target(ResourceLocation.fromNamespaceAndPath(LootProbe.ID, "spi_append"),
                    "probe", "1", null);
        }

        @Override
        public Resolution resolve(ResourceLocation id, IGlobalLootModifier modifier, Supplier<JsonObject> codec,
                                  LootSemanticsRegistry.AnalysisContext context) {
            var scope = TableScope.Unrestricted.INSTANCE;
            var provenance = new RuleProvenance(RuleProvenance.Tier.SPI, "probe", "1");
            var effect = new RuleEffect.AppendItems(List.of(new ItemStack(Items.LAPIS_LAZULI)));
            var branch = new RuleBranch(scope, List.of(), List.of(), List.of(), new TriggerSpec.ExactChance(1),
                    effect, RuleBranch.BranchNotes.DEFAULT);
            var domain = new LootModifierRule.Domain(provenance, scope, new BranchModel.Sequential(List.of(branch)));
            return new Resolution(domain, List.of(), null);
        }
    }
}
