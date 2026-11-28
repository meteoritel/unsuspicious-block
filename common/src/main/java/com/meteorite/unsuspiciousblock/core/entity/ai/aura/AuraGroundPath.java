package com.meteorite.unsuspiciousblock.core.entity.ai.aura;

import com.meteorite.unsuspiciousblock.core.world.aura.BlockAuras;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.Vec3;

/** 按原版路点的脚部坐标过滤地面 A* 候选，使搜索结果可由导航执行。 */
public final class AuraGroundPath {
    private AuraGroundPath() {
    }

    /** 在原版候选数组中原地保留可通行边，返回有效前缀长度。 */
    public static int filterNeighbors(Mob mob, BlockGetter terrain, Node origin, boolean firstEdge,
                                      Node[] neighbors, int count) {
        double offset = (int) (mob.getBbWidth() + 1.0F) * 0.5;
        Vec3 originWaypoint = waypoint(terrain, origin.x + offset, origin.y, origin.z + offset);
        Vec3 from = firstEdge ? mob.position() : originWaypoint;
        Level level = mob.level();
        int accepted = 0;
        for (int index = 0; index < count; index++) {
            Node next = neighbors[index];
            Vec3 to = waypoint(terrain, next.x + offset, next.y, next.z + offset);
            if (BlockAuras.blocksEntry(level, from, to)) {
                continue;
            }
            if (origin.x != next.x && origin.z != next.z
                    && crossesCoveredCorner(level, terrain, originWaypoint, origin.y, to)) {
                continue;
            }
            neighbors[accepted++] = next;
        }
        return accepted;
    }

    private static boolean crossesCoveredCorner(Level level, BlockGetter terrain, Vec3 from, int y, Vec3 to) {
        // 贴角的斜边要给实际脚位与转向留出空间，两个正交过渡均须符合区域规则。
        Vec3 xFirst = waypoint(terrain, to.x, y, from.z);
        Vec3 zFirst = waypoint(terrain, from.x, y, to.z);
        return BlockAuras.blocksEntry(level, from, xFirst) || BlockAuras.blocksEntry(level, xFirst, to)
                || BlockAuras.blocksEntry(level, from, zFirst) || BlockAuras.blocksEntry(level, zFirst, to);
    }

    private static Vec3 waypoint(BlockGetter terrain, double x, int y, double z) {
        // 与 Path 的宽度偏移及 PathNavigation#getGroundY 使用的高度约定一致。
        BlockPos pos = BlockPos.containing(x, y, z);
        double ground = terrain.getBlockState(pos.below()).isAir() ? y : WalkNodeEvaluator.getFloorLevel(terrain, pos);
        return new Vec3(x, ground, z);
    }
}
