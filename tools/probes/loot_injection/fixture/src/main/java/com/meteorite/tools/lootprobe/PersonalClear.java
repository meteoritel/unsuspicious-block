package com.meteorite.tools.lootprobe;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.Context;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.Snapshot;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.PersonalLootProvider;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.List;

/** 用原版修复费用表示百分数。真实抽取按全部常规槽读取，刻意覆盖停用槽污染场景。 */
final class PersonalClear extends LootModifier {
    static final MapCodec<PersonalClear> CODEC = RecordCodecBuilder.mapCodec(instance ->
            codecStart(instance).apply(instance, PersonalClear::new));
    private static final int PERCENT = 100;

    private PersonalClear(LootItemCondition[] conditions) {
        super(conditions);
    }

    @Override
    public MapCodec<PersonalClear> codec() {
        return CODEC;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        if (context.getParamOrNull(LootContextParams.THIS_ENTITY) instanceof ServerPlayer player) {
            int percent = Services.ACCESSORY.streamEquippedStacks(player)
                    .filter(stack -> stack.is(Items.AMETHYST_SHARD))
                    .mapToInt(stack -> stack.getOrDefault(DataComponents.REPAIR_COST, 0)).max().orElse(0);
            if (percent > 0 && context.getRandom().nextInt(PERCENT) < percent) {
                drops.clear();
            }
        }
        return drops;
    }

    static final class Provider implements PersonalLootProvider, PersonalLootRule.Reader {
        @Override
        public LootSemanticsRegistry.Target target() {
            return new LootSemanticsRegistry.Target(ResourceLocation.fromNamespaceAndPath(LootProbe.ID, "personal_clear"),
                    LootProbe.ID, "1", null);
        }

        @Override
        public PersonalLootRule bind(ResourceLocation modifierId) {
            var equipment = new EquipmentRequirement(EquipmentRequirement.CURIOS,
                    ResourceLocation.withDefaultNamespace("amethyst_shard"), EquipmentRequirement.Role.THIS_ENTITY);
            return new PersonalLootRule(equipment, TableScope.Unrestricted.INSTANCE,
                    "usb_loot_probe.personal.name", "usb_loot_probe.personal.scope", this);
        }

        private static int percent(Context context) {
            return context.slots().stream()
                    .mapToInt(slot -> slot.components().getOrDefault(DataComponents.REPAIR_COST, -1))
                    .max().orElseThrow();
        }

        @Override
        public String token(Context context) {
            return Integer.toString(percent(context));
        }

        @Override
        public Snapshot read(Context context) {
            int percent = percent(context);
            if (percent < 0) {
                return PersonalLootRule.State.UNREADABLE;
            }
            if (percent == 0) {
                return PersonalLootRule.State.INACTIVE;
            }
            var trigger = new TriggerSpec.ExactChance((double) percent / PERCENT);
            var branch = new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(), List.of(), List.of(),
                    trigger, new RuleEffect.ReplaceAll(List.of()), RuleBranch.BranchNotes.DEFAULT);
            return new PersonalLootRule.Active(new BranchModel.Sequential(List.of(branch)), percent + "%");
        }

        @Override
        public boolean mayAffect(ServerPlayer player, LootContext context) {
            return context.getParamOrNull(LootContextParams.THIS_ENTITY) == player;
        }
    }
}
