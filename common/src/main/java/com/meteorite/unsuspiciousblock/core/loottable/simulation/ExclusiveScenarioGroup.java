package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;

import java.util.List;
import java.util.Optional;

/**
 * 同一世界读取轴上的互斥等价分区。每个选项的成员对当前表的已签发条件具有相同真值。
 */
public record ExclusiveScenarioGroup(String id, Axis axis, Optional<EntityTarget> entity,
                                     boolean truncate, BlockPos offset, List<Option> options, String defaultOptionId) {
    public ExclusiveScenarioGroup {
        options = List.copyOf(options);
    }

    /** 当前组的显式成员，具体场景会在缺省时采用签发默认值。 */
    public Optional<String> selectedOptionId(SimulationInput input) {
        var selected = options.stream().map(Option::id).filter(input.enabledConditions()::contains).findFirst();
        return selected.or(() -> input.environment() == SimulationInput.Environment.CONCRETE
                ? Optional.of(defaultOptionId) : Optional.empty());
    }

    /** 供界面选择短名称格式的物理读取轴。 */
    public enum Axis { DIMENSION, BIOME, WEATHER, TIME }

    /**
     * 代表值用于显示和执行。群系与维度采用注册 ID，天气采用原版命名空间的天气状态，
     * 时间采用原版命名空间下的刻数作为路径。
     */
    public record Option(String id, ResourceLocation representative) {}
}
