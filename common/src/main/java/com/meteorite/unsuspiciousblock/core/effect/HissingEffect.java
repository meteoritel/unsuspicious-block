package com.meteorite.unsuspiciousblock.core.effect;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/** 哈气：敌对生物靠近时，消耗效果并向外抛开范围内的敌对生物。 */
final class HissingEffect extends MobEffect {
    private static final int COLOR = 0xFFAD43;
    private static final double TRIGGER_RADIUS = 3.0;
    private static final double BURST_RADIUS = 6.0;
    private static final double HORIZONTAL_SPEED = 1.0;
    private static final double UPWARD_SPEED = 0.56;
    private static final int WAVE_PARTICLES = 24;
    private static final double WAVE_SPEED = 0.32;

    HissingEffect() {
        super(MobEffectCategory.BENEFICIAL, COLOR);
    }

    @Override
    public boolean shouldApplyEffectTickThisTick(int duration, int amplifier) {
        return true;
    }

    /** 返回 false 由原版在本次效果更新中移除哈气。 */
    @Override
    public boolean applyEffectTick(LivingEntity entity, int amplifier) {
        if (!(entity instanceof ServerPlayer player) || !player.isAlive()) {
            return true;
        }

        ServerLevel level = player.serverLevel();
        var targets = level.getEntitiesOfClass(LivingEntity.class, player.getBoundingBox().inflate(BURST_RADIUS),
                target -> isHostileTo(player, target) && player.distanceToSqr(target) <= BURST_RADIUS * BURST_RADIUS);
        if (targets.stream().noneMatch(target -> player.distanceToSqr(target) <= TRIGGER_RADIUS * TRIGGER_RADIUS)) {
            return true;
        }

        for (var target : targets) {
            launch(player, target);
        }
        playBurst(level, player.position());
        return false;
    }

    private static boolean isHostileTo(ServerPlayer player, LivingEntity target) {
        return target.isAlive() && !(target instanceof Player)
                && (target instanceof Enemy || target.getType().getCategory() == MobCategory.MONSTER)
                && !target.isAlliedTo(player);
    }

    private static void launch(ServerPlayer player, LivingEntity target) {
        var direction = new Vec3(target.getX() - player.getX(), 0.0, target.getZ() - player.getZ()).normalize();
        if (direction.equals(Vec3.ZERO)) {
            direction = Vec3.directionFromRotation(0.0F, player.getYRot());
        }

        // 起飞首刻按空中阻力计算，避免脚下方块的摩擦系数改变射程。
        target.setOnGround(false);
        target.setDeltaMovement(direction.x * HORIZONTAL_SPEED, UPWARD_SPEED, direction.z * HORIZONTAL_SPEED);
        target.hurtMarked = true;
    }

    private static void playBurst(ServerLevel level, Vec3 origin) {
        level.playSound(null, origin.x, origin.y, origin.z, SoundEvents.CAT_HISS, SoundSource.PLAYERS, 1.5F, 0.9F);
        level.sendParticles(ParticleTypes.GUST, origin.x, origin.y + 0.5, origin.z, 1, 0.0, 0.0, 0.0, 0.0);
        for (int i = 0; i < WAVE_PARTICLES; i++) {
            double angle = Math.TAU * i / WAVE_PARTICLES;
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            // 数量为零时原版把偏移量作为单粒子的速度方向，形成向外扩张的环。
            level.sendParticles(ParticleTypes.CLOUD, origin.x + dx * TRIGGER_RADIUS, origin.y + 0.25,
                    origin.z + dz * TRIGGER_RADIUS, 0, dx, 0.1, dz, WAVE_SPEED);
        }
    }
}
