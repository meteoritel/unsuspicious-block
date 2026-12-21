package com.meteorite.unsuspiciousblock.core.entity.ai.aura;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.world.aura.AuraEffect;
import com.meteorite.unsuspiciousblock.core.world.aura.BlockAuras;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.Cat;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;

import static net.minecraft.SharedConstants.TICKS_PER_SECOND;

/** 原版猫寻找可达的荆芥，在叶旁蹭脸、揣手小睡，最后交还原版行为控制。 */
public final class PurrmintCatGoal extends Goal {
    private static final String COOLDOWN_TAG = Constants.MOD_ID + ":purrmint_visit";
    private static final int SCHEMA_VERSION = 1;
    private static final int TAME_PRIORITY = 1;
    private static final int WILD_PRIORITY = 10;
    private static final UniformInt CHECK_DELAY = UniformInt.of(8 * TICKS_PER_SECOND, 16 * TICKS_PER_SECOND);
    private static final int VISIT_CHANCE = 3;
    private static final UniformInt COOLDOWN = UniformInt.of(120 * TICKS_PER_SECOND, 240 * TICKS_PER_SECOND);
    private static final int MAX_APPROACH = 12 * TICKS_PER_SECOND;
    private static final int MAX_DESTINATIONS = 24;
    private static final double FINAL_STEP_DISTANCE = 0.85;
    private static final double ARRIVAL_DISTANCE = 0.16;
    private static final double REST_DISTANCE = 0.42;
    private static final float CHEEK_ANGLE = 18.0F;
    private static final UniformInt BREATHS = UniformInt.of(5, 10);
    private static final UniformInt GESTURE_INTERVAL = UniformInt.of(2, 3);

    private final ServerLevel level;
    private final Cat cat;
    private final PurrmintPose.Access animation;
    private long nextCheck;
    private long cooldownUntil;
    private long approachDeadline;
    private Path path;
    private BlockPos plant;
    private Vec3 destination;
    private int sniffs;
    private int breaths;
    private int untilGesture;

    /** 每只猫复用同一个 Goal，驯服时保留其冷却。 */
    public PurrmintCatGoal(ServerLevel level, Cat cat) {
        this.level = level;
        this.cat = cat;
        animation = PurrmintPose.of(cat);
        nextCheck = level.getGameTime() + CHECK_DELAY.sample(cat.getRandom());
        setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
    }

    /** 野猫优先响应食物、躲避和捕猎，驯服猫只在接到坐下指令时短暂让出坐姿。 */
    public int priority() {
        return cat.isTame() ? TAME_PRIORITY : WILD_PRIORITY;
    }

    /** 只保存尚未到期的冷却。途中卸载的猫重新交给原版 AI，避免恢复已失效的目标。 */
    public void saveCooldown(CompoundTag tag) {
        long now = level.getGameTime();
        long until = animation.unsuspiciousblock$pose() == PurrmintPose.IDLE
                ? cooldownUntil : now + COOLDOWN.getMinValue();
        if (until > now) {
            var visit = new CompoundTag();
            visit.putInt("schema_version", SCHEMA_VERSION);
            visit.putLong("cooldown_until", until);
            tag.put(COOLDOWN_TAG, visit);
        }
    }

    /** 用世界时间恢复下次来访期限，区块卸载期间的时间也计入冷却。 */
    public void loadCooldown(CompoundTag tag) {
        if (!tag.contains(COOLDOWN_TAG)) {
            return;
        }
        CompoundTag visit = tag.getCompound(COOLDOWN_TAG);
        if (visit.getInt("schema_version") != SCHEMA_VERSION) {
            throw new IllegalArgumentException("无法读取荆芥来访冷却版本 " + visit.getInt("schema_version"));
        }
        cooldownUntil = visit.getLong("cooldown_until");
    }

    @Override
    public boolean canUse() {
        long now = level.getGameTime();
        if (now < nextCheck || now < cooldownUntil) {
            return false;
        }
        nextCheck = now + CHECK_DELAY.sample(cat.getRandom());
        if (isBusy() || !cat.onGround() || cat.isLying()
                || !BlockAuras.hasEffect(level, cat.blockPosition(), AuraEffect.CAT_ATTRACTION)
                || cat.getRandom().nextInt(VISIT_CHANCE) != 0) {
            return false;
        }
        return findRestingSpot();
    }

    private boolean isBusy() {
        return (cat.isTame() && !cat.isOrderedToSit())
                || cat.getTarget() != null || cat.hurtTime > 0 || cat.isOnFire()
                || cat.isInWaterOrBubble() || cat.isInLava() || cat.isInLove()
                || cat.isPassenger() || cat.isLeashed();
    }

    private boolean findRestingSpot() {
        Map<BlockPos, BlockPos> spots = new LinkedHashMap<>();
        for (BlockPos source : BlockAuras.sourcesAt(level, cat.blockPosition(), AuraEffect.CAT_ATTRACTION)) {
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos spot = source.relative(side);
                if (!spots.containsKey(spot) && canRestAt(spot)) {
                    spots.put(spot, source);
                }
            }
            if (spots.size() >= MAX_DESTINATIONS) {
                break;
            }
        }

        // 一次多终点寻路即可绕开隔墙的植株，也能从花盆旁边选落脚点。
        path = cat.getNavigation().createPath(spots.keySet(), 0);
        if (path == null || !path.canReach()) {
            return false;
        }
        BlockPos spot = path.getTarget();
        plant = spots.get(spot);
        destination = Vec3.atBottomCenterOf(spot);
        if (cat.isBaby()) {
            destination = destination.lerp(Vec3.atBottomCenterOf(plant), 0.28);
        }
        return true;
    }

    private boolean canRestAt(BlockPos spot) {
        int chunkX = SectionPos.blockToSectionCoord(spot.getX());
        int chunkZ = SectionPos.blockToSectionCoord(spot.getZ());
        if (!level.getChunkSource().hasChunk(chunkX, chunkZ) || !cat.isWithinRestriction(spot)
                || BlockAuras.hasSource(level, spot)) {
            return false;
        }
        var state = level.getBlockState(spot);
        return state.isPathfindable(PathComputationType.LAND) && state.getFluidState().isEmpty()
                && WalkNodeEvaluator.getFloorLevel(level, spot) >= spot.getY() - ARRIVAL_DISTANCE
                && level.getEntitiesOfClass(Cat.class, new AABB(spot), other -> other != cat).isEmpty();
    }

    @Override
    public void start() {
        approachDeadline = level.getGameTime() + MAX_APPROACH;
        cat.setInSittingPose(false);
        cat.getNavigation().moveTo(path, Cat.WALK_SPEED_MOD);
    }

    @Override
    public boolean canContinueToUse() {
        if (isBusy() || !BlockAuras.hasSource(level, plant)) {
            return false;
        }
        PurrmintPose pose = animation.unsuspiciousblock$pose();
        if (pose == PurrmintPose.IDLE) {
            return level.getGameTime() < approachDeadline;
        }
        return cat.onGround() && cat.position().closerThan(destination, REST_DISTANCE)
                && (pose != PurrmintPose.LOAF_EXIT || elapsed() < pose.ticks());
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void tick() {
        PurrmintPose pose = animation.unsuspiciousblock$pose();
        if (pose == PurrmintPose.IDLE) {
            approach();
            return;
        }
        facePlant();
        if (elapsed() >= pose.ticks()) {
            advance(pose);
        }
        animation.unsuspiciousblock$pose().playCues(level, cat, elapsed());
    }

    private void approach() {
        if (!cat.getNavigation().isDone()) {
            return;
        }
        if (!cat.position().closerThan(destination, ARRIVAL_DISTANCE)) {
            if (cat.position().closerThan(destination, FINAL_STEP_DISTANCE)) {
                cat.getMoveControl().setWantedPosition(destination.x, destination.y, destination.z, Cat.WALK_SPEED_MOD);
            } else {
                approachDeadline = level.getGameTime();
            }
            return;
        }
        if (!cat.onGround() || !canRestAt(path.getTarget())) {
            approachDeadline = level.getGameTime();
            return;
        }
        facePlant();
        sniffs = cat.getRandom().nextIntBetweenInclusive(1, 2);
        breaths = BREATHS.sample(cat.getRandom());
        untilGesture = GESTURE_INTERVAL.sample(cat.getRandom());
        animation.unsuspiciousblock$play(PurrmintPose.SCENT_ENTER);
    }

    private void facePlant() {
        double dx = plant.getX() + 0.5 - cat.getX();
        double dz = plant.getZ() + 0.5 - cat.getZ();
        float yaw = (float) (Mth.atan2(-dx, dz) * Mth.RAD_TO_DEG) - CHEEK_ANGLE;
        cat.setYRot(Mth.approachDegrees(cat.getYRot(), yaw, 30.0F));
        cat.setYHeadRot(cat.getYRot());
        cat.setYBodyRot(cat.getYRot());
    }

    private int elapsed() {
        return (int) (level.getGameTime() - animation.unsuspiciousblock$poseStart());
    }

    private void advance(PurrmintPose pose) {
        switch (pose) {
            case SCENT_ENTER -> animation.unsuspiciousblock$play(PurrmintPose.SCENT_LOOP);
            case SCENT_LOOP -> {
                sniffs--;
                animation.unsuspiciousblock$play(sniffs > 0 ? PurrmintPose.SCENT_LOOP : PurrmintPose.SCENT_TO_LOAF);
            }
            case SCENT_TO_LOAF -> animation.unsuspiciousblock$play(PurrmintPose.LOAF_LOOP);
            case LOAF_LOOP, LOAF_NOD, LOAF_EAR -> nextBreath();
            case LOAF_EXIT, IDLE -> { }
        }
    }

    private void nextBreath() {
        breaths--;
        if (breaths == 0) {
            animation.unsuspiciousblock$play(PurrmintPose.LOAF_EXIT);
            return;
        }
        untilGesture--;
        if (untilGesture == 0) {
            untilGesture = GESTURE_INTERVAL.sample(cat.getRandom());
            animation.unsuspiciousblock$play(cat.getRandom().nextBoolean() ? PurrmintPose.LOAF_NOD : PurrmintPose.LOAF_EAR);
        } else {
            animation.unsuspiciousblock$play(PurrmintPose.LOAF_LOOP);
        }
    }

    @Override
    public void stop() {
        cat.getNavigation().stop();
        if (animation.unsuspiciousblock$pose() != PurrmintPose.IDLE) {
            animation.unsuspiciousblock$play(PurrmintPose.IDLE);
            cooldownUntil = level.getGameTime() + COOLDOWN.sample(cat.getRandom());
        }
        path = null;
    }
}
