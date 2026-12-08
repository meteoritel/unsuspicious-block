package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan.FreshContext;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.MergeMode;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.common.loot.AddTableLootModifier;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

import java.util.List;

final class NeoForgeLootBuiltins {
    private NeoForgeLootBuiltins() {}

    static @Nullable RuleBranch read(MinecraftServer server, IGlobalLootModifier modifier) {
        return switch (modifier) {
            case AddItemLootModifier item when item.getClass() == AddItemLootModifier.class -> item.domainBranch();
            case InjectItemLootModifier item when item.getClass() == InjectItemLootModifier.class -> item.domainBranch();
            case AddTableLootModifier table when table.getClass() == AddTableLootModifier.class ->
                    branch(new RuleEffect.InvokeTable(table.table().location(), MergeMode.APPEND,
                            LootCallSite.Kind.MODIFIER_SPLIT_RAW, null), new ExactChance(1));
            case FishingLootModifier fishing when fishing.getClass() == FishingLootModifier.class ->
                    new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(),
                            List.of(new ContextRequirement.RequiresOrigin(), new ContextRequirement.RequiresTool()),
                            List.of(RuntimeLootLinks.MUD_DREDGING_GATE.condition(server.registryAccess())), new ExactChance(1),
                            new RuleEffect.InvokeTable(RuntimeLootLinks.MUD_DREDGING_TABLE, MergeMode.APPEND,
                                    LootCallSite.Kind.MODIFIER_FRESH_RAW, FreshContext.COPY_FISHING_INPUTS), RuleBranch.BranchNotes.DEFAULT);
            default -> null;
        };
    }

    static RuleBranch branch(RuleEffect effect, ExactChance chance) {
        return new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(), List.of(), List.of(), chance, effect,
                RuleBranch.BranchNotes.DEFAULT);
    }
}
