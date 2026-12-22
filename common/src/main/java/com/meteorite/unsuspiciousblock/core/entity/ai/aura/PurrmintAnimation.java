package com.meteorite.unsuspiciousblock.core.entity.ai.aura;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

/** 同步给追踪者的瞬态动作，同一片段连播时由世界游戏时间区分两次起点。 */
public record PurrmintAnimation(PurrmintPose pose, long startedAt) {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "purrmint_animation");
    public static final PurrmintAnimation IDLE = new PurrmintAnimation(PurrmintPose.IDLE, 0L);
    public static final StreamCodec<FriendlyByteBuf, PurrmintAnimation> STREAM_CODEC = StreamCodec.of(
            (buf, animation) -> {
                buf.writeEnum(animation.pose());
                buf.writeVarLong(animation.startedAt());
            },
            buf -> new PurrmintAnimation(buf.readEnum(PurrmintPose.class), buf.readVarLong())
    );
}
