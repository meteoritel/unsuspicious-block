package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.MergeMode;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.common.loot.AddTableLootModifier;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

final class NeoForgeLootBuiltins {
    private NeoForgeLootBuiltins() {}

    static @Nullable RuleBranch read(MinecraftServer server, IGlobalLootModifier modifier) {
        return switch (modifier) {
            case NeoForgeLootRuleSource source when source.ruleSourceType() == modifier.getClass() ->
                    source.ruleBranch(server.registryAccess());
            case AddTableLootModifier table when table.getClass() == AddTableLootModifier.class ->
                    NeoForgeLootRuleSource.singleEffect(
                            new RuleEffect.InvokeTable(table.table().location(), MergeMode.APPEND,
                                    LootCallSite.Kind.MODIFIER_SPLIT_RAW, null), new ExactChance(1));
            default -> null;
        };
    }
}
