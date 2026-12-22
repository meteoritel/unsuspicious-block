package com.meteorite.unsuspiciousblock.core.particle;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;

import java.util.function.Supplier;

/** 双端共用的粒子类型清单，粒子工厂由客户端单独绑定。 */
public final class ModParticles {
    public static Supplier<ParticleType<PurrmintBubbleOptions>> PURRMINT_BUBBLE;
    public static final SimpleParticleType PURRMINT_LEAF = new SimpleParticleType(false) {};
    public static final SimpleParticleType PURRMINT_SLEEP = new SimpleParticleType(false) {};

    private ModParticles() {
    }

    /** 保留粒子参数类型与注册结果的对应关系，兼容平台延迟注册。 */
    @FunctionalInterface
    public interface ParticleRegistrar {
        /** 注册表就绪后才能求值返回的类型引用。 */
        <T extends ParticleOptions> Supplier<ParticleType<T>> register(String name, Supplier<ParticleType<T>> factory);
    }

    /** 按平台的注册时机创建粒子类型并保存引用。 */
    public static void register(ParticleRegistrar registrar) {
        PURRMINT_BUBBLE = registrar.register("purrmint_bubble", PurrmintBubbleOptions::createType);
        registrar.register("purrmint_leaf", () -> PURRMINT_LEAF);
        registrar.register("purrmint_sleep", () -> PURRMINT_SLEEP);
    }
}
