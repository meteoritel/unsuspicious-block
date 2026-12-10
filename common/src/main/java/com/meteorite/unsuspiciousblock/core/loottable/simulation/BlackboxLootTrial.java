package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingSettings;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.mixin.loottable.LoadedLootChunkAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/** 平台单步试抽使用的场景快照、合成工具与输入栈。 */
public record BlackboxLootTrial(ResourceLocation modifier, ResourceLocation query, Site site, int draw,
                               ItemStack tool, float luck, long seed, List<ItemStack> input) {
    /** 请求位置只携带维度与坐标。同步状态在服务端捕获时签发。 */
    public record Position(ResourceKey<Level> dimension, Vec3 coordinates) {}

    /** 当前场景允许执行的修改器以及与玩家实体无关的试抽位置。 */
    public record Target(Site site, Map<ResourceLocation, String> owners, SiteKey key) {
        public Target {
            owners = Map.copyOf(owners);
        }
    }

    /** 同代试抽在已签发抽取入口和输入之外的环境身份。 */
    public record SiteKey(ResourceKey<Level> dimension, Vec3 position, List<Holder<Biome>> biomes) {}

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

    /** 签发受不透明修改器影响的按需场景。 */
    public static @Nullable Target target(MinecraftServer server, SimulationConstraintCatalog catalog,
                                          LootInvocationPlan plan, LootRuleSet rules, LootTrackingSettings settings,
                                          Position request, @Nullable Position synced) {
        if (!settings.blackboxProbingEnabled()) return null;
        var owners = new LinkedHashMap<ResourceLocation, String>();
        for (var rule : plan.applicableModifiers(rules)) {
            if (rule.domain().provenance().tier() == Tier.OPAQUE_FALLBACK
                    && !plan.input().disabledMods().contains(rule.owner()) && settings.allowsBlackboxProbe(rule.id())) {
                owners.put(rule.id(), rule.owner());
            }
        }
        if (owners.isEmpty()) return null;
        var site = resolveSite(server, catalog, plan.input(), request, synced);
        if (site == null) return null;
        var actualBiomes = site.biomes.isEmpty() ? List.of(site.level.getBiome(BlockPos.containing(site.origin))) : site.biomes;
        return new Target(site, owners, new SiteKey(site.level.dimension(), site.origin, actualBiomes));
    }

    private static @Nullable Site resolveSite(MinecraftServer server, SimulationConstraintCatalog catalog,
                                             SimulationInput input, Position request, @Nullable Position synced) {
        var world = catalog.worldConstraints();
        var environment = input.environment();
        var selection = world.probingSelection(catalog.controls(), input);
        var dimensions = environment == Environment.NATURAL ? world.naturalDimensions()
                : selection.originDomain(Axis.DIMENSION);
        if (environment == Environment.CONCRETE && synced != null) {
            return chooseSite(server, synced.dimension(), request, synced, List.of());
        }
        var biomes = environment == Environment.NATURAL ? world.naturalBiomes()
                : environment == Environment.CONCRETE ? selection.originDomain(Axis.BIOME) : List.<ResourceLocation>of();
        if (dimensions.isEmpty() || dimensions.contains(request.dimension().location())) {
            var site = chooseSite(server, request.dimension(), request, null, biomes);
            if (site != null) return site;
        }
        for (var dimension : dimensions) {
            if (dimension.equals(request.dimension().location())) continue;
            var site = chooseSite(server, ResourceKey.create(Registries.DIMENSION, dimension), request, null, biomes);
            if (site != null) return site;
        }
        return null;
    }

    private static @Nullable Site chooseSite(MinecraftServer server, ResourceKey<Level> dimension, Position request,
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
        var biomes = biomeIds.stream().<Holder<Biome>>mapMulti((id, holder) -> registry.getHolder(id).ifPresent(holder))
                .toList();
        Vec3 origin;
        if (biomes.isEmpty()) {
            var requestBlock = BlockPos.containing(request.coordinates());
            origin = request.dimension().equals(dimension) && isLoaded(level, requestBlock)
                    ? Vec3.atBottomCenterOf(requestBlock) : loadedRepresentative(level);
        } else {
            origin = loadedRepresentative(level);
            if (origin == null && request.dimension().equals(dimension)) {
                var requestBlock = BlockPos.containing(request.coordinates());
                var center = new ChunkPos(requestBlock).getMiddleBlockPosition(representativeHeight(level));
                if (isLoaded(level, center)) {
                    origin = Vec3.atBottomCenterOf(center);
                }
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
