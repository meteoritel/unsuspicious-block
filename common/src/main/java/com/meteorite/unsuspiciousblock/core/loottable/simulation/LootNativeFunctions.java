package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ExplorationMapAssumption;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.CountOperation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.StackEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootStackEnchantmentQueries.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramCompiler.UnsupportedRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Fact;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootSmelting;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.Holder;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.level.storage.loot.ContainerComponentManipulators;
import net.minecraft.world.level.storage.loot.functions.ModifyContainerContents;
import net.minecraft.world.level.storage.loot.functions.SetCustomDataFunction;
import net.minecraft.world.level.storage.loot.functions.CopyCustomDataFunction;
import net.minecraft.world.level.storage.loot.functions.CopyBlockState;
import net.minecraft.world.level.storage.loot.functions.CopyComponentsFunction;
import net.minecraft.world.level.storage.loot.functions.CopyNameFunction;
import net.minecraft.world.level.storage.loot.functions.ApplyBonusCount;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.functions.ApplyExplosionDecay;
import net.minecraft.world.level.storage.loot.functions.EnchantedCountIncreaseFunction;
import net.minecraft.world.level.storage.loot.functions.FillPlayerHead;
import net.minecraft.world.level.storage.loot.functions.SetContainerContents;
import net.minecraft.world.level.storage.loot.functions.SetCustomModelDataFunction;
import net.minecraft.world.level.storage.loot.functions.SmeltItemFunction;
import net.minecraft.world.level.storage.loot.functions.ToggleTooltips;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryCodecs;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.contents.KeybindContents;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Instrument;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import net.minecraft.world.level.storage.loot.functions.EnchantWithLevelsFunction;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import net.minecraft.world.level.storage.loot.functions.ListOperation;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LimitCount;
import net.minecraft.world.level.storage.loot.functions.SetEnchantmentsFunction;
import net.minecraft.world.level.storage.loot.functions.SetComponentsFunction;
import net.minecraft.world.level.storage.loot.functions.SetAttributesFunction;
import net.minecraft.world.level.storage.loot.functions.SetBannerPatternFunction;
import net.minecraft.world.level.storage.loot.functions.SetBookCoverFunction;
import net.minecraft.world.level.storage.loot.functions.SetContainerLootTable;
import net.minecraft.world.level.storage.loot.functions.SetItemFunction;
import net.minecraft.world.level.storage.loot.functions.SetFireworksFunction;
import net.minecraft.world.level.storage.loot.functions.SetFireworkExplosionFunction;
import net.minecraft.world.level.storage.loot.functions.SetOminousBottleAmplifierFunction;
import net.minecraft.world.level.storage.loot.functions.SetInstrumentFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemDamageFunction;
import net.minecraft.world.level.storage.loot.functions.SetLoreFunction;
import net.minecraft.world.level.storage.loot.functions.SetNameFunction;
import net.minecraft.world.level.storage.loot.functions.SetPotionFunction;
import net.minecraft.world.level.storage.loot.functions.SetStewEffectFunction;
import net.minecraft.world.level.storage.loot.functions.SetWritableBookPagesFunction;
import net.minecraft.world.level.storage.loot.functions.SetWrittenBookPagesFunction;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import net.minecraft.world.level.storage.loot.providers.number.NumberProviders;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.jetbrains.annotations.Nullable;

/** 在主线程冻结原生函数的变换、读取值与可能受影响的组件。 */
final class LootNativeFunctions {
    static final String COUNT_MULTIPLIER = "count_multiplier";
    static final String EXPLOSION_COUNT = "explosion_count";
    static final String COUNT_LIMIT = "count_limit";
    private static final int MAX_COUNT_OUTCOMES = 4096;
    private static final int MAX_DAMAGE_OUTCOMES = 4096;
    private static final int MAX_LORE_LINES = 256;
    private static final int MAX_ENCHANTMENT_LEVEL = 255;
    private static final int MAX_EXPLICIT_ENCHANTMENT_OUTCOMES = 4096;
    private static final int MAX_TEXT_RESOLUTION_DEPTH = 100;
    private static final List<LootProgram.Outcome> UNCHANGED = List.of(new LootProgram.Outcome(1, UnaryOperator.identity()));

    private static final Set<DataComponentType<?>> ENCHANTMENTS =
            Set.of(DataComponents.ENCHANTMENTS, DataComponents.STORED_ENCHANTMENTS);
    private static final Map<Class<?>, DataComponentType<?>> COMPONENT_WRITES = Map.of(
            SetAttributesFunction.class, DataComponents.ATTRIBUTE_MODIFIERS,
            SetBannerPatternFunction.class, DataComponents.BANNER_PATTERNS,
            SetBookCoverFunction.class, DataComponents.WRITTEN_BOOK_CONTENT,
            SetWrittenBookPagesFunction.class, DataComponents.WRITTEN_BOOK_CONTENT,
            SetWritableBookPagesFunction.class, DataComponents.WRITABLE_BOOK_CONTENT,
            SetFireworksFunction.class, DataComponents.FIREWORKS,
            SetFireworkExplosionFunction.class, DataComponents.FIREWORK_EXPLOSION);

    private final ServerLevel level;
    private final SimulationProfile profile;
    private final LootTableSourceSnapshot sources;
    private final LootHost host;
    private final LootEnchantmentInputs enchantmentInputs;
    private final LootStackEnchantmentQueries stackEnchantments;
    private final RegistryOps<Tag> observationOps;
    static final String SMELTING = "smelting";
    static final String SMELTING_YIELD = "max_yield";
    private LootSmelting.Matches smelting;

    LootNativeFunctions(ServerLevel level, SimulationProfile profile, LootTableSourceSnapshot sources, LootHost host,
                        LootEnchantmentInputs enchantmentInputs, LootStackEnchantmentQueries stackEnchantments) {
        this.level = level;
        this.profile = profile;
        this.sources = sources;
        this.host = host;
        this.enchantmentInputs = enchantmentInputs;
        this.stackEnchantments = stackEnchantments;
        this.observationOps = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
    }

    LootProgram.Function compile(LootItemFunction function, Gate gate) {
        if (gate.chance() == 0) return new LootProgram.Function(Gate.NEVER, UNCHANGED);
        var bound = bind(function, gate);
        if (bound.input() == null && bound.outcomes() == UNCHANGED && bound.uncertainty() == null) {
            return bound.withInput(StringTag.valueOf("unchanged"));
        }
        return bound;
    }

    private LootProgram.Function bind(LootItemFunction function, Gate gate) {
        Class<?> type = function.getClass();
        if (type == SetItemCountFunction.class) {
            var count = (SetItemCountFunction) function;
            boolean add = count.add;
            Map<Integer, Double> values;
            try {
                values = LootNumberDistribution.integers(count.value, host.values().enchantmentLevel());
            } catch (UnsupportedRule exception) {
                return LootProgram.Function.uncertain(gate, Items.AIR);
            }
            var input = new CompoundTag();
            input.putString("kind", "count");
            input.putBoolean("add", add);
            input.put("distribution", distributionInput(values));
            return new LootProgram.Function(gate, values.entrySet().stream().map(entry ->
                    new LootProgram.Outcome(entry.getValue(), stack -> {
                        stack.setCount((add ? stack.getCount() : 0) + entry.getKey());
                        return stack;
                    }, new LootProgram.CountEffect(add ? CountOperation.ADD : CountOperation.SET, entry.getKey()))).toList()).withInput(input);
        }
        if (type == LimitCount.class) return limitCount(gate, (LimitCount) function);
        if (type == SetItemFunction.class) {
            var setter = (SetItemFunction) function;
            var input = encode(SetItemFunction.CODEC.codec(), setter);
            if (input instanceof CompoundTag fields && fields.contains("item", Tag.TAG_STRING)) {
                var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(fields.getString("item")));
                // 此原生函数不读取 LootContext。
                //noinspection DataFlowIssue
                return transform(gate, stack -> setter.run(stack, null)).withInput(input)
                        .withEffect(StackEffect.NONE.withTransfer(item));
            }
            return LootProgram.Function.uncertain(gate, null);
        }
        if (type == SetContainerLootTable.class) {
            var setter = (SetContainerLootTable) function;
            // 此原生函数不读取 LootContext。
            //noinspection DataFlowIssue
            return transform(gate, stack -> setter.run(stack, null))
                    .withInput(encode(SetContainerLootTable.CODEC.codec(), setter))
                    .withEffect(StackEffect.replace(DataComponents.CONTAINER_LOOT));
        }
        if (type == ApplyBonusCount.class) return applyBonus(gate, (ApplyBonusCount) function);
        if (type == ApplyExplosionDecay.class) return explosionDecay(gate);
        if (type == EnchantedCountIncreaseFunction.class) {
            return host.fact(LootContextParams.ATTACKING_ENTITY) == Fact.ABSENT
                    ? new LootProgram.Function(gate, UNCHANGED) : LootProgram.Function.uncertain(gate, Items.AIR);
        }
        if (type == SetOminousBottleAmplifierFunction.class) {
            var setter = (SetOminousBottleAmplifierFunction) function;
            try {
                var values = LootNumberDistribution.integers(setter.amplifier());
                return new LootProgram.Function(gate, values.entrySet().stream().map(entry ->
                        new LootProgram.Outcome(entry.getValue(), stack -> {
                            stack.set(DataComponents.OMINOUS_BOTTLE_AMPLIFIER, Mth.clamp(entry.getKey(), 0, 4));
                            return stack;
                        })).toList()).withInput(distributionInput(values))
                        .withEffect(StackEffect.replace(DataComponents.OMINOUS_BOTTLE_AMPLIFIER));
            } catch (UnsupportedRule unsupported) {
                return unknownComponent(gate, DataComponents.OMINOUS_BOTTLE_AMPLIFIER, null);
            }
        }
        if (type == CopyNameFunction.class) return copyFromContext(gate, function, Set.of(DataComponents.CUSTOM_NAME));
        if (type == CopyBlockState.class) return copyFromContext(gate, function, Set.of(DataComponents.BLOCK_STATE));
        if (type == CopyComponentsFunction.class) {
            var input = (CompoundTag) encode(CopyComponentsFunction.CODEC.codec(), (CopyComponentsFunction) function);
            Set<DataComponentType<?>> writes = new LinkedHashSet<>();
            if (input != null && input.contains("include")) {
                writes.addAll(componentTypes(input.getList("include", Tag.TAG_STRING)));
            } else {
                BuiltInRegistries.DATA_COMPONENT_TYPE.forEach(writes::add);
            }
            if (input != null) writes.removeAll(componentTypes(input.getList("exclude", Tag.TAG_STRING)));
            return copyFromContext(gate, function, Set.copyOf(writes));
        }
        if (type == SetCustomModelDataFunction.class) {
            var model = (SetCustomModelDataFunction) function;
            Map<Integer, Double> values;
            try {
                values = LootNumberDistribution.integers(model.valueProvider);
            } catch (UnsupportedRule unsupported) {
                return unknownComponent(gate, DataComponents.CUSTOM_MODEL_DATA, null);
            }
            return new LootProgram.Function(gate, values.entrySet().stream().map(entry ->
                    new LootProgram.Outcome(entry.getValue(), stack -> {
                        stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(entry.getKey()));
                        return stack;
                    })).toList())
                    .withEffect(StackEffect.replace(DataComponents.CUSTOM_MODEL_DATA))
                    .withInput(distributionInput(values));
        }
        if (type == ToggleTooltips.class) {
            var toggles = (ToggleTooltips) function;
            var input = encode(ToggleTooltips.CODEC.codec(), toggles);
            if (!(input instanceof CompoundTag fields)) return LootProgram.Function.uncertain(gate, null);
            var ids = fields.getCompound("toggles").getAllKeys();
            Set<DataComponentType<?>> components = ids.stream()
                    .map(id -> Objects.requireNonNull(BuiltInRegistries.DATA_COMPONENT_TYPE.get(ResourceLocation.parse(id))))
                    .collect(Collectors.toUnmodifiableSet());
            // 此原生函数不读取 LootContext。
            //noinspection DataFlowIssue
            return transform(gate, stack -> toggles.run(stack, null))
                    .withEffect(new StackEffect(components, components, Set.of()))
                    .withInput(input);
        }
        if (type == SetContainerContents.class || type == ModifyContainerContents.class) {
            var component = type == SetContainerContents.class ? ((SetContainerContents) function).component
                    : ((ModifyContainerContents) function).component;
            if (ContainerComponentManipulators.ALL_MANIPULATORS.get(component.type()) == component) {
                return unknownComponent(gate, component.type(), null);
            }
        }
        if (type == SetCustomDataFunction.class) {
            var setter = (SetCustomDataFunction) function;
            // 此原生函数不读取 LootContext。
            //noinspection DataFlowIssue
            return transform(gate, stack -> setter.run(stack, null))
                    .withEffect(StackEffect.update(DataComponents.CUSTOM_DATA))
                    .withInput(encode(SetCustomDataFunction.CODEC.codec(), setter));
        }
        if (type == CopyCustomDataFunction.class) {
            return unknownComponent(gate, DataComponents.CUSTOM_DATA, null);
        }
        if (type == FillPlayerHead.class) return copyFromContext(gate, function, Set.of(DataComponents.PROFILE));
        if (type == SmeltItemFunction.class) return smelt(gate);
        if (type == SetNameFunction.class) return name(gate, (SetNameFunction) function);
        if (type == SetLoreFunction.class) return lore(gate, (SetLoreFunction) function);
        if (type == SetInstrumentFunction.class) return instrument(gate, (SetInstrumentFunction) function);
        if (type == SetEnchantmentsFunction.class) return setEnchantments(gate, (SetEnchantmentsFunction) function);
        if (type == SetComponentsFunction.class) return components(gate, (SetComponentsFunction) function);
        if (type == SetPotionFunction.class) {
            var setter = (SetPotionFunction) function;
            var potion = setter.potion;
            // 此原生函数不读取 LootContext。
            //noinspection DataFlowIssue
            var transform = transform(gate, stack -> setter.run(stack, null))
                    .withEffect(StackEffect.update(DataComponents.POTION_CONTENTS));
            var key = potion.unwrapKey().orElse(null);
            if (key == null) return transform;
            var input = new CompoundTag();
            input.putString("kind", "potion");
            input.putString("id", key.location().toString());
            return transform.withInput(input);
        }
        if (type == SetItemDamageFunction.class) return damage(gate, (SetItemDamageFunction) function);
        if (type == ExplorationMapFunction.class) {
            var map = (ExplorationMapFunction) function;
            Boolean located = mapLocation(map, host.origin(), level, sources, profile);
            if (Boolean.FALSE.equals(located)) return new LootProgram.Function(gate, UNCHANGED);
            var outcomes = List.of(new LootProgram.Outcome(1, stack -> stack.is(Items.MAP)
                    ? new ItemStack(Items.FILLED_MAP) : stack));
            return new LootProgram.Function(located == null ? gate.and(new Gate(1, UnknownReason.EXPLORATION_MAP)) : gate,
                    outcomes).withInput(StringTag.valueOf("exploration_map"));
        }
        if (type == EnchantRandomlyFunction.class) return enchantRandomly(gate, (EnchantRandomlyFunction) function);
        if (type == EnchantWithLevelsFunction.class) return enchantWithLevels(gate, (EnchantWithLevelsFunction) function);
        if (type == SetStewEffectFunction.class) return stew(gate, (SetStewEffectFunction) function);
        var component = COMPONENT_WRITES.get(type);
        if (component != null) return unknownComponent(gate, component, null);
        return LootProgram.Function.uncertain(gate, null);
    }

    private static Set<DataComponentType<?>> componentTypes(ListTag ids) {
        return ids.stream().map(id -> BuiltInRegistries.DATA_COMPONENT_TYPE.get(ResourceLocation.parse(id.getAsString())))
                .collect(Collectors.toSet());
    }

    private LootProgram.Function copyFromContext(Gate gate, LootItemFunction function, Set<DataComponentType<?>> writes) {
        if (writes.isEmpty() || function.getReferencedContextParams().stream()
                .allMatch(param -> host.fact(param) == LootHost.Fact.ABSENT)) {
            return new LootProgram.Function(gate, UNCHANGED);
        }
        var input = new CompoundTag();
        input.putString("kind", "context_components");
        var ids = new ListTag();
        writes.stream().map(component -> Objects.requireNonNull(BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(component))).sorted()
                .forEach(id -> ids.add(StringTag.valueOf(id.toString())));
        input.put("writes", ids);
        return new LootProgram.Function(gate, UNCHANGED)
                .withEffect(new StackEffect(Set.of(), writes, Set.of()))
                .withUncertainty(UnknownReason.WORLD_FACT).withInput(input);
    }

    private LootProgram.Function applyBonus(Gate gate, ApplyBonusCount function) {
        if (host.toolFact() == Fact.ABSENT) return new LootProgram.Function(gate, UNCHANGED);
        if (host.toolFact() == Fact.UNBOUND) return LootProgram.Function.uncertain(gate, Items.AIR);
        if (!(encode(ApplyBonusCount.CODEC.codec(), function) instanceof CompoundTag fields)) {
            return LootProgram.Function.uncertain(gate, Items.AIR);
        }
        var enchantment = sources.bonusEnchantment(function);
        var enchantmentLevel = enchantment == null ? null : enchantmentInputs.levels().get(enchantment);
        if (enchantmentLevel == null) {
            return LootProgram.Function.uncertain(gate, Items.AIR);
        }
        var parameters = fields.getCompound("parameters");
        var formula = ResourceLocation.parse(fields.getString("formula"));
        Map<Integer, Double> values = new LinkedHashMap<>();
        boolean multiply = false;
        try {
            switch (formula.getPath()) {
                case "ore_drops" -> {
                    if (enchantmentLevel >= MAX_COUNT_OUTCOMES) {
                        return LootProgram.Function.uncertain(gate, Items.AIR);
                    }
                    if (enchantmentLevel == 0) return new LootProgram.Function(gate, UNCHANGED);
                    multiply = true;
                    double mass = 1.0 / (enchantmentLevel + 2);
                    values.put(1, 2 * mass);
                    for (int factor = 2; factor <= enchantmentLevel + 1; factor++) {
                        values.put(factor, mass);
                    }
                }
                case "uniform_bonus_count" -> {
                    int limit = parameters.getInt("bonusMultiplier") * enchantmentLevel + 1;
                    if (limit <= 0 || limit > MAX_COUNT_OUTCOMES) {
                        return LootProgram.Function.uncertain(gate, Items.AIR);
                    }
                    for (int bonus = 0; bonus < limit; bonus++) {
                        values.put(bonus, 1.0 / limit);
                    }
                }
                case "binomial_with_bonus_count" -> {
                    int trials = Math.max(0, enchantmentLevel + parameters.getInt("extra"));
                    double chance = LootProbabilityMath.floatChance(parameters.getFloat("probability"));
                    values = LootNumberDistribution.binomial(trials, chance, formula.toString());
                }
                default -> {
                    return LootProgram.Function.uncertain(gate, Items.AIR);
                }
            }
        } catch (UnsupportedRule exceeded) {
            return LootProgram.Function.uncertain(gate, Items.AIR);
        }

        var input = new CompoundTag();
        input.putString("kind", multiply ? COUNT_MULTIPLIER : "count");
        input.put("distribution", distributionInput(values));
        return new LootProgram.Function(gate, bonusOutcomes(values, multiply)).withInput(input);
    }

    private static List<LootProgram.Outcome> bonusOutcomes(Map<Integer, Double> values, boolean multiply) {
        var outcomes = new ArrayList<LootProgram.Outcome>();
        for (var value : values.entrySet()) {
            int amount = value.getKey();
            UnaryOperator<ItemStack> transform;
            if (multiply) {
                transform = stack -> {
                    stack.setCount(stack.getCount() * amount);
                    return stack;
                };
            } else {
                transform = stack -> {
                    stack.grow(amount);
                    return stack;
                };
            }
            outcomes.add(new LootProgram.Outcome(value.getValue(), transform, new LootProgram.CountEffect(multiply ? CountOperation.MULTIPLY : CountOperation.ADD, amount)));
        }
        return List.copyOf(outcomes);
    }

    private LootProgram.Function explosionDecay(Gate gate) {
        if (host.fact(LootContextParams.EXPLOSION_RADIUS) == Fact.ABSENT) {
            return new LootProgram.Function(gate, UNCHANGED);
        }
        Float radius = host.values().explosionRadius();
        if (radius == null) return LootProgram.Function.uncertain(gate, Items.AIR);
        double chance = LootProbabilityMath.floatChance(Math.nextUp(1.0F / radius));
        var input = new CompoundTag();
        input.putString("kind", EXPLOSION_COUNT);
        input.putDouble("chance", chance);
        return LootProgram.Function.dynamic(gate, LootNumberDistribution.MAX_VALUES, stack ->
                LootNumberDistribution.binomial(stack.getCount(), chance, EXPLOSION_COUNT).entrySet().stream()
                        .map(value -> countLimit(value.getValue(), value.getKey(), value.getKey())).toList())
                .withInput(input);
    }

    private LootProgram.Function limitCount(Gate gate, LimitCount limit) {
        var encoded = encode(LimitCount.CODEC.codec(), limit);
        if (!(encoded instanceof CompoundTag fields)) return LootProgram.Function.uncertain(gate, Items.AIR);
        var input = new CompoundTag();
        input.putString("kind", COUNT_LIMIT);
        input.put("range", Objects.requireNonNull(fields.get("limit")));
        if (fields.contains("limit", Tag.TAG_ANY_NUMERIC)) {
            int count = fields.getInt("limit");
            return new LootProgram.Function(gate, List.of(countLimit(1, count, count))).withInput(input);
        }
        var range = fields.getCompound("limit");
        try {
            var min = countBound(range, "min", Integer.MIN_VALUE);
            var max = countBound(range, "max", Integer.MAX_VALUE);
            if (min.size() <= MAX_COUNT_OUTCOMES / max.size()) {
                List<LootProgram.Outcome> outcomes = new ArrayList<>();
                min.forEach((lower, lowerChance) -> max.forEach((upper, upperChance) ->
                        outcomes.add(countLimit(lowerChance * upperChance, lower, upper))));
                return new LootProgram.Function(gate, List.copyOf(outcomes)).withInput(input);
            }
        } catch (UnsupportedRule unsupported) {
            return LootProgram.Function.uncertain(gate, Items.AIR);
        }
        return LootProgram.Function.uncertain(gate, Items.AIR);
    }

    private Map<Integer, Double> countBound(CompoundTag range, String key, int fallback) {
        return range.contains(key) ? LootNumberDistribution.integers(
                NumberProviders.CODEC.parse(observationOps, range.get(key)).getOrThrow(), host.values().enchantmentLevel()) : Map.of(fallback, 1.0);
    }

    private static LootProgram.Outcome countLimit(double chance, int lower, int upper) {
        var operation = lower == upper ? CountOperation.SET : CountOperation.CLAMP;
        return new LootProgram.Outcome(chance, stack -> {
            stack.setCount(Mth.clamp(stack.getCount(), lower, upper));
            return stack;
        }, new LootProgram.CountEffect(operation, upper, lower));
    }

    private LootProgram.Function smelt(Gate gate) {
        if (smelting == null) smelting = LootSmelting.capture(level);
        var captured = smelting;
        if (captured.conditional().isEmpty()) {
            var input = new CompoundTag();
            input.putString("kind", SMELTING);
            input.putInt(SMELTING_YIELD, captured.maxYield());
            return transform(gate, stack -> {
                var match = captured.first().get(stack.getItem());
                return match == null ? stack : smeltStack(stack, match.result());
            }).withInput(input);
        }

        return LootProgram.Function.dynamic(gate, 1 + captured.conditional().size(), stack -> {
            if (stack.isEmpty()) return UNCHANGED;
            return captured.results(stack.getItem()).stream().map(result ->
                    new LootProgram.Outcome(1, input -> smeltStack(input, result))).toList();
        }).withUncertainty(UnknownReason.UNSUPPORTED_EXECUTION);
    }

    private static ItemStack smeltStack(ItemStack input, ItemStack result) {
        return input.isEmpty() || result.isEmpty() ? input
                : result.copyWithCount(input.getCount() * LootSmelting.yieldPerInput(result));
    }

    private LootProgram.Function name(Gate gate, SetNameFunction function) {
        if (function.name.isEmpty()) return new LootProgram.Function(gate, UNCHANGED);
        var target = function.target.component();
        var text = function.name.orElseThrow().copy();
        var input = encode(SetNameFunction.CODEC.codec(), function);
        boolean unresolved = function.resolutionContext.isPresent() && mayResolve(function)
                && needsSource(text, 0);
        return textEffect(transform(gate, stack -> {
            stack.set(target, text);
            return stack;
        }), input, StackEffect.replace(target), unresolved);
    }

    private LootProgram.Function lore(Gate gate, SetLoreFunction function) {
        var source = encode(SetLoreFunction.CODEC.codec(), function);
        if (!(source instanceof CompoundTag fields)) {
            return unknownComponent(gate, DataComponents.LORE, source);
        }
        var operation = ListOperation.codec(MAX_LORE_LINES).codec().parse(observationOps, fields).getOrThrow();
        var lines = ComponentSerialization.CODEC.listOf().parse(observationOps, fields.get("lore")).getOrThrow();
        boolean unresolved = mayResolve(function) && lines.stream().anyMatch(line -> needsSource(line, 0));
        var effect = operation instanceof ListOperation.ReplaceAll
                ? StackEffect.replace(DataComponents.LORE) : StackEffect.update(DataComponents.LORE);
        return textEffect(transform(gate, stack -> {
            stack.update(DataComponents.LORE, ItemLore.EMPTY,
                    lore -> new ItemLore(operation.apply(lore.lines(), lines, MAX_LORE_LINES)));
            return stack;
        }), source, effect, unresolved);
    }

    private boolean mayResolve(LootItemFunction function) {
        return function.getReferencedContextParams().stream()
                .anyMatch(param -> host.fact(param) != Fact.ABSENT);
    }

    private static boolean needsSource(Component text, int depth) {
        // ComponentUtils.updateForEntity 只对这些节点和 SHOW_TEXT 递归解析。
        if (depth > MAX_TEXT_RESOLUTION_DEPTH) return false;
        switch (text.getContents()) {
            case PlainTextContents ignored -> { }
            case KeybindContents ignored -> { }
            case TranslatableContents translated -> {
                for (Object arg : translated.getArgs()) {
                    if (arg instanceof Component component && needsSource(component, depth + 1)) return true;
                }
            }
            default -> {
                return true;
            }
        }
        var hover = text.getStyle().getHoverEvent();
        if (hover != null) {
            var hovered = hover.getValue(HoverEvent.Action.SHOW_TEXT);
            if (hovered != null && needsSource(hovered, depth + 1)) return true;
        }
        return text.getSiblings().stream().anyMatch(sibling -> needsSource(sibling, depth + 1));
    }

    private static LootProgram.Function textEffect(LootProgram.Function function, @Nullable Tag input,
                                                    StackEffect effect, boolean unresolved) {
        var result = function.withEffect(effect).withInput(input);
        return unresolved ? result.withUncertainty(UnknownReason.WORLD_FACT) : result;
    }

    private static LootProgram.Function unknownComponent(Gate gate, DataComponentType<?> component, @Nullable Tag input) {
        var captured = input == null ? StringTag.valueOf("unknown_component:" + BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(component))
                : input;
        return new LootProgram.Function(gate, UNCHANGED).withEffect(StackEffect.update(component))
                .withUncertainty(UnknownReason.UNSUPPORTED_EXECUTION).withInput(captured);
    }

    private LootProgram.Function instrument(Gate gate, SetInstrumentFunction function) {
        var source = encode(SetInstrumentFunction.CODEC.codec(), function);
        if (!(source instanceof CompoundTag fields)) {
            return unknownComponent(gate, DataComponents.INSTRUMENT, source);
        }
        var tag = TagKey.hashedCodec(Registries.INSTRUMENT).parse(observationOps, fields.get("options")).getOrThrow();
        // InstrumentItem.setRandom 直接读取内建注册表上的生效标签。
        List<Holder<Instrument>> instruments = BuiltInRegistries.INSTRUMENT.getTag(tag)
                .map(options -> options.stream().toList()).orElse(List.of());
        if (instruments.isEmpty()) return new LootProgram.Function(gate, UNCHANGED);
        var candidates = new CompoundTag();
        candidates.putString("kind", "instrument");
        var members = new ListTag();
        for (var instrument : instruments) {
            members.add(StringTag.valueOf(Objects.requireNonNull(
                    BuiltInRegistries.INSTRUMENT.getKey(instrument.value())).toString()));
        }
        candidates.put("members", members);
        var outcomes = instruments.stream().map(instrument -> new LootProgram.Outcome(1.0 / instruments.size(), stack -> {
            stack.set(DataComponents.INSTRUMENT, instrument);
            return stack;
        })).toList();
        return new LootProgram.Function(gate, outcomes).withEffect(StackEffect.replace(DataComponents.INSTRUMENT))
                .withInput(candidates);
    }

    private LootProgram.Function setEnchantments(Gate gate, SetEnchantmentsFunction function) {
        var source = encode(SetEnchantmentsFunction.CODEC.codec(), function);
        var effect = new StackEffect(ENCHANTMENTS, ENCHANTMENTS, Set.of()).withTransfer(Items.ENCHANTED_BOOK);
        if (!(source instanceof CompoundTag fields)) {
            return unknownEnchantments(gate, source, effect, UnknownReason.UNSUPPORTED_EXECUTION);
        }
        Map<Holder<Enchantment>, NumberProvider> providers = fields.contains("enchantments")
                ? Codec.unboundedMap(Enchantment.CODEC, NumberProviders.CODEC)
                .parse(observationOps, fields.get("enchantments")).getOrThrow() : Map.of();
        var selections = new LinkedHashMap<Holder<Enchantment>, Map<Integer, Double>>();
        boolean add = fields.getBoolean("add");
        int maximum = 1;
        for (var selected : providers.entrySet()) {
            Map<Integer, Double> values;
            try {
                values = LootNumberDistribution.integers(selected.getValue());
            } catch (UnsupportedRule unsupported) {
                return unknownEnchantments(gate, source, effect, UnknownReason.UNSUPPORTED_EXECUTION);
            }
            if (values.size() > MAX_EXPLICIT_ENCHANTMENT_OUTCOMES / maximum) {
                return unknownEnchantments(gate, source, effect, UnknownReason.BUDGET_EXHAUSTED);
            }
            maximum *= values.size();
            selections.put(selected.getKey(), values);
        }
        return LootProgram.Function.dynamic(gate, maximum, stack -> EnchantmentHelper.canStoreEnchantments(stack)
                || stack.is(Items.BOOK) ? explicitLevels(selections, add) : UNCHANGED)
                .withEffect(effect).withInput(source);
    }

    private LootProgram.Function components(Gate gate, SetComponentsFunction function) {
        var encoded = encode(SetComponentsFunction.CODEC.codec(), function);
        if (!(encoded instanceof CompoundTag fields)) return LootProgram.Function.uncertain(gate, null);
        var patch = DataComponentPatch.CODEC.parse(observationOps, fields.get("components")).getOrThrow();
        Set<DataComponentType<?>> writes = patch.entrySet().stream().map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
        return transform(gate, stack -> {
            stack.applyComponentsAndValidate(patch);
            return stack;
        }).withEffect(new StackEffect(Set.of(DataComponents.MAX_DAMAGE, DataComponents.MAX_STACK_SIZE, DataComponents.CONTAINER),
                writes, Set.of())).withInput(componentPatchInput(fields.get("components")));
    }

    private static List<LootProgram.Outcome> explicitLevels(Map<Holder<Enchantment>, Map<Integer, Double>> selections,
                                                            boolean add) {
        List<LootProgram.Outcome> outcomes = List.of(new LootProgram.Outcome(1, LootNativeFunctions::prepareExplicitBook));
        for (var selection : selections.entrySet()) {
            var next = new ArrayList<LootProgram.Outcome>();
            for (var before : outcomes) {
                for (var level : selection.getValue().entrySet()) {
                    next.add(new LootProgram.Outcome(before.chance() * level.getValue(), stack -> {
                        var result = before.transform().apply(stack);
                        EnchantmentHelper.updateEnchantments(result, enchantments -> {
                            int existing = add ? enchantments.getLevel(selection.getKey()) : 0;
                            enchantments.set(selection.getKey(), Mth.clamp(existing + level.getKey(), 0, MAX_ENCHANTMENT_LEVEL));
                        });
                        return result;
                    }));
                }
            }
            outcomes = next;
        }
        return outcomes;
    }

    private static ItemStack prepareExplicitBook(ItemStack stack) {
        // SetEnchantmentsFunction 使用 transmuteCopy 保留计数和组件补丁。
        if (!stack.is(Items.BOOK)) return stack;
        var result = stack.transmuteCopy(Items.ENCHANTED_BOOK);
        result.set(DataComponents.STORED_ENCHANTMENTS, result.remove(DataComponents.ENCHANTMENTS));
        return result;
    }

    private static LootProgram.Function unknownEnchantments(Gate gate, @Nullable Tag source, StackEffect effect,
                                                            UnknownReason reason) {
        return transform(gate, LootNativeFunctions::prepareExplicitBook)
                .withEffect(effect).withInput(source).withUncertainty(reason);
    }

    <T> @Nullable Tag encode(Codec<T> codec, T value) {
        return codec.encodeStart(observationOps, value).result().orElse(null);
    }

    static @Nullable Boolean mapLocation(ExplorationMapFunction map, boolean origin, ServerLevel level,
                                         LootTableSourceSnapshot sources, SimulationProfile profile) {
        if (!origin || level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .getTag(map.destination).stream().noneMatch(tag -> tag.size() > 0)) return false;
        var meta = sources.computeFunctionMeta(map, ExplorationMapMeta.class, ops -> {
            var encoded = ExplorationMapFunction.CODEC.codec().encodeStart(ops, map).getOrThrow().getAsJsonObject();
            return new ExplorationMapMeta(ExplorationMapAssumption.identity(map, encoded));
        });
        return profile.conditionOutcome(meta.identity());
    }

    private record ExplorationMapMeta(ConditionIdentity identity) {}
    private record EnchantRandomlyMeta(List<Holder<Enchantment>> candidates, boolean onlyCompatible, int maxOutcomes) {}
    private record EnchantWithLevelsMeta(List<Holder<Enchantment>> candidates, Map<Integer, Double> levels, UnknownReason reason) {}
    private record StewMeta(@Nullable List<LootProgram.Outcome> outcomes, Tag input) {}

    private LootProgram.Function enchantRandomly(Gate gate, EnchantRandomlyFunction enchant) {
        var meta = this.sources.computeFunctionMeta(enchant, EnchantRandomlyMeta.class, ops -> {
            var source = EnchantRandomlyFunction.CODEC.codec().encodeStart(ops, enchant).getOrThrow().getAsJsonObject();
            List<Holder<Enchantment>> candidates = enchantmentOptions(level, source, ops).getOrThrow();
            boolean onlyCompatible = !source.has("only_compatible") || source.get("only_compatible").getAsBoolean();
            int maxOutcomes = candidates.stream().mapToInt(holder -> holder.value().getMaxLevel() - holder.value().getMinLevel() + 1).sum();
            return new EnchantRandomlyMeta(List.copyOf(candidates), onlyCompatible, maxOutcomes);
        });
        List<Holder<Enchantment>> candidates = meta.candidates();
        if (candidates.isEmpty()) return new LootProgram.Function(gate, UNCHANGED);
        boolean onlyCompatible = meta.onlyCompatible();
        var effect = new StackEffect(ENCHANTMENTS, ENCHANTMENTS, Set.of()).withTransfer(Items.ENCHANTED_BOOK);
        if (onlyCompatible) {
            effect = effect.readingEntireStack();
        }
        return LootProgram.Function.dynamic(gate, meta.maxOutcomes(), stack -> {
            var eligible = candidates;
            if (onlyCompatible && !stack.is(Items.BOOK)) {
                eligible = stackEnchantments.resolve(enchant, stack, candidateStack -> new Selection(0,
                        candidates.stream().filter(holder -> Services.PLATFORM.supportsLootEnchantment(candidateStack, holder))
                                .toList())).candidates();
            }
            if (eligible.isEmpty()) return UNCHANGED;
            List<LootProgram.Outcome> outcomes = new ArrayList<>();
            for (var holder : eligible) {
                int min = holder.value().getMinLevel();
                int max = holder.value().getMaxLevel();
                double chance = 1.0 / eligible.size() / (max - min + 1);
                for (int selectedLevel = min; selectedLevel <= max; selectedLevel++) {
                    int value = selectedLevel;
                    outcomes.add(new LootProgram.Outcome(chance, input -> {
                        ItemStack result = input.is(Items.BOOK) ? new ItemStack(Items.ENCHANTED_BOOK) : input;
                        result.enchant(holder, value);
                        return result;
                    }));
                }
            }
            return outcomes;
        }).withEffect(effect).withInput(enchantmentInput(candidates, onlyCompatible, null));
    }

    static DataResult<List<Holder<Enchantment>>> enchantmentOptions(ServerLevel level, JsonObject source,
                                                                    DynamicOps<JsonElement> ops) {
        if (source.has("options")) {
            return RegistryCodecs.homogeneousList(Registries.ENCHANTMENT).parse(ops, source.get("options"))
                    .map(options -> options.stream().toList());
        }
        return DataResult.success(level.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                .holders().<Holder<Enchantment>>map(holder -> holder).toList());
    }

    private LootProgram.Function enchantWithLevels(Gate gate, EnchantWithLevelsFunction enchant) {
        var meta = this.sources.computeFunctionMeta(enchant, EnchantWithLevelsMeta.class, ops -> {
            var source = EnchantWithLevelsFunction.CODEC.codec().encodeStart(ops, enchant).getOrThrow()
                    .getAsJsonObject();
            List<Holder<Enchantment>> candidates = enchantmentOptions(level, source, ops).getOrThrow();
            var provider = NumberProviders.CODEC.parse(ops, source.get("levels")).getOrThrow();
            Map<Integer, Double> levels;
            UnknownReason reason;
            try {
                levels = LootNumberDistribution.integers(provider);
                reason = UnknownReason.ENCHANTMENT_LEVELS;
            } catch (UnsupportedRule unsupported) {
                levels = Map.of();
                reason = UnknownReason.UNSUPPORTED_EXECUTION;
            }
            return new EnchantWithLevelsMeta(candidates, Map.copyOf(levels), reason);
        });
        return LootProgram.Function.levelEnchantments(gate, stack -> {
            var selection = stackEnchantments.resolve(enchant, stack, candidateStack -> {
                int enchantability = Services.PLATFORM.lootEnchantability(candidateStack);
                var eligible = enchantability <= 0 ? List.<Holder<Enchantment>>of()
                        : meta.candidates().stream()
                        .filter(holder -> Services.PLATFORM.isPrimaryLootEnchantmentItem(candidateStack, holder)).toList();
                return new Selection(enchantability, eligible);
            });
            return LootEnchantmentDistribution.levels(selection.enchantability(), selection.candidates(), meta.levels());
        }, meta.reason())
                .withEffect(new StackEffect(ENCHANTMENTS, ENCHANTMENTS, Set.of()).withTransfer(Items.ENCHANTED_BOOK)
                        .readingEntireStack())
                .withInput(enchantmentInput(meta.candidates(), true, meta.levels()));
    }

    static CompoundTag enchantmentInput(List<Holder<Enchantment>> candidates, boolean compatible,
                                         @Nullable Map<Integer, Double> levels) {
        var input = new CompoundTag();
        input.putString("kind", levels == null ? "enchant_randomly" : "enchant_with_levels");
        input.putBoolean("compatible", compatible);
        var options = new ListTag();
        for (var candidate : candidates) {
            var enchantment = candidate.value();
            var option = new CompoundTag();
            option.putString("id", candidate.unwrapKey().orElseThrow().location().toString());
            var costs = new CompoundTag();
            for (int level = enchantment.getMinLevel(); level <= enchantment.getMaxLevel(); level++) {
                costs.putIntArray(Integer.toString(level), levels == null ? new int[0]
                        : new int[] {enchantment.getMinCost(level), enchantment.getMaxCost(level)});
            }
            option.put("levels", costs);
            if (levels != null) {
                option.putInt("weight", enchantment.getWeight());
                var exclusive = new ListTag();
                enchantment.exclusiveSet().stream().map(Holder::getRegisteredName).sorted()
                        .forEach(id -> exclusive.add(StringTag.valueOf(id)));
                option.put("exclusive", exclusive);
            }
            if (compatible) {
                option.put("supported", itemIds(enchantment.definition().supportedItems()));
                if (levels != null) enchantment.definition().primaryItems()
                        .ifPresent(items -> option.put("primary", itemIds(items)));
            }
            options.add(option);
        }
        input.put("options", options);
        if (levels != null) input.put("distribution", distributionInput(levels));
        return input;
    }

    private static CompoundTag distributionInput(Map<Integer, Double> chances) {
        var values = new CompoundTag();
        chances.forEach((value, chance) -> values.putDouble(Integer.toString(value), chance));
        return values;
    }

    private static ListTag itemIds(HolderSet<Item> items) {
        var result = new ListTag();
        items.stream().map(item -> BuiltInRegistries.ITEM.getKey(item.value())).sorted()
                .forEach(id -> result.add(StringTag.valueOf(id.toString())));
        return result;
    }

    private LootProgram.Function damage(Gate gate, SetItemDamageFunction function) {
        var transform = LootProgram.Function.dynamic(gate, MAX_DAMAGE_OUTCOMES, stack -> {
            if (!stack.isDamageableItem()) return UNCHANGED;
            int max = stack.getMaxDamage();
            float existing = function.add ? 1 - (float) stack.getDamageValue() / max : 0;
            var distribution = LootNumberDistribution.damage(function.damage,
                    value -> Mth.floor((1 - Mth.clamp((float) value + existing, 0, 1)) * max), MAX_DAMAGE_OUTCOMES);
            return distribution.entrySet().stream().map(entry -> new LootProgram.Outcome(entry.getValue(), input -> {
                input.setDamageValue(entry.getKey());
                return input;
            })).toList();
        }).withEffect(new StackEffect(Set.of(DataComponents.DAMAGE, DataComponents.MAX_DAMAGE),
                Set.of(DataComponents.DAMAGE), Set.of()));
        var provider = NumberProviders.CODEC.encodeStart(observationOps, function.damage).result().orElse(null);
        if (provider == null) return transform;
        var input = new CompoundTag();
        input.putString("kind", "damage");
        input.putBoolean("add", function.add);
        input.put("provider", provider);
        return transform.withInput(input);
    }

    private LootProgram.Function stew(Gate gate, SetStewEffectFunction function) {
        var meta = this.sources.computeFunctionMeta(function, StewMeta.class, ops -> {
            var source = SetStewEffectFunction.CODEC.codec().encodeStart(ops, function).getOrThrow().getAsJsonObject();
            var input = new CompoundTag();
            input.putString("kind", "stew");
            var inputs = new ListTag();
            input.put("effects", inputs);
            if (!source.has("effects") || source.getAsJsonArray("effects").isEmpty()) return new StewMeta(List.of(), input);
            var effects = source.getAsJsonArray("effects");
            List<LootProgram.Outcome> outcomes = new ArrayList<>();
            for (var element : effects) {
                var effect = element.getAsJsonObject();
                var type = MobEffect.CODEC.parse(ops, effect.get("type")).getOrThrow();
                var duration = NumberProviders.CODEC.parse(ops, effect.get("duration")).getOrThrow();
                Map<Integer, Double> durations;
                try {
                    durations = LootNumberDistribution.integers(duration);
                } catch (UnsupportedRule unsupported) {
                    return new StewMeta(null, input);
                }
                for (var entry : durations.entrySet()) {
                    int ticks = type.value().isInstantenous() ? entry.getKey() : entry.getKey() * 20;
                    var applied = new SuspiciousStewEffects.Entry(type, ticks);
                    double chance = entry.getValue() / effects.size();
                    var effectInput = new CompoundTag();
                    effectInput.putString("id", type.unwrapKey().orElseThrow().location().toString());
                    effectInput.putInt("ticks", ticks);
                    effectInput.putDouble("chance", chance);
                    inputs.add(effectInput);
                    outcomes.add(new LootProgram.Outcome(chance, stack -> {
                        stack.update(DataComponents.SUSPICIOUS_STEW_EFFECTS, SuspiciousStewEffects.EMPTY, applied,
                                SuspiciousStewEffects::withEffectAdded);
                        return stack;
                    }));
                }
            }
            return new StewMeta(List.copyOf(outcomes), input);
        });
        if (meta.outcomes() == null) return unknownComponent(gate, DataComponents.SUSPICIOUS_STEW_EFFECTS, null);
        if (meta.outcomes().isEmpty()) return new LootProgram.Function(gate, UNCHANGED);
        var outcomes = meta.outcomes();
        return LootProgram.Function.dynamic(gate, outcomes.size(), stack -> stack.is(Items.SUSPICIOUS_STEW) ? outcomes : UNCHANGED)
                .withEffect(StackEffect.update(DataComponents.SUSPICIOUS_STEW_EFFECTS)).withInput(meta.input());
    }

    private static CompoundTag componentPatchInput(Tag patch) {
        var input = new CompoundTag();
        input.putString("kind", "component_patch");
        input.put("components", LootCodecCanonicalizer.componentPatch(NbtOps.INSTANCE, patch));
        return input;
    }

    private static LootProgram.Function transform(Gate gate, UnaryOperator<ItemStack> transform) {
        return new LootProgram.Function(gate, List.of(new LootProgram.Outcome(1, transform)));
    }

}
