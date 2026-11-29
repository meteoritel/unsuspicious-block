package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;

/** 概率工作队列的输入级求值结果。 */
public final class LootProbabilitySimulator {
    private LootProbabilitySimulator() {}

    /**
     * 模拟结果：只有 {@code successful} 为真时才允许写入缓存。
     * <p>
     * 失败结果**保留输入**（而不是退回原始表定义）：worker 需要按
     * {@code (表, 输入)} 记录失败原因，也要能在 UI 上把这一条标成
     * {@code Unknown(SIMULATION_FAILED)} 而不是整表未知。
     */
    public record SimResult(ResourceLocation tableId, SimulationInput input,
                            SimulationMeasurement measurement, boolean successful, boolean complete) {
        static SimResult failure(ResourceLocation tableId, SimulationInput input) {
            return new SimResult(tableId, input, SimulationMeasurement.empty(), false, true);
        }
    }
}
