package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Read;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Test;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.network.payload.SimulationInputCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 签发可比较的世界读取域，供两端校验场景及推导分支中的条件真值。 */
public final class ScenarioWorldConstraints {
    public static final StreamCodec<RegistryFriendlyByteBuf, ScenarioWorldConstraints> STREAM_CODEC =
            StreamCodec.of(ScenarioWorldConstraints::write, ScenarioWorldConstraints::read);
    private static final int SEARCH_BUDGET = 256;

    private final boolean hasTool;
    private final boolean mayHaveExplosionRadius;
    private final boolean mayHaveAttacker;
    private final Map<String, List<Test>> choices;
    private final List<Test> natural;
    private final Map<Kind, Set<ResourceLocation>> domains;

    private ScenarioWorldConstraints(Map<String, List<Test>> choices, List<Test> natural,
                                     Map<Kind, Set<ResourceLocation>> domains, boolean hasTool,
                                     boolean mayHaveExplosionRadius, boolean mayHaveAttacker) {
        this.hasTool = hasTool;
        this.mayHaveExplosionRadius = mayHaveExplosionRadius;
        this.mayHaveAttacker = mayHaveAttacker;
        this.choices = Map.copyOf(choices);
        this.natural = List.copyOf(natural);
        this.domains = Map.copyOf(domains);
    }

    static ScenarioWorldConstraints capture(ScenarioControls controls, @Nullable LootTableContextPrior prior,
                                            LootTableSourceSnapshot sources, LootHost host) {
        Map<String, List<Test>> choices = new LinkedHashMap<>();
        Map<Kind, Set<ResourceLocation>> domains = new EnumMap<>(Kind.class);
        for (var option : controls.conditions()) {
            if (option.inverted() || option.condition().source() == null) continue;
            var tests = LootEnvironment.facts(option.condition().source());
            if (tests.isEmpty()) continue;
            choices.put(option.id(), List.copyOf(tests));
            for (Test test : tests) {
                domains.computeIfAbsent(test.read().kind(), kind -> test.read().domain(sources));
            }
        }
        Map<Read, Set<ResourceLocation>> natural = new LinkedHashMap<>();
        if (prior != null) LootEnvironment.applyPrior(prior, natural);
        return new ScenarioWorldConstraints(choices, natural.entrySet().stream()
                .map(entry -> new Test(entry.getKey(), entry.getValue())).toList(), domains,
                host.tool(), host.mayHaveExplosionRadius(), host.mayHaveAttacker());
    }

    /** 返回此表是否签发了自然生成环境。 */
    public boolean naturalEnvironment() {
        return !natural.isEmpty();
    }

    /** 返回自然生成预设绑定的维度 ID 列表（去重且保序）。 */
    public List<ResourceLocation> naturalDimensions() {
        Set<ResourceLocation> dimensions = new LinkedHashSet<>();
        for (var test : natural) {
            if (test.read().kind() == Kind.DIMENSION) {
                dimensions.addAll(test.matches());
            }
        }
        return List.copyOf(dimensions);
    }

    /** 返回自然生成预设绑定的生物群系 ID 列表（去重且保序）。 */
    public List<ResourceLocation> naturalBiomes() {
        Set<ResourceLocation> biomes = new LinkedHashSet<>();
        for (var test : natural) {
            if (test.read().kind() == Kind.BIOME) {
                biomes.addAll(test.matches());
            }
        }
        return List.copyOf(biomes);
    }

    /** 仅在所有与已选事实相符的世界读取均被排除时报告冲突。 */
    public boolean conflicts(ScenarioControls controls, Collection<String> enabled, Collection<String> disabledMods,
                             Environment environment) {
        return !selection(controls, enabled, disabledMods, environment).possible();
    }

    /** 在当前场景的世界读取域上查询分支条件。 */
    public Selection selection(ScenarioControls controls, Collection<String> enabled, Collection<String> disabledMods,
                               Environment environment) {
        Map<Read, Set<ResourceLocation>> allowed = new LinkedHashMap<>();
        List<List<Test>> excluded = new ArrayList<>();
        if (environment == Environment.NATURAL) {
            natural.forEach(test -> allowed.put(test.read(), test.matches()));
        }
        for (var option : controls.conditions()) {
            if (!enabled.contains(option.id()) || !option.active(disabledMods)) continue;
            var tests = choices.get(option.inverted() ? ConditionOption.oppositeId(option.id()) : option.id());
            if (tests == null) continue;
            if (option.inverted()) {
                if (tests.size() == 1) restrict(allowed, domains, tests.getFirst(), false);
                else excluded.add(tests);
            } else {
                for (var test : tests) restrict(allowed, domains, test, true);
            }
        }
        return new Selection(allowed, List.copyOf(excluded));
    }

    /** 同一个有效场景的有限域约束，可复用于多条展示分支。 */
    public final class Selection {
        private final Map<Read, Set<ResourceLocation>> allowed;
        private final List<List<Test>> excluded;
        private final Map<String, Optional<Boolean>> outcomes = new HashMap<>();

        private Selection(Map<Read, Set<ResourceLocation>> allowed, List<List<Test>> excluded) {
            this.allowed = allowed;
            this.excluded = excluded;
        }

        boolean hasTool() {
            return hasTool;
        }

        boolean mayHaveExplosionRadius() {
            return mayHaveExplosionRadius;
        }

        boolean mayHaveAttacker() {
            return mayHaveAttacker;
        }

        private boolean possible() {
            return new Search().possible(allowed, excluded, 0);
        }

        /** 返回签发事实可推出的条件真值。其他条件沿用其场景语义。 */
        public @Nullable Boolean outcome(LootConditionInfo condition) {
            String id = condition.identity().key();
            var tests = choices.get(id);
            if (tests == null) return null;
            return outcomes.computeIfAbsent(id, key -> Optional.ofNullable(derive(tests))).orElse(null);
        }

        /** 检查路径上共同要求的有限域事实是否排除了整个场景。 */
        public boolean excludes(List<LootConditionInfo> conditions) {
            if (choices.isEmpty()) return false;
            var narrowed = new LinkedHashMap<>(allowed);
            var negatives = new ArrayList<>(excluded);
            boolean constrained = false;
            for (var condition : conditions) {
                constrained |= require(condition, false, narrowed, negatives);
            }
            return constrained && !new Search().possible(narrowed, negatives, 0);
        }

        private boolean require(LootConditionInfo condition, boolean negated,
                                Map<Read, Set<ResourceLocation>> narrowed, List<List<Test>> negatives) {
            return switch (condition.kind()) {
                case NOT -> require(condition.logicChildren().getFirst(), !negated, narrowed, negatives);
                case ALL, ANY -> {
                    if ((condition.kind() == ConditionTree.Kind.ALL) == negated) yield false;
                    boolean constrained = false;
                    for (var child : condition.logicChildren()) constrained |= require(child, negated, narrowed, negatives);
                    yield constrained;
                }
                case LEAF -> {
                    var tests = choices.get(condition.identity().key());
                    if (tests == null) yield false;
                    if (negated) negatives.add(tests);
                    else for (var test : tests) restrict(narrowed, domains, test, true);
                    yield true;
                }
            };
        }

        private @Nullable Boolean derive(List<Test> tests) {
            var narrowed = new LinkedHashMap<>(allowed);
            for (var test : tests) restrict(narrowed, domains, test, true);
            if (!new Search().possible(narrowed, excluded, 0)) return false;
            var withNegation = new ArrayList<>(excluded);
            withNegation.add(tests);
            return !new Search().possible(allowed, withNegation, 0) ? Boolean.TRUE : null;
        }
    }

    private static void restrict(Map<Read, Set<ResourceLocation>> allowed, Map<Kind, Set<ResourceLocation>> domains,
                                 Test test, boolean matches) {
        var next = new LinkedHashSet<>(allowed.getOrDefault(test.read(), domains.get(test.read().kind())));
        if (matches) next.retainAll(test.matches());
        else next.removeAll(test.matches());
        allowed.put(test.read(), next);
    }

    private final class Search {
        private int remaining = SEARCH_BUDGET;

        boolean possible(Map<Read, Set<ResourceLocation>> allowed, List<List<Test>> excluded, int index) {
            if (allowed.values().stream().anyMatch(Set::isEmpty)) return false;
            while (index < excluded.size()) {
                var conjunction = excluded.get(index++);
                if (conjunction.stream().anyMatch(test -> domain(allowed, test).stream().noneMatch(test.matches()::contains)))
                    continue;
                // 否定一个合取只需让其中一个读取落在匹配集合之外。
                for (var test : conjunction) {
                    if (test.matches().containsAll(domain(allowed, test))) continue;
                    if (remaining-- == 0) return true;
                    var branch = new LinkedHashMap<>(allowed);
                    restrict(branch, domains, test, false);
                    if (possible(branch, excluded, index)) return true;
                }
                return false;
            }
            return true;
        }

        private Set<ResourceLocation> domain(Map<Read, Set<ResourceLocation>> allowed, Test test) {
            return allowed.getOrDefault(test.read(), domains.get(test.read().kind()));
        }
    }

    private static void write(RegistryFriendlyByteBuf buf, ScenarioWorldConstraints constraints) {
        buf.writeBoolean(constraints.hasTool);
        buf.writeBoolean(constraints.mayHaveExplosionRadius);
        buf.writeBoolean(constraints.mayHaveAttacker);
        buf.writeVarInt(constraints.choices.size());
        constraints.choices.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            buf.writeUtf(entry.getKey());
            writeTests(buf, entry.getValue());
        });
        writeTests(buf, constraints.natural);
        buf.writeVarInt(constraints.domains.size());
        for (Kind kind : Kind.values()) {
            var domain = constraints.domains.get(kind);
            if (domain == null) continue;
            buf.writeEnum(kind);
            writeIds(buf, domain);
        }
    }

    private static ScenarioWorldConstraints read(RegistryFriendlyByteBuf buf) {
        boolean hasTool = buf.readBoolean();
        boolean mayHaveExplosionRadius = buf.readBoolean();
        boolean mayHaveAttacker = buf.readBoolean();
        int count = SimulationInputCodec.count(buf, SimulationScenarioPlanner.MAX_CONDITIONS);
        Map<String, List<Test>> choices = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) choices.put(buf.readUtf(), readTests(buf));
        var natural = readTests(buf);
        Map<Kind, Set<ResourceLocation>> domains = new EnumMap<>(Kind.class);
        int domainCount = SimulationInputCodec.count(buf, Kind.values().length);
        for (int i = 0; i < domainCount; i++) domains.put(buf.readEnum(Kind.class), readIds(buf));
        return new ScenarioWorldConstraints(choices, natural, domains,
                hasTool, mayHaveExplosionRadius, mayHaveAttacker);
    }

    private static void writeTests(RegistryFriendlyByteBuf buf, List<Test> tests) {
        buf.writeVarInt(tests.size());
        for (var test : tests) {
            var read = test.read();
            buf.writeBoolean(read.entity().isPresent());
            read.entity().ifPresent(buf::writeEnum);
            buf.writeEnum(read.kind());
            buf.writeBoolean(read.truncate());
            buf.writeInt(read.offset().getX());
            buf.writeInt(read.offset().getY());
            buf.writeInt(read.offset().getZ());
            writeIds(buf, test.matches());
        }
    }

    private static List<Test> readTests(RegistryFriendlyByteBuf buf) {
        int count = SimulationInputCodec.count(buf, buf.readableBytes());
        List<Test> tests = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            var entity = buf.readBoolean() ? Optional.of(buf.readEnum(EntityTarget.class)) : Optional.<EntityTarget>empty();
            Kind kind = buf.readEnum(Kind.class);
            boolean truncate = buf.readBoolean();
            var read = new Read(entity, kind, truncate, new BlockPos(buf.readInt(), buf.readInt(), buf.readInt()));
            tests.add(new Test(read, readIds(buf)));
        }
        return List.copyOf(tests);
    }

    private static void writeIds(RegistryFriendlyByteBuf buf, Set<ResourceLocation> ids) {
        buf.writeVarInt(ids.size());
        ids.stream().sorted().forEach(buf::writeResourceLocation);
    }

    private static Set<ResourceLocation> readIds(RegistryFriendlyByteBuf buf) {
        int size = SimulationInputCodec.count(buf, buf.readableBytes());
        Set<ResourceLocation> ids = new LinkedHashSet<>();
        for (int i = 0; i < size; i++) ids.add(buf.readResourceLocation());
        return Set.copyOf(ids);
    }
}
