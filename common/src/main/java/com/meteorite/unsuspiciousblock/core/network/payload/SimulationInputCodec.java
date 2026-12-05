package com.meteorite.unsuspiciousblock.core.network.payload;

import net.minecraft.network.FriendlyByteBuf;

/** 模拟协议的集合长度上限校验。 */
public final class SimulationInputCodec {
    private SimulationInputCodec() {}

    public static int count(FriendlyByteBuf buf, int max) {
        int value = buf.readVarInt();
        if (value < 0 || value > max) throw new IllegalArgumentException("Invalid collection length");
        return value;
    }
}

