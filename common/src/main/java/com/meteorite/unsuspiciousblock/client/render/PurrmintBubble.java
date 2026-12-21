package com.meteorite.unsuspiciousblock.client.render;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.animal.Cat;
import org.jetbrains.annotations.NotNull;

/** 鼻尖的睡泡沿用原版泡泡纹理，在空气中随点头慢慢鼓起，破裂时接原版粒子。 */
public final class PurrmintBubble extends TextureSheetParticle {
    private static final ResourceLocation BUBBLE = ResourceLocation.withDefaultNamespace("bubble");
    private static final int START_TICK = 9;
    private final Cat cat;
    private final float size;

    private PurrmintBubble(ClientLevel level, Cat cat) {
        super(level, cat.getX(), cat.getY(), cat.getZ());
        this.cat = cat;
        size = cat.isBaby() ? 0.65F : 1.0F;
        lifetime = PurrmintPose.BUBBLE_POP_TICK - START_TICK;
        var atlas = (TextureAtlas) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_PARTICLES);
        setSprite(atlas.getSprite(BUBBLE));
        setColor(0.88F, 0.83F, 1.0F);
        setAlpha(0.85F);
        followNose();
    }

    /** 每次点头只在起始刻生成一次，渲染帧率与项圈层均不参与计时。 */
    public static void spawn(ClientLevel level, Cat cat) {
        var pose = PurrmintPose.of(cat);
        if (pose.unsuspiciousblock$pose() == PurrmintPose.LOAF_NOD
                && level.getGameTime() - pose.unsuspiciousblock$poseStart() == START_TICK && !cat.isInvisible()) {
            Minecraft.getInstance().particleEngine.add(new PurrmintBubble(level, cat));
        }
    }

    @Override
    public void tick() {
        if (!cat.isAlive() || cat.isInvisible() || PurrmintPose.of(cat).unsuspiciousblock$pose() != PurrmintPose.LOAF_NOD) {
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
