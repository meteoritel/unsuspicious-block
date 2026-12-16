package com.meteorite.unsuspiciousblock.platform.loot.relics;

import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.Choice;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.relics.RelicLootPool.Filter;
import net.minecraft.advancements.critereon.LocationPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** 用表域挑选互斥的加权池，池中每张票再按实体世界及向零截断的原点过滤。 */
final class RelicLootRules {
    private static final double DOUBLE_RANKS = 0x1.0p53;
    private static final List<ContextRequirement> REQUIREMENTS = List.of(new ContextRequirement.RequiresOrigin(),
            new ContextRequirement.RequiresEntity(ContextRequirement.EntityRole.THIS_ENTITY));

    private RelicLootRules() {}

    static Domain compile(RelicLootPool pool, MinecraftServer server, RuleProvenance source) {
        var tables = new Index<>(server.reloadableRegistries().getKeys(Registries.LOOT_TABLE), ResourceLocation::toString);
        var dimensions = new Index<>(server.levelKeys(), key -> key.location().toString());
        var biomes = new Index<>(server.registryAccess().registryOrThrow(Registries.BIOME).holders().toList(),
                Holder::getRegisteredName);
        Map<ResourceLocation, BitSet> byTable = new LinkedHashMap<>();
        var choices = new ArrayList<Choice>();
        for (var ticket : pool.tickets()) {
            var ids = tables.match(ticket.tables());
            if (ids.isEmpty()) continue;
            var worlds = dimensions.match(ticket.dimensions());
            var allowed = biomes.match(ticket.biomes());
            if (worlds.isEmpty() || allowed.isEmpty()) continue;
            var conditions = new ArrayList<LootItemCondition>();
            if (worlds.size() < dimensions.values.size()) conditions.add(inDimensions(worlds));
            if (allowed.size() < biomes.values.size()) {
                conditions.add(location(null, HolderSet.direct(allowed)));
            }
            // 位号属于票而非物品，同一遗物命中多个模板时分别占据分母和命中质量。
            for (var id : ids) byTable.computeIfAbsent(id, ignored -> new BitSet()).set(choices.size());
            choices.add(new Choice(ticket.weight(), List.of(new ItemStack(ticket.item())), conditions));
        }

        Map<BitSet, Set<ResourceLocation>> groups = new LinkedHashMap<>();
        byTable.forEach((id, mask) -> groups.computeIfAbsent(mask, ignored -> new LinkedHashSet<>()).add(id));
        var trigger = inclusiveChance(pool.chance());
        var branches = new ArrayList<RuleBranch>();
        groups.forEach((mask, ids) -> {
            var selection = new RuleEffect.WeightedSelect(mask.stream().mapToObj(choices::get).toList());
            branches.add(new RuleBranch(new TableScope.ExactTables(ids), List.of(), REQUIREMENTS, List.of(),
                    trigger, selection, RuleBranch.BranchNotes.DEFAULT));
        });
        return new Domain(source, new TableScope.ExactTables(byTable.keySet()), new BranchModel.Sequential(branches));
    }

    // 上游在 nextDouble() 大于门槛时返回，等于门槛的秩也通过。
    private static ExactChance inclusiveChance(double threshold) {
        if (threshold < 0) return new ExactChance(0);
        if (threshold >= 1) return new ExactChance(1);
        return new ExactChance((Math.floor(threshold * DOUBLE_RANKS) + 1) / DOUBLE_RANKS);
    }

    private static LootItemCondition inDimensions(List<ResourceKey<Level>> worlds) {
        if (worlds.size() == 1) return location(worlds.getFirst(), null);
        return AnyOfCondition.anyOf(worlds.stream().<LootItemCondition.Builder>map(world ->
                () -> location(world, null)).toArray(LootItemCondition.Builder[]::new)).build();
    }

    private static LootWorldCondition location(@Nullable ResourceKey<Level> dimension, @Nullable HolderSet<Biome> biomes) {
        var predicate = new LocationPredicate(Optional.empty(), Optional.ofNullable(biomes), Optional.empty(),
                Optional.ofNullable(dimension), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty());
        return new LootWorldCondition(Optional.of(EntityTarget.THIS), true,
                new LocationCheck(Optional.of(predicate), BlockPos.ZERO));
    }

    /** 同一注册表上共享匹配器的展开结果，按注册名稳定排序。 */
    private static final class Index<T> {
        private final Map<String, T> values = new LinkedHashMap<>();
        private final Map<List<Filter>, List<T>> selections = new HashMap<>();

        Index(Collection<T> entries, Function<T, String> name) {
            entries.stream().map(value -> Map.entry(name.apply(value), value)).sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> values.put(entry.getKey(), entry.getValue()));
        }

        List<T> match(List<Filter> filters) {
            return selections.computeIfAbsent(filters, this::expand);
        }

        private List<T> expand(List<Filter> filters) {
            var patterns = filters.stream().map(Filter::compile).toList();
            var matches = new ArrayList<T>();
            values.forEach((name, value) -> {
                for (var pattern : patterns) {
                    if (pattern.matcher(name).matches()) {
                        matches.add(value);
                        break;
                    }
                }
            });
            return List.copyOf(matches);
        }
    }
}
