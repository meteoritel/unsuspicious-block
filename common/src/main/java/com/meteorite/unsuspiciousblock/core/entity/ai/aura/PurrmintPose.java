package com.meteorite.unsuspiciousblock.core.entity.ai.aura;

import com.meteorite.unsuspiciousblock.core.sound.ModSounds;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.animal.Cat;

/** 一段完整的荆芥动作。时长以游戏刻计，供服务端切换动作和客户端采样。 */
public enum PurrmintPose {
    IDLE(0),
    SCENT_ENTER(14),
    SCENT_LOOP(56),
    SCENT_TO_LOAF(24),
    LOAF_LOOP(68),
    LOAF_NOD(68),
    LOAF_EAR(68),
    LOAF_EXIT(20);

    /** 点头最低处的气泡破裂时刻。 */
    public static final int BUBBLE_POP_TICK = 40;
    private static final int SNIFF_TICK = 2;
    private static final int NUZZLE_TICK = 28;
    private static final int PURR_TICK = 15;
    private static final int WAKE_TICK = 6;
    private final int ticks;

    PurrmintPose(int ticks) {
        this.ticks = ticks;
    }

    /** 当前片段从首帧到尾帧的游戏刻数。 */
    public int ticks() {
        return ticks;
    }

    void playCues(ServerLevel level, Cat cat, int tick) {
        switch (this) {
            case SCENT_LOOP -> {
                if (tick == SNIFF_TICK) {
                    cat.playSound(ModSounds.CAT_SNIFF.value(), 0.18F, 1.0F);
                } else if (tick == NUZZLE_TICK) {
                    cat.playSound(ModSounds.CAT_NUZZLE.value(), 0.24F, 1.0F);
                    if (cat.getRandom().nextBoolean()) {
                        level.sendParticles(ParticleTypes.HEART, cat.getX(), cat.getY() + cat.getBbHeight(),
                                cat.getZ(), 1, 0.08, 0.03, 0.08, 0.0);
                    }
                }
            }
            case SCENT_TO_LOAF, LOAF_LOOP, LOAF_EAR -> {
                if (tick == PURR_TICK && (this == SCENT_TO_LOAF || cat.getRandom().nextBoolean())) {
                    cat.playSound(SoundEvents.CAT_PURR, 0.32F, 0.9F + cat.getRandom().nextFloat() * 0.2F);
                }
            }
            case LOAF_NOD -> {
                if (tick == BUBBLE_POP_TICK) {
                    cat.playSound(ModSounds.CAT_SLEEP_BUBBLE.value(), 0.17F, 1.0F);
                }
            }
            case LOAF_EXIT -> {
                if (tick == WAKE_TICK) {
                    cat.playSound(SoundEvents.CAT_PURREOW, 0.38F, 1.08F);
                }
            }
        }
    }

    /** 获取原版猫与其模型共享的动作状态。 */
    public static Access of(Cat cat) {
        return (Access) cat;
    }

    /** 猫实体的瞬态动画数据，进入追踪范围时随原版实体数据一同下发。 */
    public interface Access {
        /** 开始一段动作，重复同一片段时也重置起点。 */
        void unsuspiciousblock$play(PurrmintPose pose);

        /** 当前播放的动作。 */
        PurrmintPose unsuspiciousblock$pose();

        /** 片段起始的世界游戏时间。 */
        long unsuspiciousblock$poseStart();
    }
}
