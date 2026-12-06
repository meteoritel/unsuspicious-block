package com.meteorite.unsuspiciousblock.core.network.payload;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioControls;
import net.minecraft.network.FriendlyByteBuf;

/** 模拟协议的集合长度上限校验。 */
public final class SimulationInputCodec {
    private SimulationInputCodec() {}

    /** 选项 ID 同时容纳独立开关和各单选轴的一个成员。 */
    public static int conditionCount(FriendlyByteBuf buf) {
        return count(buf, ScenarioControls.MAX_SELECTIONS);
    }

    /** 读取并校验集合长度。 */
    public static int count(FriendlyByteBuf buf, int max) {
        int value = buf.readVarInt();
        if (value < 0 || value > max) throw new IllegalArgumentException("Invalid collection length");
        return value;
    }
}

