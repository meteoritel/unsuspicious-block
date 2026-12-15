package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/** 假设为真所需的装备与实际玩家角色。 */
public record EquipmentRequirement(String provider, ResourceLocation item, Role role) {
    /** 功能饰品槽的提供者标识。 */
    public static final String CURIOS = "curios";
    public static final String TRINKETS = "trinkets";
    private static final String PROVIDER = "equipment_provider";
    private static final String ITEM = "necessary_equipped_item";
    private static final String ROLE = "equipment_player";

    /** 条件实际读取的玩家角色及实体回退顺序。 */
    public enum Role { THIS_ENTITY, ATTACKING_ENTITY, THIS_THEN_ATTACKING }

    /** 真实掉落按角色找玩家，优先角色存在时不再回退到另一人的装备。 */
    public @Nullable ServerPlayer player(LootContext context) {
        if (role != Role.ATTACKING_ENTITY && context.getParamOrNull(LootContextParams.THIS_ENTITY) instanceof ServerPlayer player) {
            return player;
        }
        if (role != Role.THIS_ENTITY && context.getParamOrNull(LootContextParams.ATTACKING_ENTITY) instanceof ServerPlayer player) {
            return player;
        }
        return null;
    }

    /** 为装备前提签发稳定的场景条件，并附上供玩家状态查询的角色。 */
    public LootConditionInfo condition(ResourceLocation modifier) {
        var component = Component.translatable(LootConditionHandlers.I18N_PREFIX + "entity_properties_equipment",
                provider, BuiltInRegistries.ITEM.get(item).getDescription());
        return attach(new LootConditionInfo(modifier, component, null)
                .withIdentity(new ConditionIdentity("equipment:" + provider + ":" + item + ":" + role, true))
                .withSemantics(new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.HYPOTHETICAL)));
    }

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
