package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Option;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Read;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Test;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.network.payload.SimulationInputCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.phys.Vec3;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** 签发可比较的世界读取域，供两端校验场景及推导分支中的条件真值。 */
public final class ScenarioWorldConstraints {
    public static final StreamCodec<RegistryFriendlyByteBuf, ScenarioWorldConstraints> STREAM_CODEC =
            StreamCodec.of(ScenarioWorldConstraints::write, ScenarioWorldConstraints::read);
    private static final int SEARCH_BUDGET = 256;
    private static final int MAX_TIME_POINTS = 512;
    private static final int MAX_PARTITIONS = ScenarioControls.MAX_GROUPS * ScenarioControls.MAX_GROUP_OPTIONS;
    private static final int MIN_READ_BYTES = 3 + 3 * Integer.BYTES;
    private static final int MAX_NATURAL_READS = 6;
    private static final int MAX_PARTITION_READS = 4;
    private static final int MAX_DICTIONARY_READS = ScenarioControls.MAX_GROUPS * MAX_PARTITION_READS + MAX_NATURAL_READS;
    private static final Comparator<Read> READ_ORDER = Comparator.comparing(Read::kind)
            .thenComparingInt(read -> read.entity().map(EntityTarget::ordinal).orElse(-1))
            .thenComparing(Read::truncate)
            .thenComparingInt(read -> read.offset().getX())
            .thenComparingInt(read -> read.offset().getY())
            .thenComparingInt(read -> read.offset().getZ());

    private final boolean hasTool;
    private final boolean mayHaveExplosionRadius;
    private final boolean mayHaveAttacker;
    private final Map<String, List<Test>> choices;
    private final List<Test> natural;
    private final boolean explicitNaturalBiomes;
    private final Map<String, Test> partitions;
    private final Map<String, List<Read>> partitionReads;
    private final Set<String> defaultComplements;
    private final Map<String, Set<ResourceLocation>> biomeReachability;
    private final Map<Read, TimeDomain> times;
    private final Map<Axis, Set<ResourceLocation>> domains;

    private ScenarioWorldConstraints(Map<String, List<Test>> choices, List<Test> natural, boolean explicitNaturalBiomes,
                                     Map<String, Test> partitions, Map<String, List<Read>> partitionReads,
                                     Set<String> defaultComplements, Map<String, Set<ResourceLocation>> biomeReachability,
                                     Map<Read, TimeDomain> times,
                                     Map<Axis, Set<ResourceLocation>> domains, boolean hasTool,
                                     boolean mayHaveExplosionRadius, boolean mayHaveAttacker) {
        this.hasTool = hasTool;
        this.mayHaveExplosionRadius = mayHaveExplosionRadius;
        this.mayHaveAttacker = mayHaveAttacker;
        this.choices = Map.copyOf(choices);
        this.natural = List.copyOf(natural);
        this.explicitNaturalBiomes = explicitNaturalBiomes;
        this.partitions = Map.copyOf(partitions);
        this.partitionReads = Map.copyOf(partitionReads);
        this.defaultComplements = Set.copyOf(defaultComplements);
        this.biomeReachability = Map.copyOf(biomeReachability);
        this.times = Map.copyOf(times);
        this.domains = Map.copyOf(domains);
    }

    record Captured(ScenarioControls controls, ScenarioWorldConstraints world) {}

    private record TimeDomain(long period, Set<ResourceLocation> points) {}

    private record AxisKey(Axis kind, Optional<EntityTarget> entity, boolean truncate, BlockPos offset) {
        static AxisKey of(Read read) {
            boolean defaultLocation = (read.kind() == Axis.DIMENSION || read.kind() == Axis.BIOME)
                    && read.offset().equals(BlockPos.ZERO)
                    && (read.entity().isEmpty() || read.entity().orElseThrow() == EntityTarget.THIS);
            return defaultLocation
                    ? new AxisKey(read.kind(), Optional.empty(), false, BlockPos.ZERO)
                    : new AxisKey(read.kind(), read.entity(), read.truncate(), read.offset());
        }

        Read representativeRead() {
            return new Read(entity, kind, truncate, offset);
        }
    }

    static Captured capture(ScenarioControls controls, @Nullable LootTableContextPrior prior,
                            LootTableSourceSnapshot sources, LootHost host) {
        Map<String, List<Test>> choices = new LinkedHashMap<>();
        Map<Axis, Set<ResourceLocation>> domains = new EnumMap<>(Axis.class);
        Map<AxisKey, List<Test>> axes = new LinkedHashMap<>();
        Map<AxisKey, Set<Read>> axisReads = new LinkedHashMap<>();
        Map<AxisKey, Set<String>> axisOwners = new LinkedHashMap<>();
        Map<Read, Map<String, ScenarioTime>> times = new LinkedHashMap<>();
        for (var option : controls.conditions()) {
            var source = option.condition().source();
            if (option.inverted() || source == null) continue;
            var tests = LootEnvironment.facts(source);
            if (!tests.isEmpty() && tests.stream().allMatch(test -> LootEnvironment.availableForCapture(test.read(), host))) {
                choices.put(option.id(), tests);
                for (Test test : tests) {
                    AxisKey key = AxisKey.of(test.read());
                    axes.computeIfAbsent(key, ignored -> new ArrayList<>()).add(test);
                    axisReads.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(test.read());
                    axisOwners.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).addAll(option.owners());
                    domains.computeIfAbsent(test.read().kind(), kind -> test.read().domain(sources));
                }
            }
            ScenarioTime time = ScenarioTime.read(source);
            if (time != null) {
                var role = source instanceof LootWorldCondition world ? world.entity() : Optional.<EntityTarget>empty();
                var read = new Read(role, Axis.TIME, false, BlockPos.ZERO);
                if (LootEnvironment.availableForCapture(read, host)) {
                    times.computeIfAbsent(read, ignored -> new LinkedHashMap<>()).put(option.id(), time);
                }
            }
        }

        Map<String, Test> partitions = new LinkedHashMap<>();
        Map<String, List<Read>> partitionReads = new LinkedHashMap<>();
        Set<String> defaultComplements = new LinkedHashSet<>();
        List<ExclusiveScenarioGroup> groups = new ArrayList<>();
        Set<Read> grouped = new LinkedHashSet<>();
        for (var entry : axes.entrySet()) {
            Set<Read> reads = axisReads.get(entry.getKey());
            if (addGroup(entry.getKey(), reads, domains.get(entry.getKey().kind()), entry.getValue(),
                    axisOwners.get(entry.getKey()), host, sources, groups, partitions, partitionReads,
                    defaultComplements, "")) {
                grouped.addAll(reads);
            }
        }
        // 多轴谓词降级为原子开关时，同一连通读取域仍使用一致的控制方式。
        int previousSize;
        do {
            previousSize = grouped.size();
            for (var tests : choices.values()) {
                if (tests.stream().anyMatch(test -> !grouped.contains(test.read()))) {
                    tests.forEach(test -> grouped.remove(test.read()));
                }
            }
        } while (grouped.size() != previousSize);
        groups.removeIf(group -> partitionReads.get(group.defaultOptionId()).stream().anyMatch(read -> !grouped.contains(read)));
        Set<String> activePartitions = groups.stream().flatMap(group -> group.options().stream())
                .map(Option::id).collect(Collectors.toSet());
        partitions.keySet().retainAll(activePartitions);
        partitionReads.keySet().retainAll(activePartitions);
        defaultComplements.retainAll(activePartitions);

        Map<Read, TimeDomain> timeDomains = new LinkedHashMap<>();
        Set<String> unpartitionedTime = new LinkedHashSet<>();
        for (var entry : times.entrySet()) {
            Read read = entry.getKey();
            var conditions = entry.getValue();
            long period = ScenarioTime.commonPeriod(conditions.values());
            var points = timePoints(conditions.values(), period);
            if (points.isEmpty()) {
                unpartitionedTime.addAll(conditions.keySet());
                continue;
            }

            var domain = points.stream().map(ScenarioTime::id).collect(Collectors.toUnmodifiableSet());
            timeDomains.put(read, new TimeDomain(period, domain));
            var tests = new ArrayList<Test>();
            conditions.forEach((id, time) -> {
                var test = new Test(read, points.stream().filter(time::matches).map(ScenarioTime::id)
                        .collect(Collectors.toUnmodifiableSet()));
                choices.put(id, List.of(test));
                tests.add(test);
            });
            Set<String> owners = ownersFor(conditions.keySet(), controls.conditions());
            if (addGroup(AxisKey.of(read), Set.of(read), domain, tests, owners, host, sources,
                    groups, partitions, partitionReads, defaultComplements, "/" + period)) grouped.add(read);
        }

        var independent = controls.conditions().stream().filter(option -> {
            String id = option.inverted() ? ConditionOption.oppositeId(option.id()) : option.id();
            var tests = choices.get(id);
            return !unpartitionedTime.contains(id)
                    && (tests == null || tests.stream().anyMatch(test -> !grouped.contains(test.read())));
        }).toList();
        Map<Read, Set<ResourceLocation>> natural = new LinkedHashMap<>();
        boolean explicitNaturalBiomes = prior != null && !prior.biomes().isEmpty();
        if (prior != null) {
            var possible = sources.naturallyReachableBiomes(prior.dimension());
            Set<ResourceLocation> biomes = explicitNaturalBiomes ? Set.copyOf(prior.biomes())
                    : possible.equals(sources.environmentDomain(true)) ? Set.of() : possible;
            LootEnvironment.applyPrior(prior, biomes, natural);
        }
        var world = new ScenarioWorldConstraints(choices, natural.entrySet().stream()
                .map(entry -> new Test(entry.getKey(), entry.getValue())).toList(), explicitNaturalBiomes, partitions,
                partitionReads, defaultComplements, captureBiomeReachability(sources, partitions), timeDomains, domains,
                host.tool(), host.mayHaveExplosionRadius(), host.mayHaveAttacker());
        return new Captured(new ScenarioControls(independent, controls.mods(), groups), world);
    }

    private static Map<String, Set<ResourceLocation>> captureBiomeReachability(LootTableSourceSnapshot sources,
                                                                                Map<String, Test> partitions) {
        Map<String, Set<ResourceLocation>> reachability = new HashMap<>();
        for (var dimension : partitions.entrySet()) {
            Test partition = dimension.getValue();
            if (partition.read().kind() != Axis.DIMENSION) continue;
            if (!partition.matches().stream().allMatch(sources::hasBiomeGeneratorData)) continue;
            // 同分区的已知维度共享群系域，选任一代表维度都能执行相同的群系选择。
            var possible = sources.naturallyReachableBiomes(partition.matches().iterator().next());
            if (!possible.equals(sources.environmentDomain(true))) reachability.put(dimension.getKey(), possible);
        }
        return reachability;
    }

    private static Set<String> ownersFor(Collection<String> conditionIds, List<ConditionOption> conditions) {
        Set<String> owners = new LinkedHashSet<>();
        for (var condition : conditions) {
            if (conditionIds.contains(condition.id())) owners.addAll(condition.owners());
        }
        return Set.copyOf(owners);
    }

    private static Set<Long> timePoints(Collection<ScenarioTime> conditions, long period) {
        if (period < 0) return Set.of();
        Set<Long> points = new TreeSet<>();
        points.add(0L);
        for (var condition : conditions) {
            var boundaries = new TreeSet<Long>();
            condition.addBoundaries(boundaries);
            if (condition.period() == 0) {
                points.addAll(boundaries);
                if (points.size() > MAX_TIME_POINTS) return Set.of();
                continue;
            }
            // 周期对齐处也可能改变谓词真值。
            boundaries.add(0L);
            if (period / condition.period() > MAX_TIME_POINTS) return Set.of();
            for (long offset = 0; offset < period; offset += condition.period()) {
                for (long boundary : boundaries) points.add(offset + boundary);
                if (points.size() > MAX_TIME_POINTS) return Set.of();
            }
        }
        return points;
    }

    private static boolean addGroup(AxisKey key, Set<Read> reads, Set<ResourceLocation> domain, List<Test> tests,
                                    Set<String> owners, LootHost host, LootTableSourceSnapshot sources,
                                    List<ExclusiveScenarioGroup> groups,
                                    Map<String, Test> partitions, Map<String, List<Read>> partitionReads,
                                    Set<String> defaultComplements, String suffix) {
        if (groups.size() == ScenarioControls.MAX_GROUPS || domain.isEmpty()) return false;
        var buckets = LootEnvironment.partitionBySignature(domain, tests);
        if (key.kind() == Axis.DIMENSION) buckets = splitDimensionBuckets(buckets, sources);
        if (buckets.size() > ScenarioControls.MAX_GROUP_OPTIONS) return false;
        Read read = key.representativeRead();
        String id = "axis/" + read.kind().name().toLowerCase(Locale.ROOT) + "/"
                + read.entity().map(Enum::ordinal).orElse(-1) + "/" + read.truncate()
                + "/" + read.offset().getX() + "/" + read.offset().getY() + "/" + read.offset().getZ();
        ResourceLocation defaultValue = LootEnvironment.representative(read.kind(), domain);
        String defaultId = null;
        List<Option> options = new ArrayList<>();
        for (var bucket : buckets) {
            var representative = LootEnvironment.representative(read.kind(), bucket);
            String signature = bucket.stream().sorted().map(ResourceLocation::toString).collect(Collectors.joining(","));
            String optionId = id + "/" + SimulationInputKey.shortSha256(signature + suffix);
            partitions.put(optionId, new Test(read, bucket));
            partitionReads.put(optionId, List.copyOf(reads));
            options.add(new Option(optionId, representative));
            if (tests.stream().noneMatch(test -> bucket.stream().anyMatch(test.matches()::contains))) {
                defaultComplements.add(optionId);
            }
            if (bucket.contains(defaultValue)) defaultId = optionId;
        }
        groups.add(new ExclusiveScenarioGroup(id, read.kind(), read.entity(), read.truncate(), read.offset(),
                options, Objects.requireNonNull(defaultId), owners,
                reads.stream().allMatch(value -> value.entity().filter(EntityTarget.THIS::equals).isPresent()
                        && host.scenarioBindable(EntityTarget.THIS))));
        return true;
    }

    private static List<Set<ResourceLocation>> splitDimensionBuckets(List<Set<ResourceLocation>> buckets,
                                                                      LootTableSourceSnapshot sources) {
        List<Set<ResourceLocation>> result = new ArrayList<>();
        for (var bucket : buckets) {
            if (bucket.size() == 1) {
                result.add(bucket);
                continue;
            }
            // 条件真值相同的维度只有在群系选择也等价时才能共用执行代表；缺少生成器数据的维度单独归组，避免拖累已知维度。
            Map<Optional<Set<ResourceLocation>>, Set<ResourceLocation>> byBiomes = new LinkedHashMap<>();
            bucket.stream().sorted().forEach(id -> {
                Optional<Set<ResourceLocation>> key = sources.hasBiomeGeneratorData(id)
                        ? Optional.of(sources.naturallyReachableBiomes(id)) : Optional.empty();
                byBiomes.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(id);
            });
            byBiomes.values().stream().map(Set::copyOf).forEach(result::add);
        }
        return result;
    }

    /** 返回指定签发选项对应的完整维度或群系成员集合。 */
    public Set<ResourceLocation> partitionMembers(String optionId) {
        Test partition = partitions.get(optionId);
        return partition == null ? Set.of() : partition.matches();
    }

    /** 判断指定分区是否为所有已签发条件均未命中的默认补集。 */
    public boolean isDefaultComplement(String optionId) {
        return defaultComplements.contains(optionId);
    }

    /** 判断两个已签发的维度与群系选项是否自然可达。缺少该维度的限制时视为可达。 */
    public boolean isBiomePartitionReachable(String dimensionOptionId, String biomeOptionId) {
        Test dimension = partitions.get(dimensionOptionId);
        Test biome = partitions.get(biomeOptionId);
        return !worldEntity(dimension.read()).equals(worldEntity(biome.read()))
                || biomeReachable(biomeOptionId, biomeReachability.get(dimensionOptionId));
    }

    /** 为指定维度选项优先采用该群系组的默认分区，其次采用按签发顺序首个可达分区。无可达项时返回空。 */
    public Optional<String> preferredReachableBiomePartition(String dimensionOptionId, ExclusiveScenarioGroup biomeGroup) {
        var dimension = partitions.get(dimensionOptionId);
        var biome = partitions.get(biomeGroup.defaultOptionId());
        var reachable = worldEntity(dimension.read()).equals(worldEntity(biome.read()))
                ? biomeReachability.get(dimensionOptionId) : null;
        return preferredBiomePartition(biomeGroup, reachable);
    }

    private boolean biomeReachable(String optionId, @Nullable Set<ResourceLocation> reachable) {
        return reachable == null || !Collections.disjoint(reachable, partitions.get(optionId).matches());
    }

    private Optional<String> preferredBiomePartition(ExclusiveScenarioGroup group, @Nullable Set<ResourceLocation> reachable) {
        String defaultId = group.defaultOptionId();
        if (biomeReachable(defaultId, reachable)) return Optional.of(defaultId);
        return group.options().stream().map(Option::id).filter(id -> biomeReachable(id, reachable)).findFirst();
    }

    private static Optional<EntityTarget> worldEntity(Read read) {
        // 坐标偏移与取整影响群系采样点，世界仍由同一实体角色决定。
        return read.entity().filter(entity -> entity != EntityTarget.THIS);
    }

    /** 判断遗留开关能否改变世界读取约束。 */
    public boolean constrains(ConditionOption option) {
        return choices.containsKey(option.inverted() ? ConditionOption.oppositeId(option.id()) : option.id());
    }

    // 地点真值也受同一世界的维度约束，推荐搜索须能同时调整关联分区。
    List<ExclusiveScenarioGroup> groupsFor(ScenarioControls controls, Set<String> conditions) {
        var reads = new LinkedHashSet<Read>();
        for (String id : conditions) {
            var tests = choices.get(id);
            if (tests != null) tests.forEach(test -> reads.add(test.read()));
        }
        var coupledWorlds = controls.groups().stream().filter(group -> group.axis() == Axis.DIMENSION)
                .filter(group -> group.options().stream().map(Option::id).anyMatch(biomeReachability::containsKey))
                .map(group -> partitions.get(group.defaultOptionId()).read()).map(ScenarioWorldConstraints::worldEntity)
                .collect(Collectors.toSet());
        var locationWorlds = reads.stream().filter(read -> read.kind() == Axis.DIMENSION || read.kind() == Axis.BIOME)
                .map(ScenarioWorldConstraints::worldEntity).filter(coupledWorlds::contains).collect(Collectors.toSet());
        return controls.groups().stream().filter(group -> {
            Read read = partitions.get(group.defaultOptionId()).read();
            return (read.kind() == Axis.DIMENSION || read.kind() == Axis.BIOME) && locationWorlds.contains(worldEntity(read))
                    || partitionReads.get(group.defaultOptionId()).stream().anyMatch(reads::contains);
        }).toList();
    }

    record ProbedGroups(List<String> selected, Map<Read, ResourceLocation> biomes) {}

    ProbedGroups probeGroups(ScenarioControls controls, SimulationInput previous, LootContext context) {
        List<String> selected = new ArrayList<>();
        Map<Read, ResourceLocation> biomes = new LinkedHashMap<>();
        Set<Read> feet = new LinkedHashSet<>();
        for (var group : controls.groups()) {
            if (!group.active(previous.disabledMods(), previous.enabledConditions())) continue;
            Read read = partitions.get(group.defaultOptionId()).read();
            var value = probeValue(read, context);
            if (read.kind() == Axis.BIOME && value != null) biomes.put(read, value);
            if (read.kind() == Axis.DIMENSION) {
                feet.add(new Read(read.entity(), Axis.BIOME, false, BlockPos.ZERO));
            }
            var choice = value == null ? Optional.<String>empty() : group.options().stream().map(Option::id)
                    .filter(id -> partitions.get(id).matches().contains(value)).findFirst();
            selected.add(choice.orElseGet(() -> group.selectedOptionId(previous).orElse(group.defaultOptionId())));
        }
        // 即使群系轴降级为独立开关，也能识别脚下超出生成器范围的群系。
        for (Read read : feet) biomes.computeIfAbsent(read, key -> probeValue(key, context));
        return new ProbedGroups(selected, biomes);
    }

    private @Nullable ResourceLocation probeValue(Read read, LootContext context) {
        ServerLevel level = context.getLevel();
        if (read.entity().isPresent()) {
            var entity = context.getParamOrNull(read.entity().get().getParam());
            if (entity == null || !(entity.level() instanceof ServerLevel actual)) return null;
            level = actual;
        }
        return switch (read.kind()) {
            case DIMENSION -> level.dimension().location();
            case WEATHER -> level.isThundering() ? LootEnvironment.THUNDER
                    : level.isRaining() ? LootEnvironment.RAIN : LootEnvironment.NO_RAIN;
            case TIME -> {
                var time = times.get(read);
                long actual = time.period() == 0 ? Integer.toUnsignedLong((int) level.getDayTime()) : level.getDayTime() % time.period();
                if (actual < 0) yield null;
                long point = time.points().stream().mapToLong(ScenarioTime::tick).filter(tick -> tick <= actual).max().orElseThrow();
                yield ScenarioTime.id(point);
            }
            case BIOME -> {
                var origin = context.getParamOrNull(LootContextParams.ORIGIN);
                if (origin == null) yield null;
                if (read.truncate()) origin = new Vec3((int) origin.x, (int) origin.y, (int) origin.z);
                var offset = read.offset();
                BlockPos pos = BlockPos.containing(origin.add(offset.getX(), offset.getY(), offset.getZ()));
                var chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()),
                        SectionPos.blockToSectionCoord(pos.getZ()));
                if (chunk == null || !level.isInWorldBounds(pos)) yield null;
                yield level.getBiome(pos).unwrapKey().map(ResourceKey::location).orElse(null);
            }
        };
    }

    /** 返回此表是否签发了自然生成环境。 */
    public boolean naturalEnvironment() {
        return !natural.isEmpty();
    }

    /** 返回自然生成预设绑定的维度 ID 列表，按 ID 排序并去重。 */
    public List<ResourceLocation> naturalDimensions() {
        Set<ResourceLocation> dimensions = new LinkedHashSet<>();
        for (var test : natural) {
            if (test.read().kind() == Axis.DIMENSION) {
                dimensions.addAll(test.matches());
            }
        }
        return dimensions.stream().sorted().toList();
    }

    /** 返回自然预设显式声明并展开的群系 ID，按 ID 排序并去重。 */
    public List<ResourceLocation> naturalBiomes() {
        if (!explicitNaturalBiomes) return List.of();
        Set<ResourceLocation> biomes = new LinkedHashSet<>();
        for (var test : natural) {
            if (test.read().kind() == Axis.BIOME) {
                biomes.addAll(test.matches());
            }
        }
        return biomes.stream().sorted().toList();
    }

    /** 按自选场景中生效的维度选项查询群系分区可达性。 */
    public boolean isBiomePartitionReachable(ScenarioControls controls, SimulationInput input, String biomeOptionId) {
        if (input.environment() != Environment.CONCRETE) return true;
        var groups = selectGroups(controls, input.enabledConditions(), input.disabledMods(), input.environment());
        String dimension = groups.dimensions().get(worldEntity(partitions.get(biomeOptionId).read()));
        return dimension == null || isBiomePartitionReachable(dimension, biomeOptionId);
    }

    private record GroupChoices(Map<ExclusiveScenarioGroup, String> options,
                                Map<Optional<EntityTarget>, String> dimensions) {}

    private GroupChoices selectGroups(ScenarioControls controls, Collection<String> enabled,
                                      Collection<String> disabled, Environment environment) {
        boolean concrete = environment == Environment.CONCRETE;
        Map<ExclusiveScenarioGroup, String> options = new LinkedHashMap<>();
        Map<Optional<EntityTarget>, String> dimensions = new HashMap<>();
        var active = controls.groups().stream().filter(group -> group.active(disabled, enabled)).toList();
        for (var group : active) {
            var selected = group.options().stream().map(Option::id).filter(enabled::contains).findFirst();
            selected.ifPresent(id -> options.put(group, id));
            if (environment != Environment.NATURAL && group.axis() == Axis.DIMENSION && (concrete || selected.isPresent())) {
                String id = selected.orElse(group.defaultOptionId());
                dimensions.put(worldEntity(partitions.get(id).read()), id);
            }
        }
        if (concrete) {
            for (var group : active) {
                options.computeIfAbsent(group, key -> defaultGroupOption(key, dimensions));
            }
        }
        return new GroupChoices(options, dimensions);
    }

    private String defaultGroupOption(ExclusiveScenarioGroup group, Map<Optional<EntityTarget>, String> dimensions) {
        if (group.axis() != Axis.BIOME) return group.defaultOptionId();
        String dimension = dimensions.get(worldEntity(partitions.get(group.defaultOptionId()).read()));
        return dimension == null ? group.defaultOptionId() : preferredReachableBiomePartition(dimension, group).orElseThrow();
    }

    private Map<Optional<EntityTarget>, Set<ResourceLocation>> biomeDomains(GroupChoices groups) {
        Map<Optional<EntityTarget>, Set<ResourceLocation>> result = new HashMap<>();
        groups.dimensions().forEach((entity, id) -> {
            var reachable = biomeReachability.get(id);
            if (reachable != null) result.put(entity, reachable);
        });
        return Map.copyOf(result);
    }

    List<String> completeGroupSelections(ScenarioControls controls, Collection<String> enabled,
                                         Collection<String> disabled, Environment environment) {
        return List.copyOf(selectGroups(controls, enabled, disabled, environment).options().values());
    }

    /** 补齐自选场景的活跃组，按当前维度修复群系分区及独立群系选择。 */
    public SimulationInput alignBiomePartitions(ScenarioControls controls, SimulationInput input) {
        return alignBiomePartitions(controls, input, Map.of()).input();
    }

    record BiomeAlignment(SimulationInput input, boolean usedFallback) {}

    BiomeAlignment alignBiomePartitions(ScenarioControls controls, SimulationInput input,
                                        Map<Read, ResourceLocation> observedBiomes) {
        if (input.environment() != Environment.CONCRETE) return new BiomeAlignment(input, false);
        var groups = selectGroups(controls, input.enabledConditions(), input.disabledMods(), input.environment());
        var biomeDomains = biomeDomains(groups);
        var ids = new LinkedHashSet<>(input.enabledConditions());
        controls.groups().forEach(group -> group.options().forEach(option -> ids.remove(option.id())));
        boolean fallback = observedBiomes.entrySet().stream().anyMatch(entry -> {
            var reachable = biomeDomains.get(worldEntity(entry.getKey()));
            return reachable != null && !reachable.contains(entry.getValue());
        });
        for (var entry : groups.options().entrySet()) {
            var group = entry.getKey();
            String id = entry.getValue();
            if (group.axis() == Axis.BIOME) {
                var reachable = biomeDomains.get(worldEntity(partitions.get(id).read()));
                var observed = observedBiomes.get(partitions.get(id).read());
                if (reachable != null && (!biomeReachable(id, reachable) || observed != null && !reachable.contains(observed))) {
                    id = preferredBiomePartition(group, reachable).orElseThrow();
                    fallback = true;
                }
            }
            ids.add(id);
        }
        fallback |= retainCompatibleBiomeChoices(controls, ids, input.disabledMods(), biomeDomains.keySet());
        return new BiomeAlignment(new SimulationInput(List.copyOf(ids), input.disabledMods(), input.params(), input.environment()),
                fallback);
    }

    private boolean retainCompatibleBiomeChoices(ScenarioControls controls, Set<String> ids, List<String> disabled,
                                                 Set<Optional<EntityTarget>> restrictedWorlds) {
        if (restrictedWorlds.isEmpty()) return false;
        var affected = new ArrayList<String>();
        for (var option : controls.conditions()) {
            if (!ids.contains(option.id()) || !option.active(disabled)) continue;
            var tests = choices.get(option.inverted() ? ConditionOption.oppositeId(option.id()) : option.id());
            if (tests != null && tests.stream().anyMatch(test -> test.read().kind() == Axis.BIOME
                    && restrictedWorlds.contains(worldEntity(test.read())))) {
                affected.add(option.id());
            }
        }
        if (affected.isEmpty() || !conflicts(controls, ids, disabled, Environment.CONCRETE)) return false;
        affected.forEach(ids::remove);
        if (conflicts(controls, ids, disabled, Environment.CONCRETE)) {
            ids.addAll(affected);
            return false;
        }
        boolean removed = false;
        for (String option : affected) {
            ids.add(option);
            if (!conflicts(controls, ids, disabled, Environment.CONCRETE)) continue;
            ids.remove(option);
            removed = true;
        }
        return removed;
    }

    /** 仅在所有与已选事实相符的世界读取均被排除时报告冲突。 */
    public boolean conflicts(ScenarioControls controls, Collection<String> enabled, Collection<String> disabledMods,
                             Environment environment) {
        return !selection(controls, enabled, disabledMods, environment).possible();
    }

    /** 在当前场景的世界读取域上查询分支条件。 */
    public Selection selection(ScenarioControls controls, Collection<String> enabled, Collection<String> disabledMods,
                               Environment environment) {
        return selection(controls, enabled, disabledMods, environment, true);
    }

    Selection probingSelection(ScenarioControls controls, SimulationInput input) {
        return selection(controls, input.enabledConditions(), input.disabledMods(), input.environment(), false);
    }

    private Selection selection(ScenarioControls controls, Collection<String> enabled, Collection<String> disabledMods,
                                Environment environment, boolean bindWitness) {
        Map<Read, Set<ResourceLocation>> allowed = new LinkedHashMap<>();
        List<List<Test>> excluded = new ArrayList<>();
        if (environment == Environment.NATURAL) {
            natural.forEach(test -> allowed.put(test.read(), test.matches()));
        }
        var groups = selectGroups(controls, enabled, disabledMods, environment);
        var biomeDomains = biomeDomains(groups);
        for (var tests : choices.values()) {
            for (var test : tests) {
                var read = test.read();
                if (read.kind() != Axis.BIOME) continue;
                var reachable = biomeDomains.get(worldEntity(read));
                if (reachable != null) allowed.put(read, reachable);
            }
        }
        groups.options().values().forEach(id -> restrictPartition(allowed, id));
        for (var option : controls.conditions()) {
            if (!enabled.contains(option.id()) || !option.active(disabledMods)) continue;
            var tests = choices.get(option.inverted() ? ConditionOption.oppositeId(option.id()) : option.id());
            if (tests == null) continue;
            if (option.inverted()) {
                if (tests.size() == 1) restrict(allowed, tests.getFirst(), false);
                else excluded.add(tests);
            } else {
                for (var test : tests) restrict(allowed, test, true);
            }
        }
        if (environment == Environment.CONCRETE && bindWitness) {
            // 遗留大域选项仍然可选。先找到满足已选正反事实的分支，再固定每个读取。
            choices.values().stream().flatMap(List::stream)
                    .forEach(test -> allowed.putIfAbsent(test.read(), domain(allowed, test.read())));
            var witness = new Search().find(allowed, excluded, 0);
            if (witness != null) {
                allowed.clear();
                witness.forEach((read, domain) -> allowed.put(read, Set.of(LootEnvironment.representative(read.kind(), domain))));
            }
        }
        return new Selection(allowed, List.copyOf(excluded), biomeDomains, environment);
    }

    /** 同一个有效场景的有限域约束，可复用于多条展示分支。 */
    public final class Selection {
        private final Map<Read, Set<ResourceLocation>> allowed;
        private final List<List<Test>> excluded;
        private final Map<Optional<EntityTarget>, Set<ResourceLocation>> biomeDomains;
        private final Environment environment;
        private final Map<String, Optional<Boolean>> outcomes = new HashMap<>();

        private Selection(Map<Read, Set<ResourceLocation>> allowed, List<List<Test>> excluded,
                          Map<Optional<EntityTarget>, Set<ResourceLocation>> biomeDomains, Environment environment) {
            this.allowed = allowed;
            this.excluded = excluded;
            this.biomeDomains = biomeDomains;
            this.environment = environment;
        }

        Map<Read, Set<ResourceLocation>> executionDomains() {
            return allowed;
        }

        List<ResourceLocation> originDomain(Axis axis) {
            Set<ResourceLocation> values = null;
            for (var entry : allowed.entrySet()) {
                var key = AxisKey.of(entry.getKey());
                if (key.kind() != axis || key.entity().isPresent() || !key.offset().equals(BlockPos.ZERO)) continue;
                if (values == null) values = new LinkedHashSet<>(entry.getValue());
                else values.retainAll(entry.getValue());
            }
            return values == null ? List.of() : values.stream().sorted().toList();
        }

        Map<Optional<EntityTarget>, Set<ResourceLocation>> biomeDomains() {
            return biomeDomains;
        }

        Set<ResourceLocation> executionDomain(Read read, LootTableSourceSnapshot sources) {
            if (read.kind() == Axis.BIOME) {
                var reachable = biomeDomains.get(worldEntity(read));
                if (reachable != null) return reachable;
            }
            return read.domain(sources);
        }

        Environment environment() {
            return environment;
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
            return new Search().possible(allowed, excluded);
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
            return constrained && !new Search().possible(narrowed, negatives);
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
                    else for (var test : tests) restrict(narrowed, test, true);
                    yield true;
                }
            };
        }

        private @Nullable Boolean derive(List<Test> tests) {
            var narrowed = new LinkedHashMap<>(allowed);
            for (var test : tests) restrict(narrowed, test, true);
            if (!new Search().possible(narrowed, excluded)) return false;
            var withNegation = new ArrayList<>(excluded);
            withNegation.add(tests);
            return !new Search().possible(allowed, withNegation) ? Boolean.TRUE : null;
        }
    }

    private Set<ResourceLocation> domain(Map<Read, Set<ResourceLocation>> allowed, Read read) {
        Set<ResourceLocation> selected = allowed.get(read);
        if (selected != null) return selected;
        return read.kind() == Axis.TIME ? times.get(read).points() : domains.get(read.kind());
    }

    private void restrictPartition(Map<Read, Set<ResourceLocation>> allowed, String optionId) {
        Test partition = partitions.get(optionId);
        for (Read read : partitionReads.get(optionId)) {
            restrict(allowed, new Test(read, partition.matches()), true);
        }
    }

    private void restrict(Map<Read, Set<ResourceLocation>> allowed, Test test, boolean matches) {
        var next = new LinkedHashSet<>(domain(allowed, test.read()));
        if (matches) next.retainAll(test.matches());
        else next.removeAll(test.matches());
        allowed.put(test.read(), next);
    }

    private final class Search {
        private int remaining = SEARCH_BUDGET;

        boolean possible(Map<Read, Set<ResourceLocation>> allowed, List<List<Test>> excluded) {
            return find(allowed, excluded, 0) != null || remaining == 0;
        }

        @Nullable Map<Read, Set<ResourceLocation>> find(Map<Read, Set<ResourceLocation>> allowed,
                                                       List<List<Test>> excluded, int index) {
            if (allowed.values().stream().anyMatch(Set::isEmpty)) return null;
            while (index < excluded.size()) {
                var conjunction = excluded.get(index++);
                if (conjunction.stream().anyMatch(test -> domain(allowed, test.read()).stream().noneMatch(test.matches()::contains)))
                    continue;
                // 否定一个合取只需让其中一个读取落在匹配集合之外。
                for (var test : conjunction) {
                    if (test.matches().containsAll(domain(allowed, test.read()))) continue;
                    if (remaining == 0) return null;
                    remaining--;
                    var branch = new LinkedHashMap<>(allowed);
                    restrict(branch, test, false);
                    var witness = find(branch, excluded, index);
                    if (witness != null) return witness;
                }
                return null;
            }
            return new LinkedHashMap<>(allowed);
        }
    }

    private static void write(RegistryFriendlyByteBuf buf, ScenarioWorldConstraints constraints) {
        buf.writeBoolean(constraints.hasTool);
        buf.writeBoolean(constraints.mayHaveExplosionRadius);
        buf.writeBoolean(constraints.mayHaveAttacker);
        buf.writeBoolean(constraints.explicitNaturalBiomes);
        buf.writeVarInt(constraints.choices.size());
        constraints.choices.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            buf.writeUtf(entry.getKey());
            writeTests(buf, entry.getValue());
        });
        List<Map.Entry<String, Test>> partitions = constraints.partitions.entrySet().stream()
                .sorted(Map.Entry.comparingByKey()).toList();
        Set<Read> uniqueReads = new LinkedHashSet<>();
        constraints.natural.forEach(test -> uniqueReads.add(test.read()));
        for (var entry : partitions) {
            uniqueReads.add(entry.getValue().read());
            uniqueReads.addAll(constraints.partitionReads.get(entry.getKey()));
        }
        List<Read> readDictionary = uniqueReads.stream().sorted(READ_ORDER).toList();
        Map<Read, Integer> readIndexes = new HashMap<>();
        for (int i = 0; i < readDictionary.size(); i++) readIndexes.put(readDictionary.get(i), i);

        Set<Set<ResourceLocation>> uniqueMatches = new LinkedHashSet<>(constraints.biomeReachability.values());
        constraints.natural.forEach(test -> uniqueMatches.add(test.matches()));
        partitions.forEach(entry -> uniqueMatches.add(entry.getValue().matches()));
        List<List<ResourceLocation>> matchesDictionary = uniqueMatches.stream()
                .map(matches -> matches.stream().sorted().toList()).sorted(ScenarioWorldConstraints::compareIds).toList();
        Map<Set<ResourceLocation>, Integer> matchesIndexes = new HashMap<>();
        for (int i = 0; i < matchesDictionary.size(); i++) {
            matchesIndexes.put(Set.copyOf(matchesDictionary.get(i)), i);
        }

        buf.writeVarInt(partitions.size());
        buf.writeVarInt(readDictionary.size());
        readDictionary.forEach(read -> writeRead(buf, read));
        buf.writeVarInt(matchesDictionary.size());
        for (List<ResourceLocation> matches : matchesDictionary) {
            buf.writeVarInt(matches.size());
            matches.forEach(buf::writeResourceLocation);
        }
        buf.writeVarInt(constraints.natural.size());
        for (var test : constraints.natural) {
            buf.writeVarInt(readIndexes.get(test.read()));
            buf.writeVarInt(matchesIndexes.get(test.matches()));
        }
        for (var entry : partitions) {
            String optionId = entry.getKey();
            buf.writeUtf(optionId);
            buf.writeVarInt(readIndexes.get(entry.getValue().read()));
            List<Read> associatedReads = constraints.partitionReads.get(optionId).stream().sorted(READ_ORDER).toList();
            buf.writeVarInt(associatedReads.size());
            associatedReads.forEach(read -> buf.writeVarInt(readIndexes.get(read)));
            buf.writeVarInt(matchesIndexes.get(entry.getValue().matches()));
            buf.writeBoolean(constraints.defaultComplements.contains(optionId));
        }
        buf.writeVarInt(constraints.biomeReachability.size());
        for (int i = 0; i < partitions.size(); i++) {
            var possible = constraints.biomeReachability.get(partitions.get(i).getKey());
            if (possible == null) continue;
            buf.writeVarInt(i);
            buf.writeVarInt(matchesIndexes.get(possible));
        }
        buf.writeVarInt(constraints.times.size());
        constraints.times.entrySet().stream().sorted(Map.Entry.comparingByKey(READ_ORDER)).forEach(entry -> {
            writeTest(buf, new Test(entry.getKey(), entry.getValue().points()));
            buf.writeVarLong(entry.getValue().period());
        });
        buf.writeVarInt(constraints.domains.size());
        for (Axis kind : Axis.values()) {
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
        boolean explicitNaturalBiomes = buf.readBoolean();
        int count = SimulationInputCodec.count(buf, SimulationScenarioPlanner.MAX_CONDITIONS);
        Map<String, List<Test>> choices = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            if (choices.putIfAbsent(buf.readUtf(), readTests(buf)) != null) {
                throw new IllegalArgumentException("Duplicate world choice");
            }
        }
        int partitionCount = SimulationInputCodec.count(buf, MAX_PARTITIONS);
        int maxReads = Math.min(partitionCount * MAX_PARTITION_READS + MAX_NATURAL_READS, MAX_DICTIONARY_READS);
        int readCount = SimulationInputCodec.count(buf, Math.min(maxReads, buf.readableBytes() / MIN_READ_BYTES));
        List<Read> readDictionary = new ArrayList<>(readCount);
        Set<Read> uniqueReads = new LinkedHashSet<>();
        for (int i = 0; i < readCount; i++) {
            var read = readRead(buf);
            if (!uniqueReads.add(read)) throw new IllegalArgumentException("Duplicate world read dictionary entry");
            readDictionary.add(read);
        }
        int matchesCount = SimulationInputCodec.count(buf, partitionCount * 2 + MAX_NATURAL_READS);
        List<Set<ResourceLocation>> matchesDictionary = new ArrayList<>(matchesCount);
        for (int i = 0; i < matchesCount; i++) matchesDictionary.add(readIds(buf));
        int naturalCount = SimulationInputCodec.count(buf, MAX_NATURAL_READS);
        List<Test> natural = new ArrayList<>(naturalCount);
        Set<Read> naturalReads = new LinkedHashSet<>();
        for (int i = 0; i < naturalCount; i++) {
            Read read = readDictionary.get(readIndex(buf, readDictionary.size()));
            var matches = matchesDictionary.get(readIndex(buf, matchesDictionary.size()));
            if ((read.kind() != Axis.DIMENSION && read.kind() != Axis.BIOME) || !naturalReads.add(read)
                    || matches.isEmpty() || !read.offset().equals(BlockPos.ZERO)
                    || read.kind() == Axis.DIMENSION && (read.truncate() || matches.size() != 1)) {
                throw new IllegalArgumentException("Invalid natural environment read");
            }
            natural.add(new Test(read, matches));
        }
        if (explicitNaturalBiomes && natural.stream().noneMatch(test -> test.read().kind() == Axis.BIOME)) {
            throw new IllegalArgumentException("Missing explicit natural biome domain");
        }
        Map<String, Test> partitions = new LinkedHashMap<>();
        Map<String, List<Read>> partitionReads = new LinkedHashMap<>();
        Set<String> defaultComplements = new LinkedHashSet<>();
        for (int i = 0; i < partitionCount; i++) {
            String optionId = buf.readUtf();
            Read read = readDictionary.get(readIndex(buf, readDictionary.size()));
            int associatedReadCount = SimulationInputCodec.count(buf, Math.min(MAX_PARTITION_READS, readDictionary.size()));
            if (associatedReadCount == 0) throw new IllegalArgumentException("Partition has no associated reads");
            List<Read> associatedReads = new ArrayList<>(associatedReadCount);
            Set<Read> uniqueAssociatedReads = new LinkedHashSet<>();
            for (int j = 0; j < associatedReadCount; j++) {
                Read associatedRead = readDictionary.get(readIndex(buf, readDictionary.size()));
                if (!AxisKey.of(read).equals(AxisKey.of(associatedRead)) || !uniqueAssociatedReads.add(associatedRead)) {
                    throw new IllegalArgumentException("Invalid partition read association");
                }
                associatedReads.add(associatedRead);
            }
            Set<ResourceLocation> matches = matchesDictionary.get(readIndex(buf, matchesDictionary.size()));
            if (matches.isEmpty() || partitions.putIfAbsent(optionId, new Test(read, matches)) != null) {
                throw new IllegalArgumentException("Invalid world partition");
            }
            partitionReads.put(optionId, List.copyOf(associatedReads));
            if (buf.readBoolean()) defaultComplements.add(optionId);
        }
        var biomeReachability = readBiomeReachability(buf, partitions, matchesDictionary);
        int timeCount = SimulationInputCodec.count(buf, EntityTarget.values().length + 1);
        Map<Read, TimeDomain> timeDomains = new LinkedHashMap<>();
        for (int i = 0; i < timeCount; i++) {
            var test = readTest(buf);
            timeDomains.put(test.read(), new TimeDomain(buf.readVarLong(), test.matches()));
        }
        Map<Axis, Set<ResourceLocation>> domains = new EnumMap<>(Axis.class);
        int domainCount = SimulationInputCodec.count(buf, Axis.values().length);
        for (int i = 0; i < domainCount; i++) domains.put(buf.readEnum(Axis.class), readIds(buf));
        return new ScenarioWorldConstraints(choices, natural, explicitNaturalBiomes, partitions, partitionReads, defaultComplements,
                biomeReachability, timeDomains, domains,
                hasTool, mayHaveExplosionRadius, mayHaveAttacker);
    }

    // 分区索引沿用线路顺序，群系域与分区成员共用 matches 字典。
    private static Map<String, Set<ResourceLocation>> readBiomeReachability(RegistryFriendlyByteBuf buf,
            Map<String, Test> partitions, List<Set<ResourceLocation>> matchesDictionary) {
        var partitionIds = List.copyOf(partitions.keySet());
        int maxRows = 0;
        for (var partition : partitions.values()) if (partition.read().kind() == Axis.DIMENSION) maxRows++;
        int count = SimulationInputCodec.count(buf, maxRows);
        Map<String, Set<ResourceLocation>> result = new HashMap<>();
        for (int i = 0; i < count; i++) {
            String dimension = partitionIds.get(readIndex(buf, partitionIds.size()));
            var reachable = matchesDictionary.get(readIndex(buf, matchesDictionary.size()));
            if (partitions.get(dimension).read().kind() != Axis.DIMENSION || reachable.isEmpty()
                    || result.putIfAbsent(dimension, reachable) != null) {
                throw new IllegalArgumentException("Invalid dimension biome domain");
            }
        }
        return result;
    }

    private static int compareIds(List<ResourceLocation> left, List<ResourceLocation> right) {
        int commonSize = Math.min(left.size(), right.size());
        for (int i = 0; i < commonSize; i++) {
            int comparison = left.get(i).compareTo(right.get(i));
            if (comparison != 0) return comparison;
        }
        return Integer.compare(left.size(), right.size());
    }

    private static int readIndex(RegistryFriendlyByteBuf buf, int size) {
        int index = buf.readVarInt();
        if (index < 0 || index >= size) throw new IllegalArgumentException("Invalid dictionary index");
        return index;
    }

    private static void writeTests(RegistryFriendlyByteBuf buf, List<Test> tests) {
        buf.writeVarInt(tests.size());
        tests.forEach(test -> writeTest(buf, test));
    }

    private static void writeTest(RegistryFriendlyByteBuf buf, Test test) {
        writeRead(buf, test.read());
        writeIds(buf, test.matches());
    }

    private static void writeRead(RegistryFriendlyByteBuf buf, Read read) {
        buf.writeBoolean(read.entity().isPresent());
        read.entity().ifPresent(buf::writeEnum);
        buf.writeEnum(read.kind());
        buf.writeBoolean(read.truncate());
        buf.writeInt(read.offset().getX());
        buf.writeInt(read.offset().getY());
        buf.writeInt(read.offset().getZ());
    }

    private static List<Test> readTests(RegistryFriendlyByteBuf buf) {
        int count = SimulationInputCodec.count(buf, buf.readableBytes());
        List<Test> tests = new ArrayList<>();
        for (int i = 0; i < count; i++) tests.add(readTest(buf));
        return List.copyOf(tests);
    }

    private static Test readTest(RegistryFriendlyByteBuf buf) {
        return new Test(readRead(buf), readIds(buf));
    }

    private static Read readRead(RegistryFriendlyByteBuf buf) {
        var entity = buf.readBoolean() ? Optional.of(buf.readEnum(EntityTarget.class)) : Optional.<EntityTarget>empty();
        Axis axis = buf.readEnum(Axis.class);
        boolean truncate = buf.readBoolean();
        return new Read(entity, axis, truncate, new BlockPos(buf.readInt(), buf.readInt(), buf.readInt()));
    }

    private static void writeIds(RegistryFriendlyByteBuf buf, Set<ResourceLocation> ids) {
        buf.writeVarInt(ids.size());
        ids.stream().sorted().forEach(buf::writeResourceLocation);
    }

    private static Set<ResourceLocation> readIds(RegistryFriendlyByteBuf buf) {
        int size = SimulationInputCodec.count(buf, buf.readableBytes());
        Set<ResourceLocation> ids = new LinkedHashSet<>();
        for (int i = 0; i < size; i++) {
            if (!ids.add(buf.readResourceLocation())) throw new IllegalArgumentException("Duplicate world domain ID");
        }
        return Set.copyOf(ids);
    }
}
