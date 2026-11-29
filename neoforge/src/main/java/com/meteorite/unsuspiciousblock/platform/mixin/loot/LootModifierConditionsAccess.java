package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读取 LootModifier 自身用来构造 AND 条件的输入。 */
@Mixin(value = LootModifier.class, remap = false)
public interface LootModifierConditionsAccess {
    /** 返回基类按顺序求值的条件。 */
    @Accessor("conditions")
    LootItemCondition[] unsuspiciousblock$conditions();
}
