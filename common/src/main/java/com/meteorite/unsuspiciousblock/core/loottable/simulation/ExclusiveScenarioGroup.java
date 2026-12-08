package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 同一世界读取轴上的互斥等价分区。每个选项的成员对当前表的已签发条件具有相同真值。
 *
 * @param id 默认上下文下该读取轴的稳定标识
 * @param axis 世界读取轴类型
 * @param entity 读取所用的实体角色
 * @param truncate 生物群系坐标是否先截断
 * @param offset 读取坐标偏移
 * @param options 等价分区选项
 * @param defaultOptionId 默认代表地点所在分区
 * @param owners 贡献分区条件的表与模组命名空间
 * @param requiresPlayer 是否仅由需玩家触发的实体读取驱动
 */
public record ExclusiveScenarioGroup(String id, Axis axis, Optional<EntityTarget> entity,
                                     boolean truncate, BlockPos offset, List<Option> options, String defaultOptionId,
                                     Set<String> owners, boolean requiresPlayer) {
    public ExclusiveScenarioGroup {
        options = List.copyOf(options);
        owners = Set.copyOf(owners);
    }

    /** 当前组的显式成员，具体场景会在缺省时采用签发默认值。 */
    public Optional<String> selectedOptionId(SimulationInput input) {
        var selected = options.stream().map(Option::id).filter(input.enabledConditions()::contains).findFirst();
        return selected.or(() -> input.environment() == SimulationInput.Environment.CONCRETE
                ? Optional.of(defaultOptionId) : Optional.empty());
    }

    /** 判断归属来源仍启用且玩家前提满足时，该组是否参与场景。 */
    public boolean active(Collection<String> disabledMods, Collection<String> enabledConditions) {
        return sourcesActive(disabledMods)
                && (!requiresPlayer || !enabledConditions.contains(ConditionOption.negativeId(LootHost.PLAYER_CONTEXT.key())));
    }

    boolean sourcesActive(Collection<String> disabledMods) {
        return !disabledMods.containsAll(owners);
    }

    /** 供界面选择短名称格式的物理读取轴。 */
    public enum Axis { DIMENSION, BIOME, WEATHER, TIME }

    /**
     * 代表值用于显示和执行。群系与维度采用注册 ID，天气采用原版命名空间的天气状态，
     * 时间采用原版命名空间下的刻数作为路径。
     */
    public record Option(String id, ResourceLocation representative) {}
}
