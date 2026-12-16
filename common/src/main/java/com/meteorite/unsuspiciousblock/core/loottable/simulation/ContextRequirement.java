package com.meteorite.unsuspiciousblock.core.loottable.simulation;

/** 修改器对宿主战利品上下文的领域前提。 */
public sealed interface ContextRequirement {
    /** 原点必须可供位置条件使用。 */
    record RequiresOrigin() implements ContextRequirement {}
    /** 指定参数绑定了实体，鱼钩等非玩家角色同样满足。 */
    record RequiresEntity(EntityRole role) implements ContextRequirement {}

    /** 独立判定存在性的实体参数。 */
    enum EntityRole { THIS_ENTITY, ATTACKING_ENTITY }

    /** 指定角色必须解析为玩家。 */
    record RequiresPlayer(PlayerRole role) implements ContextRequirement {}
    /** 方块状态必须存在。 */
    record RequiresBlockState() implements ContextRequirement {}
    /** 工具参数必须存在。 */
    record RequiresTool() implements ContextRequirement {}
    /** 指定玩家须满足装备条件，作为独立的场景事实。 */
    record RequiresEquipment(EquipmentRequirement equipment) implements ContextRequirement {}

    /** 按修改器读取实体的顺序定义玩家角色。 */
    enum PlayerRole { THIS_ENTITY, ATTACKING_ENTITY, THIS_THEN_ATTACKING }
}
