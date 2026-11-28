package com.meteorite.unsuspiciousblock.core.entity.ai.aura;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 幻翼的光环选点和短期受阻状态，原版 Goal 仍负责攻击阶段。 */
public final class AuraFlight {
    private static final int RETRY_TICKS = 10;
    private static final double[] SEARCH_DISTANCES = {3.0, 8.0};
    private static final double[] SEARCH_HEIGHTS = {0.0, 2.0, -2.0};
    private static final int SEARCH_DIRECTIONS = 8;
    private static final double COLLISION_CHUNK_MARGIN = 1.0;
    private static final double CONTROL_HORIZONTAL_EPSILON = 1.0E-5;
    private static final double CONTROL_VERTICAL_FACTOR = 0.7;
    private static final double ORBIT_ARRIVAL_RADIUS_SQUARED = 4.0;
    private static final int KEEP_X = 1;
    private static final int KEEP_Y = 2;
    private static final int KEEP_Z = 4;
    private static final int KEEP_ALL_AXES = KEEP_X | KEEP_Y | KEEP_Z;

    private long nextSearchTick;
    private boolean waitingForCircleTarget;
    private @Nullable LivingEntity sweepTarget;
    private long lastBlockedTick = Long.MIN_VALUE;
    private int blockedTicks;

    /** 连接原版幻翼实体、飞行控制器和两个 Goal 共享的瞬态状态。 */
    public interface Access {
        /** 返回幻翼自身持有的光环飞行状态。 */
        AuraFlight unsuspiciousblock$auraFlight();

        /** 返回当前飞行点，供选点失败时复用仍可执行的路线。 */
        Vec3 unsuspiciousblock$moveTargetPoint();
    }

    /** 返回幻翼的光环接入，仅在其主动移动受光环影响时启用。 */
    public static @Nullable AuraFlight active(Phantom phantom) {
        return AuraRepulsion.isActive(phantom) && !phantom.isNoAi() ? ((Access) phantom).unsuspiciousblock$auraFlight() : null;
    }

    /** 保留合法原版盘旋点，失败时尝试附近可执行的航向。 */
    public Vec3 selectCircleTarget(Phantom phantom, Vec3 requested) {
        if (allowsTarget(phantom, requested)) {
            waitingForCircleTarget = false;
            return requested;
        }

        long tick = phantom.level().getGameTime();
        Vec3 origin = phantom.position();
        Vec3 previous = ((Access) phantom).unsuspiciousblock$moveTargetPoint();
        Vec3 previousStep = previous.subtract(origin);
        if (!recentlyBlocked(tick) && previousStep.lengthSqr() >= ORBIT_ARRIVAL_RADIUS_SQUARED
                && canSteer(previousStep) && allowsTarget(phantom, previous) && hasClearFlight(phantom, previousStep)) {
            waitingForCircleTarget = false;
            return previous;
        }

        if (tick >= nextSearchTick) {
            nextSearchTick = tick + RETRY_TICKS;
            Vec3 alternative = findCircleTarget(phantom, origin, requested.subtract(origin));
            if (alternative != null) {
                waitingForCircleTarget = false;
                return alternative;
            }
        }
        waitingForCircleTarget = true;
        return origin;
    }

    /** 通过原版盘旋 Goal 重选因光环失效或无法接近的盘旋点。 */
    public boolean needsCircleSelection(Phantom phantom) {
        long tick = phantom.level().getGameTime();
        return tick >= nextSearchTick && (waitingForCircleTarget || recentlyBlocked(tick));
    }

    /** 以原版主动贡献的合法分量尝试推进，携带速度始终参与判断。 */
    public Vec3 selectVelocity(Phantom phantom, Vec3 carried, Vec3 proposed) {
        Vec3 origin = phantom.position();
        if (proposed.equals(carried) || !AuraRepulsion.blocksMovement(phantom, origin.add(proposed))) {
            blockedTicks = 0;
            return proposed;
        }

        Vec3 delta = proposed.subtract(carried);
        Vec3 selected = carried;
        double best = 0.0;
        for (int axes = 1; axes < KEEP_ALL_AXES; axes++) {
            Vec3 contribution = new Vec3((axes & KEEP_X) == 0 ? 0.0 : delta.x,
                    (axes & KEEP_Y) == 0 ? 0.0 : delta.y, (axes & KEEP_Z) == 0 ? 0.0 : delta.z);
            double score = contribution.lengthSqr();
            if (score <= best) {
                continue;
            }
            Vec3 candidate = carried.add(contribution);
            if (!AuraRepulsion.blocksMovement(phantom, origin.add(candidate)) && hasClearFlight(phantom, candidate)) {
                selected = candidate;
                best = score;
            }
        }

        if (selected != carried) {
            blockedTicks = 0;
        } else {
            long tick = phantom.level().getGameTime();
            if (lastBlockedTick != tick || blockedTicks == 0) {
                blockedTicks = lastBlockedTick == tick - 1 ? blockedTicks + 1 : 1;
                lastBlockedTick = tick;
            }
        }
        return selected;
    }

    /** 俯冲更换目标或停止时重置该次推进的受阻记录。 */
    public void trackSweep(@Nullable LivingEntity target) {
        if (sweepTarget != target) {
            sweepTarget = target;
            blockedTicks = 0;
        }
    }

    /** 持续原地受阻且直接路线仍入区时，由俯冲 Goal 返回盘旋。 */
    public boolean hasBlockedSweep(Phantom phantom) {
        return sweepTarget != null && blockedTicks >= RETRY_TICKS && recentlyBlocked(phantom.level().getGameTime())
                && AuraRepulsion.blocksMovement(phantom, new Vec3(sweepTarget.getX(), sweepTarget.getY(0.5), sweepTarget.getZ()));
    }

    private boolean recentlyBlocked(long tick) {
        return blockedTicks > 0 && lastBlockedTick >= tick - 1;
    }

    private static @Nullable Vec3 findCircleTarget(Phantom phantom, Vec3 origin, Vec3 desired) {
        for (double distance : SEARCH_DISTANCES) {
            Vec3 selected = null;
            double best = Double.NEGATIVE_INFINITY;
            for (int direction = 0; direction < SEARCH_DIRECTIONS; direction++) {
                double angle = direction * (Math.TAU / SEARCH_DIRECTIONS);
                double x = distance * Math.cos(angle);
                double z = distance * Math.sin(angle);
                for (double height : SEARCH_HEIGHTS) {
                    Vec3 step = new Vec3(x, height, z);
                    double score = step.dot(desired) / step.length();
                    if (score <= best) {
                        continue;
                    }
                    Vec3 target = origin.add(step);
                    if (allowsTarget(phantom, target) && hasClearFlight(phantom, step)) {
                        selected = target;
                        best = score;
                    }
                }
            }
            if (selected != null) {
                return selected;
            }
        }
        return null;
    }

    private static boolean allowsTarget(Phantom phantom, Vec3 target) {
        return AuraRepulsion.canMoveTo(phantom, BlockPos.containing(target)) && !AuraRepulsion.blocksMovement(phantom, target);
    }

    private static boolean canSteer(Vec3 step) {
        // 原版会从水平距离扣除高度差的一部分，避免重用控制器难以执行的陡折点。
        return step.horizontalDistance() > CONTROL_HORIZONTAL_EPSILON + Math.abs(step.y) * CONTROL_VERTICAL_FACTOR;
    }

    private static boolean hasClearFlight(Phantom phantom, Vec3 step) {
        AABB box = phantom.getBoundingBox();
        AABB queried = box.expandTowards(step).inflate(COLLISION_CHUNK_MARGIN);
        int minX = SectionPos.blockToSectionCoord(Mth.floor(queried.minX));
        int maxX = SectionPos.blockToSectionCoord(Mth.floor(queried.maxX));
        int minZ = SectionPos.blockToSectionCoord(Mth.floor(queried.minZ));
        int maxZ = SectionPos.blockToSectionCoord(Mth.floor(queried.maxZ));
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (!phantom.level().getChunkSource().hasChunk(x, z)) {
                    return false;
                }
            }
        }
        return Entity.collideBoundingBox(phantom, step, box, phantom.level(), List.of()).equals(step);
    }
}
