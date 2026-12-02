package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Read;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Test;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.network.payload.SimulationInputCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 已签发的地点范围，用于两端校验同一场景选择。 */
public final class ScenarioLocationConstraints {
    public static final StreamCodec<RegistryFriendlyByteBuf, ScenarioLocationConstraints> STREAM_CODEC =
            StreamCodec.of(ScenarioLocationConstraints::write, ScenarioLocationConstraints::read);

    private final Map<String, List<Test>> choices;
    private final List<Test> natural;

    private ScenarioLocationConstraints(Map<String, List<Test>> choices, List<Test> natural) {
        this.choices = Map.copyOf(choices);
        this.natural = List.copyOf(natural);
    }

    static ScenarioLocationConstraints capture(ScenarioControls controls, @Nullable LootTableContextPrior prior) {
        Map<String, List<Test>> choices = new LinkedHashMap<>();
        for (var option : controls.conditions()) {
            if (option.inverted() || option.condition().source() == null) continue;
            var tests = LootEnvironment.facts(option.condition().source());
            if (!tests.isEmpty()) choices.put(option.id(), List.copyOf(tests));
        }
        Map<Read, Set<ResourceLocation>> natural = new LinkedHashMap<>();
        if (prior != null) LootEnvironment.applyPrior(prior, natural);
        return new ScenarioLocationConstraints(choices, natural.entrySet().stream()
                .map(entry -> new Test(entry.getKey(), entry.getValue())).toList());
    }

    /** 返回此表是否签发了自然生成环境。 */
    public boolean naturalEnvironment() {
        return !natural.isEmpty();
    }

    /** 返回自然生成预设绑定的维度 ID 列表（去重且保序）。 */
    public List<ResourceLocation> naturalDimensions() {
        Set<ResourceLocation> dimensions = new LinkedHashSet<>();
        for (var test : natural) {
            if (!test.read().biome()) {
                dimensions.addAll(test.matches());
            }
        }
        return List.copyOf(dimensions);
    }

    /** 返回自然生成预设绑定的生物群系 ID 列表（去重且保序）。 */
    public List<ResourceLocation> naturalBiomes() {
        Set<ResourceLocation> biomes = new LinkedHashSet<>();
        for (var test : natural) {
            if (test.read().biome()) {
                biomes.addAll(test.matches());
            }
        }
        return List.copyOf(biomes);
    }

    /** 在同一地点读取上求允许集合的交集，再移除所有明确排除的值。 */
    public boolean conflicts(ScenarioControls controls, Collection<String> enabled, Collection<String> disabledMods,
                             Environment environment) {
        if (enabled.isEmpty() || choices.isEmpty()) return false;
        Map<Read, Set<ResourceLocation>> allowed = new LinkedHashMap<>();
        Map<Read, Set<ResourceLocation>> denied = new LinkedHashMap<>();
        if (environment == Environment.NATURAL) {
            natural.forEach(test -> allowed.put(test.read(), new LinkedHashSet<>(test.matches())));
        }
        for (var option : controls.conditions()) {
            if (!enabled.contains(option.id()) || !option.active(disabledMods)) continue;
            var tests = choices.get(option.inverted() ? ConditionOption.oppositeId(option.id()) : option.id());
            if (tests == null) continue;
            if (option.inverted()) {
                // 多个读取的合取为假时，只需其中一项为假。
                if (tests.size() != 1) continue;
                var test = tests.getFirst();
                denied.computeIfAbsent(test.read(), key -> new LinkedHashSet<>()).addAll(test.matches());
            } else {
                for (var test : tests) {
                    allowed.computeIfAbsent(test.read(), key -> new LinkedHashSet<>(test.matches()))
                            .retainAll(test.matches());
                }
            }
        }
        return allowed.entrySet().stream().anyMatch(entry ->
                denied.getOrDefault(entry.getKey(), Set.of()).containsAll(entry.getValue()));
    }

    private static void write(RegistryFriendlyByteBuf buf, ScenarioLocationConstraints constraints) {
        buf.writeVarInt(constraints.choices.size());
        constraints.choices.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            buf.writeUtf(entry.getKey());
            writeTests(buf, entry.getValue());
        });
        writeTests(buf, constraints.natural);
    }

    private static ScenarioLocationConstraints read(RegistryFriendlyByteBuf buf) {
        int count = SimulationInputCodec.count(buf, SimulationScenarioPlanner.MAX_CONDITIONS);
        Map<String, List<Test>> choices = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) choices.put(buf.readUtf(), readTests(buf));
        return new ScenarioLocationConstraints(choices, readTests(buf));
    }

    private static void writeTests(RegistryFriendlyByteBuf buf, List<Test> tests) {
        buf.writeVarInt(tests.size());
        for (var test : tests) {
            var read = test.read();
            buf.writeBoolean(read.entity().isPresent());
            read.entity().ifPresent(buf::writeEnum);
            buf.writeBoolean(read.biome());
            buf.writeBoolean(read.truncate());
            buf.writeInt(read.offset().getX());
            buf.writeInt(read.offset().getY());
            buf.writeInt(read.offset().getZ());
            buf.writeVarInt(test.matches().size());
            test.matches().stream().sorted().forEach(buf::writeResourceLocation);
        }
    }

    private static List<Test> readTests(RegistryFriendlyByteBuf buf) {
        int count = SimulationInputCodec.count(buf, buf.readableBytes());
        List<Test> tests = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            var entity = buf.readBoolean() ? Optional.of(buf.readEnum(EntityTarget.class)) : Optional.<EntityTarget>empty();
            boolean biome = buf.readBoolean();
            boolean truncate = buf.readBoolean();
            var read = new Read(entity, biome, truncate, new BlockPos(buf.readInt(), buf.readInt(), buf.readInt()));
            int size = SimulationInputCodec.count(buf, buf.readableBytes());
            Set<ResourceLocation> ids = new LinkedHashSet<>();
            for (int j = 0; j < size; j++) ids.add(buf.readResourceLocation());
            tests.add(new Test(read, Set.copyOf(ids)));
        }
        return List.copyOf(tests);
    }
}
