package com.meteorite.unsuspiciousblock.core.particle;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.NotNull;

/** 睡泡按实体 ID 绑定点头的猫，避免附近多只猫同时打盹时跟错目标。 */
public record PurrmintBubbleOptions(int catId) implements ParticleOptions {
    private static final MapCodec<PurrmintBubbleOptions> CODEC = Codec.INT.fieldOf("cat_id")
            .xmap(PurrmintBubbleOptions::new, PurrmintBubbleOptions::catId);
    private static final StreamCodec<RegistryFriendlyByteBuf, PurrmintBubbleOptions> STREAM_CODEC =
            StreamCodec.composite(ByteBufCodecs.VAR_INT, PurrmintBubbleOptions::catId, PurrmintBubbleOptions::new);

    static ParticleType<PurrmintBubbleOptions> createType() {
        return new ParticleType<>(false) {
            @Override
            public @NotNull MapCodec<PurrmintBubbleOptions> codec() {
                return CODEC;
            }

            @Override
            public @NotNull StreamCodec<RegistryFriendlyByteBuf, PurrmintBubbleOptions> streamCodec() {
                return STREAM_CODEC;
            }
        };
    }

    @Override
    public @NotNull ParticleType<PurrmintBubbleOptions> getType() {
        return ModParticles.PURRMINT_BUBBLE.get();
    }
}
