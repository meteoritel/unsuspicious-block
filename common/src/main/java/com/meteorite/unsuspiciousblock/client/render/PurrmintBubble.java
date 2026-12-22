package com.meteorite.unsuspiciousblock.client.render;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import com.meteorite.unsuspiciousblock.core.particle.PurrmintBubbleOptions;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.animal.Cat;
import org.jetbrains.annotations.NotNull;

/** 鼻尖的睡泡随点头慢慢鼓起，破裂时接原版粒子。 */
public final class PurrmintBubble extends TextureSheetParticle {
    private static final int START_TICK = 9;
    private final Cat cat;
    private final float size;

    private PurrmintBubble(ClientLevel level, Cat cat, SpriteSet sprites) {
        super(level, cat.getX(), cat.getY(), cat.getZ());
        this.cat = cat;
        size = cat.isBaby() ? 0.65F : 1.0F;
        lifetime = PurrmintPose.BUBBLE_POP_TICK - START_TICK;
        pickSprite(sprites);
        setColor(0.88F, 0.83F, 1.0F);
        setAlpha(0.85F);
        followNose();
    }

    static ParticleProvider<PurrmintBubbleOptions> provider(SpriteSet sprites) {
        return (options, level, x, y, z, xd, yd, zd) ->
                level.getEntity(options.catId()) instanceof Cat cat && canFollow(cat)
                        ? new PurrmintBubble(level, cat, sprites) : null;
    }

    /** 每次点头只在起始刻生成一次，渲染帧率与项圈层均不参与计时。 */
    public static void spawn(ClientLevel level, Cat cat) {
        if (canFollow(cat) && level.getGameTime() - PurrmintPose.of(cat).unsuspiciousblock$poseStart() == START_TICK) {
            level.addParticle(new PurrmintBubbleOptions(cat.getId()),
                    cat.getX(), cat.getY(), cat.getZ(), 0.0, 0.0, 0.0);
        }
    }

    private static boolean canFollow(Cat cat) {
        return PurrmintPose.of(cat).unsuspiciousblock$pose() == PurrmintPose.LOAF_NOD
                && cat.isAlive() && !cat.isInvisible();
    }

    @Override
    public void tick() {
        if (!canFollow(cat)) {
            remove();
            return;
        }
        xo = x;
        yo = y;
        zo = z;
        age++;
        followNose();
        if (age >= lifetime) {
            level.addParticle(ParticleTypes.BUBBLE_POP, x, y, z, 0.0, 0.025, 0.0);
            remove();
        }
    }

    private void followNose() {
        float yaw = cat.yBodyRot * Mth.DEG_TO_RAD;
        float progress = (float) age / lifetime;
        double forward = 0.65 * size;
        double height = (0.21 - 0.095 * Mth.smoothstep(progress)) * size;
        setPos(cat.getX() - Mth.sin(yaw) * forward, cat.getY() + height, cat.getZ() + Mth.cos(yaw) * forward);
    }

    @Override
    public float getQuadSize(float partialTicks) {
        float progress = (age + partialTicks) / lifetime;
        return size * (0.026F + 0.09F * progress + 0.009F * Mth.sin(progress * Mth.TWO_PI));
    }

    @Override
    public @NotNull ParticleRenderType getRenderType() {
        return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
    }
}
