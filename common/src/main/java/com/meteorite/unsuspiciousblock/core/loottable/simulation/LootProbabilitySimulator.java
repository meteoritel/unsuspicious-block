package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

/**
 * 战利品概率模拟引擎 —— 对**单个模拟输入**执行模拟抽取，
 * 统计各条目在单次抽取中至少出现一次的比例，产出原始测量值。
 * <p>
 * 抽样次数不再是这里的全局常量：它随 {@link SimulationInput} 一起进来（决策 38/39），
 * 因此同一个参数组合可以有不同的精度，且两种精度共用同一份缓存结构。
 * <p>
 * 调用端使用当前的已加载规则捕获场景，求值只读取捕获结果。
 */
public final class LootProbabilitySimulator {
    private LootProbabilitySimulator() {
    }

    /**
     * 对单个输入执行完整模拟——仅供同步回退与命令路径使用；正常路径走 worker 分片。
     * <p>
     * 调用方在服务器主线程捕获场景，并通过与后台相同的求值入口执行。
     */
    public static SimResult simulateOne(ResourceLocation tableId, TableDefinition rawTable,
                                        ServerLevel level, SimulationInput input,
                                        SimulationScenario scenario) {
        LootProbabilitySimulationJob job = new LootProbabilitySimulationJob(tableId, rawTable, level, scenario, input);
        job.advance(Runnable::run);
        return job.result();
    }

    /**
     * 模拟结果：只有 {@code successful} 为真时才允许写入缓存。
     * <p>
     * 失败结果**保留输入**（而不是退回原始表定义）：worker 需要按
     * {@code (表, 输入)} 记录失败原因，也要能在 UI 上把这一条标成
     * {@code Unknown(SIMULATION_FAILED)} 而不是整表未知。
     */
    public record SimResult(ResourceLocation tableId, SimulationInput input,
                            SimulationMeasurement measurement, boolean successful) {
        static SimResult failure(ResourceLocation tableId, SimulationInput input) {
            return new SimResult(tableId, input, SimulationMeasurement.empty(), false);
        }
    }
}
