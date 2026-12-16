package com.meteorite.unsuspiciousblock.platform.loot.relics;

import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.Context;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.State;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootModifierSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Target;
import com.meteorite.unsuspiciousblock.platform.loot.spi.PersonalLootProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;

import java.util.List;
import java.util.function.Supplier;

/** 空装的公共槽没有列表效果。Greed 的能力读取可能初始化组件，装备场景保留不可读状态。 */
final class GreedLootCompatibility implements LootModifierSemanticsProvider, PersonalLootProvider, PersonalLootRule.Reader {
    private static final String GREED_VERSION = "[0.12.8]";
    private static final Target TARGET = RelicsLootCompatibility.target("greed_loot", GREED_VERSION);
    private static final String KEY = "screen.unsuspiciousblock.archaeology_journal.simulation.personal.relics.greed";
    private static final EquipmentRequirement RING = new EquipmentRequirement(EquipmentRequirement.CURIOS,
            ResourceLocation.fromNamespaceAndPath(RelicsLootCompatibility.MOD, "ring_of_the_seven_deadly_sins"),
            EquipmentRequirement.Role.THIS_THEN_ATTACKING);

    @Override
    public Target target() {
        return TARGET;
    }

    @Override
    public Resolution resolve(ResourceLocation ruleId, IGlobalLootModifier modifier, Supplier<JsonObject> lazyCodecJson,
                              AnalysisContext context) {
        if (!modifier.getClass().getName().equals(RelicsLootCompatibility.PACKAGE + "level.GreedLootModifier")) {
            throw new IllegalArgumentException("Unexpected Greed modifier " + modifier.getClass());
        }
        return new Resolution(new Domain(RelicsLootCompatibility.provenance(TARGET), TableScope.Unrestricted.INSTANCE,
                new BranchModel.Sequential(List.of())), List.of(), null);
    }

    @Override
    public PersonalLootRule bind(ResourceLocation modifierId) {
        return new PersonalLootRule(RING, TableScope.Unrestricted.INSTANCE, KEY, KEY + ".scope", this);
    }

    @Override
    public String token(Context context) {
        return read(context).name();
    }

    @Override
    public State read(Context context) {
        if (context.host().originFact() == LootHost.Fact.ABSENT) return State.NOT_APPLICABLE;
        if (context.address().tableId().getPath().startsWith("blocks/")
                && context.host().fact(LootContextParams.BLOCK_STATE) == LootHost.Fact.ABSENT) {
            return State.NOT_APPLICABLE;
        }
        return State.UNREADABLE;
    }

    @Override
    public boolean mayAffect(ServerPlayer player, LootContext context) {
        return context.hasParam(LootContextParams.ORIGIN);
    }
}
