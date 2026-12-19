package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingSettings;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.mixin.loottable.LoadedLootChunkAccess;
import com.meteorite.unsuspiciousblock.platform.Services;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 平台单步试抽使用的场景快照、合成工具与输入栈。 */
public record BlackboxLootTrial(ResourceLocation modifier, ResourceLocation query, ResourceLocation table, Site site, int draw,
                               LootHost host, SimulationProfile profile, RandomSource random,
                               Session session, Access access) {
    /** 编译与隔离回放分别累计读集，跨阶段只传递不可变快照。 */
    public static final class Access {
        boolean biome;
        boolean tool;
        boolean luck;

        void include(BlackboxLootEvidence.Dependencies dependencies) {
            tool |= dependencies.tool();
            luck |= dependencies.luck();
            biome |= dependencies.biome();
        }

        BlackboxLootEvidence.Dependencies snapshot() {
            return new BlackboxLootEvidence.Dependencies(tool, luck, biome);
        }
    }

    /** 每个任务独占假人，每抽独占上下文。 */
    public static final class Session {
        private final ChildCallTrace calls = new ChildCallTrace();
        private final Predicate<ResourceLocation> allowed;
        private final LootTableSourceSnapshot sources;
        private final SimulationProfile profile;
        private final Set<ItemStack> pendingMaps;

        Session(Predicate<ResourceLocation> allowed, LootTableSourceSnapshot sources, SimulationProfile profile,
                Set<ItemStack> pendingMaps) {
            this.allowed = allowed;
            this.sources = sources;
            this.profile = profile;
            this.pendingMaps = pendingMaps;
        }

        ItemStack explorationMap(ExplorationMapFunction map, ItemStack stack, LootContext context) {
            if (!stack.is(Items.MAP)) return stack;
            boolean origin = context.hasParam(LootContextParams.ORIGIN);
            Boolean located = LootNativeFunctions.mapLocation(map, origin, context.getLevel(), sources, profile);
            if (located == null) pendingMaps.add(stack);
            return Boolean.TRUE.equals(located) ? new ItemStack(Items.FILLED_MAP) : stack;
        }

        /** FULL 嵌套调度同样服从试抽黑名单与熔断。 */
        public boolean allows(ResourceLocation modifier) {
            return allowed.test(modifier);
        }

        public ChildCallTrace calls() {
            return calls;
        }

        private final ObjectArrayList<ItemStack> items = new ObjectArrayList<>();

        private @Nullable ServerPlayer actor;
        private @Nullable LootContext context;

        /** 延迟构造本任务的空装角色。 */
        public ServerPlayer actor(Supplier<ServerPlayer> factory) {
            if (actor == null) {
                actor = factory.get();
            }
            return actor;
        }

        /** 同一抽的修改器共享上下文与随机流。 */
        public LootContext context(Supplier<LootContext> factory) {
            if (context == null) {
                context = factory.get();
            }
            return context;
        }

        void begin() {
            context = null;
            items.clear();
        }

        /** 供当前槽读取的列表。 */
        public ObjectArrayList<ItemStack> items() {
            return items;
        }
    }

    /** 请求位置只携带维度与坐标。同步状态在服务端捕获时签发。 */
    public record Position(ResourceKey<Level> dimension, Vec3 coordinates) {}

    /** 当前场景允许执行的有序修改器、试抽原点与回放群系。 */
    public record Target(Site site, List<LootModifierRule> modifiers, SiteKey key, List<Holder<Biome>> replayBiomes) {
        public Target {
            modifiers = List.copyOf(modifiers);
            replayBiomes = List.copyOf(replayBiomes);
        }

        /** 玩家主动绑定了实时位置时，本次试抽只使用当代内存。 */
        public boolean livePosition() {
            return key.syncedPosition() != null;
        }
    }

    /** 常规场景由目标维度和群系集标识，实时定位另带同步坐标。 */
    public record SiteKey(ResourceKey<Level> dimension, @Nullable Vec3 syncedPosition,
                          List<ResourceLocation> biomes, List<ResourceLocation> modifiers, List<String> blacklist) {
        public SiteKey {
            biomes = List.copyOf(biomes);
            modifiers = List.copyOf(modifiers);
            blacklist = List.copyOf(blacklist);
        }
    }

    /** 整个试抽批次共享同一原点，目标群系按抽次轮询。 */
    public record Site(ServerLevel level, Vec3 origin, List<Holder<Biome>> biomes) {
        public Site {
            biomes = List.copyOf(biomes);
        }

        /** 每次执行前确认原点仍位于已加载区块。 */
        public boolean loaded() {
            return isLoaded(level, BlockPos.containing(origin));
        }

        /** 返回本次调用定向的群系，空值沿用该世界的原版读取。 */
        public @Nullable Holder<Biome> biome(int draw) {
            return biomes.isEmpty() ? null : biomes.get(Math.floorMod(draw, biomes.size()));
        }
    }

    /** 仅符合试抽准入条件的请求会因目标区块未加载而缺少站点。 */
    public record Binding(@Nullable Target target, boolean missingSite) {
        public static final Binding NONE = new Binding(null, false);
    }

    /** 签发受不透明修改器影响的按需场景。 */
    public static Binding bind(MinecraftServer server, SimulationConstraintCatalog catalog,
                                          LootInvocationPlan plan, LootTableSourceSnapshot sources,
                                          LootTrackingSettings settings,
                                          Position request, @Nullable Position synced, Predicate<ResourceLocation> fused) {
        if (!settings.blackboxProbingEnabled() || Services.PLATFORM.isolatedLootReplay().isEmpty()) {
            return Binding.NONE;
        }
        var modifiers = plan.modifiers().stream()
                .filter(rule -> rule.domain().provenance().tier() == Tier.OPAQUE_FALLBACK)
                .filter(rule -> !plan.input().disabledMods().contains(rule.owner()))
                .toList();
        if (modifiers.isEmpty() || modifiers.stream().anyMatch(rule ->
                !settings.allowsBlackboxProbe(rule.id()) || fused.test(rule.id()))) {
            return Binding.NONE;
        }
        var site = resolveSite(server, plan.address().tableId(), catalog, sources, plan.input(), request, synced);
        if (site == null) {
            return new Binding(null, true);
        }
        var replayBiomes = site.biomes().isEmpty()
                ? List.of(site.level.getBiome(BlockPos.containing(site.origin()))) : site.biomes();
        var biomeIds = replayBiomes.stream().map(biome -> biome.unwrapKey().orElseThrow().location()).distinct().sorted().toList();
        var ids = modifiers.stream().map(LootModifierRule::id).toList();
        var key = new SiteKey(site.level.dimension(), synced == null ? null : synced.coordinates(), biomeIds, ids,
                settings.blackboxProbingBlacklist());
        return new Binding(new Target(site, modifiers, key, replayBiomes), false);
    }

    private static @Nullable Site resolveSite(MinecraftServer server, ResourceLocation table,
                                             SimulationConstraintCatalog catalog, LootTableSourceSnapshot sources,
                                             SimulationInput input, Position request, @Nullable Position synced) {
        var world = catalog.worldConstraints();
        var environment = input.environment();
        var selection = world.probingSelection(catalog.controls(), input);
        var dimensions = environment == Environment.NATURAL ? world.naturalDimensions()
                : selection.originDomain(Axis.DIMENSION);
        if (environment == Environment.CONCRETE && synced != null) {
            var site = chooseSite(server, synced.dimension(), sources, request, synced, List.of());
            if (site == null) {
                Constants.LOG.debug("{}Blackbox loot probe skipped: table={} environment={} dimension={} reason=synced_unloaded",
                        Constants.LOG_TAG, table, environment, synced.dimension().location());
            }
            return site;
        }
        var biomes = environment == Environment.NATURAL ? world.naturalBiomes() : selection.originDomain(Axis.BIOME);
        if (dimensions.isEmpty() || dimensions.contains(request.dimension().location())) {
            var site = chooseSite(server, request.dimension(), sources, request, null, biomes);
            if (site != null) return site;
        }
        for (var dimension : dimensions) {
            if (dimension.equals(request.dimension().location())) continue;
            var site = chooseSite(server, ResourceKey.create(Registries.DIMENSION, dimension), sources, request, null, biomes);
            if (site != null) return site;
        }
        Constants.LOG.debug("{}Blackbox loot probe skipped: table={} environment={} requested_dimension={} target_dimensions={} reason=no_loaded_chunk",
                Constants.LOG_TAG, table, environment, request.dimension().location(), dimensions);
        return null;
    }

    private static @Nullable Site chooseSite(MinecraftServer server, ResourceKey<Level> dimension,
                                             LootTableSourceSnapshot sources, Position request,
                                             @Nullable Position synced, List<ResourceLocation> biomeIds) {
        var level = server.getLevel(dimension);
        if (level == null) {
            return null;
        }
        if (synced != null) {
            return isLoaded(level, BlockPos.containing(synced.coordinates()))
                    ? new Site(level, synced.coordinates(), List.of()) : null;
        }

        var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
        // 没有显式群系列表时，共用快照发现的目标维度自然群系域。同步位置在上方绑定真实单点。
        var ids = biomeIds.isEmpty()
                ? sources.naturallyReachableBiomes(dimension.location()).stream()
                : biomeIds.stream();
        var biomes = ids.distinct().sorted()
                .<Holder<Biome>>mapMulti((id, holder) -> registry.getHolder(id).ifPresent(holder)).toList();
        Vec3 origin = loadedRepresentative(level);
        if (origin == null && request.dimension().equals(dimension)) {
            var requestBlock = BlockPos.containing(request.coordinates());
            var center = new ChunkPos(requestBlock).getMiddleBlockPosition(representativeHeight(level));
            if (isLoaded(level, center)) {
                origin = Vec3.atBottomCenterOf(center);
            }
        }
        return origin == null ? null : new Site(level, origin, biomes);
    }

    private static @Nullable Vec3 loadedRepresentative(ServerLevel level) {
        var spawn = level.getLevelData().getSpawnPos();
        if (isLoaded(level, spawn)) return Vec3.atBottomCenterOf(spawn);
        int y = representativeHeight(level);
        BlockPos best = null;
        double distance = Double.POSITIVE_INFINITY;
        var chunks = (LoadedLootChunkAccess) level.getChunkSource().chunkMap;
        for (var holder : chunks.unsuspiciousblock$visibleChunks()) {
            var chunk = holder.getTickingChunk();
            if (chunk == null) continue;
            var candidate = chunk.getPos().getMiddleBlockPosition(y);
            double next = candidate.distSqr(spawn);
            boolean preferred = next < distance || next == distance && best != null && candidate.compareTo(best) < 0;
            if (preferred && isLoaded(level, candidate)) {
                best = candidate;
                distance = next;
            }
        }
        return best == null ? null : Vec3.atBottomCenterOf(best);
    }

    private static int representativeHeight(ServerLevel level) {
        return Mth.clamp(level.getLevelData().getSpawnPos().getY(), level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
    }

    private static boolean isLoaded(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.getChunkSource().getChunkNow(
                SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ())) != null;
    }
}
