package com.meteorite.unsuspiciousblock.client.render;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import com.meteorite.unsuspiciousblock.core.particle.ModParticles;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.animal.Cat;
import org.jetbrains.annotations.NotNull;

/** 闻香时的薄荷叶与侧卧时的睡意符号从猫头旁轻轻上浮、摇摆并淡出。 */
public final class PurrmintMote extends TextureSheetParticle {
    private static final int EXHALE_TICK = 36;
    private static final int SECOND_PUFF_TICK = 49;
    private static final int RELAX_TICK = 69;
    private static final float GROW_TICKS = 5;

    private PurrmintMote(ClientLevel level, double x, double y, double z, SpriteSet sprites,
                         SimpleParticleType type) {
        super(level, x, y, z);
        boolean leaf = type == ModParticles.PURRMINT_LEAF;
        lifetime = leaf ? 18 : 27;
        quadSize = leaf ? 0.086F : 0.105F;
        yd = leaf ? 0.017 : 0.022;
        hasPhysics = false;
        pickSprite(sprites);
    }

    static ParticleProvider<SimpleParticleType> provider(SpriteSet sprites) {
        return (type, level, x, y, z, xd, yd, zd) -> new PurrmintMote(level, x, y, z, sprites, type);
    }

    /** 轻嗅时从鼻前升起叶片，侧卧呼气和收爪时在耳旁飘起睡意符号。 */
    public static void spawn(ClientLevel level, Cat cat, PurrmintPose pose, long tick) {
        switch (pose) {
            case REST_BLINK -> {
                if (tick == PurrmintPose.REST_SNIFF_TICK) {
                    emit(level, cat, ModParticles.PURRMINT_LEAF, 0.79, 0.29);
                }
            }
            case LOUNGE_LOOP, LOUNGE_STRETCH -> {
                boolean exhaling = pose == PurrmintPose.LOUNGE_LOOP && (tick == EXHALE_TICK || tick == SECOND_PUFF_TICK);
                if (exhaling || pose == PurrmintPose.LOUNGE_STRETCH && tick == RELAX_TICK) {
                    emit(level, cat, ModParticles.PURRMINT_SLEEP, 0.49, 0.35);
                }
            }
        }
    }

    private static void emit(ClientLevel level, Cat cat, SimpleParticleType type, double forward, double height) {
        double size = cat.isBaby() ? 0.65 : 1;
        float yaw = cat.yBodyRot * Mth.DEG_TO_RAD;
        level.addParticle(type, cat.getX() - Mth.sin(yaw) * forward * size, cat.getY() + height * size,
                cat.getZ() + Mth.cos(yaw) * forward * size, 0, 0, 0);
    }

    @Override
    public void tick() {
        super.tick();
        float progress = (float) age / lifetime;
        oRoll = roll;
        roll = 0.24F * Mth.sin(progress * Mth.TWO_PI);
        setAlpha(1 - progress * progress);
    }

    @Override
    public float getQuadSize(float partialTicks) {
        return quadSize * Math.min(1, (age + partialTicks) / GROW_TICKS);
    }

    @Override
    public @NotNull ParticleRenderType getRenderType() {
        return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
    }
}
