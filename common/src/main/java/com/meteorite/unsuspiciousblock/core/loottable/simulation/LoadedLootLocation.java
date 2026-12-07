package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.advancements.critereon.LocationPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 从已加载位置读取战利品条件所需的原版事实。 */
public final class LoadedLootLocation {
    private LoadedLootLocation() {}

    /** 结构部件检查只关心成员关系，按注册 ID 固定生成谓词的身份与展示顺序。 */
    public static LocationCheck structurePieceCondition(List<Holder<Structure>> structures) {
        var ordered = structures.stream().sorted(Comparator.comparing(holder -> holder.unwrapKey().orElseThrow().location()))
                .toList();
        var predicate = new LocationPredicate(Optional.empty(), Optional.empty(), Optional.of(HolderSet.direct(ordered)),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
        return new LocationCheck(Optional.of(predicate), BlockPos.ZERO);
    }

    /** 在服务端线程读取地点条件。依赖还未加载或含方块实体 NBT 时返回 null。 */
    public static @Nullable Boolean test(ServerLevel level, Vec3 origin, LocationCheck check) {
        if (check.predicate().isEmpty()) return true;
        var predicate = check.predicate().get();
        Vec3 target = origin.add(check.offset().getX(), check.offset().getY(), check.offset().getZ());
        double x = target.x(), y = target.y(), z = target.z();
        var coordinates = new LocationPredicate(predicate.position(), Optional.empty(), Optional.empty(),
                predicate.dimension(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty());
        if (!coordinates.matches(level, x, y, z)) return false;

        boolean readsBlock = predicate.biomes().isPresent() || predicate.smokey().isPresent()
                || predicate.light().isPresent() || predicate.block().isPresent() || predicate.fluid().isPresent()
                || predicate.canSeeSky().isPresent();
        if (!readsBlock && predicate.structures().isEmpty()) return true;
        BlockPos pos = BlockPos.containing(target);
        var chunk = loaded(level, new ChunkPos(pos));
        if (chunk == null) return null;

        Boolean structure = predicate.structures().isEmpty()
                ? Boolean.TRUE : hasStructurePiece(level, chunk, pos, predicate.structures().get());
        if (Boolean.FALSE.equals(structure) || !readsBlock) return structure;
        if (predicate.block().isPresent() && predicate.block().get().nbt().isPresent()) return null;
        var block = new LocationPredicate(Optional.empty(), predicate.biomes(), Optional.empty(), Optional.empty(),
                predicate.smokey(), predicate.light(), predicate.block(), predicate.fluid(), predicate.canSeeSky());
        return block.matches(level, x, y, z) ? structure : Boolean.FALSE;
    }

    private static @Nullable Boolean hasStructurePiece(ServerLevel level, LevelChunk local, BlockPos pos,
                                                        HolderSet<Structure> structures) {
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        boolean missingStartChunk = false;
        for (var entry : local.getAllReferences().entrySet()) {
            var type = entry.getKey();
            var holder = registry.getHolder(registry.getId(type));
            if (holder.isEmpty() || !structures.contains(holder.get())) continue;
            for (long reference : entry.getValue()) {
                var startChunk = loaded(level, new ChunkPos(reference));
                if (startChunk == null) {
                    missingStartChunk = true;
                    continue;
                }
                var start = startChunk.getStartForStructure(type);
                if (start != null && start.isValid() && level.structureManager().structureHasPieceAt(pos, start)) {
                    return true;
                }
            }
        }
        return missingStartChunk ? null : Boolean.FALSE;
    }

    private static @Nullable LevelChunk loaded(ServerLevel level, ChunkPos pos) {
        return level.getChunkSource().getChunkNow(pos.x, pos.z);
    }
}
