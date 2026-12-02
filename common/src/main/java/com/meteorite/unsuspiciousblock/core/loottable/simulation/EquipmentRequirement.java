package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/** 假设为真所需的装备与实际玩家角色。 */
public record EquipmentRequirement(String provider, ResourceLocation item, Role role) {
    /** 功能饰品槽的提供者标识。 */
    public static final String CURIOS = "curios";
    private static final String PROVIDER = "equipment_provider";
    private static final String ITEM = "necessary_equipped_item";
    private static final String ROLE = "equipment_player";

    /** 条件实际读取的玩家角色及实体回退顺序。 */
    public enum Role { THIS_ENTITY, ATTACKING_ENTITY, THIS_THEN_ATTACKING }

    /** 将已绑定的必要条件保存在同一场景叶子。 */
    public LootConditionInfo attach(LootConditionInfo condition) {
        return condition.withMetadata(PROVIDER, provider).withMetadata(ITEM, item.toString())
                .withMetadata(ROLE, role.name());
    }

    /** 普通场景前提没有装备元数据。 */
    public static @Nullable EquipmentRequirement from(LootConditionInfo condition) {
        var metadata = condition.metadata();
        String item = metadata.get(ITEM);
        return item == null ? null : new EquipmentRequirement(metadata.get(PROVIDER), ResourceLocation.parse(item),
                Role.valueOf(metadata.get(ROLE)));
    }
}
