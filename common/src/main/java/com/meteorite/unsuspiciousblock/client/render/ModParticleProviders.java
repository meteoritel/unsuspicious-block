package com.meteorite.unsuspiciousblock.client.render;

import com.meteorite.unsuspiciousblock.core.particle.ModParticles;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** 使用原版粒子描述文件的客户端工厂清单。 */
public final class ModParticleProviders {
    /** 平台在客户端注册阶段解析粒子类型，由粒子引擎提供随资源重载更新的精灵集。 */
    public record Entry<T extends ParticleOptions>(
            Supplier<ParticleType<T>> type, Function<SpriteSet, ParticleProvider<T>> factory) {
    }

    public static final List<Entry<?>> MANIFEST = List.of(
            new Entry<>(() -> ModParticles.PURRMINT_BUBBLE.get(), PurrmintBubble::provider),
            new Entry<>(() -> ModParticles.PURRMINT_LEAF, PurrmintMote::provider),
            new Entry<>(() -> ModParticles.PURRMINT_SLEEP, PurrmintMote::provider)
    );

    private ModParticleProviders() {
    }
}
