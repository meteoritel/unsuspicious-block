package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifierManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** 读取实际启用的修改器实例及其运行顺序。 */
@Mixin(value = LootModifierManager.class, remap = false)
public interface ActiveLootModifierAccess {
    /** 返回 NeoForge 本代的有序映射。 */
    @Accessor("registeredLootModifiers")
    Map<ResourceLocation, IGlobalLootModifier> unsuspiciousblock$rules();
}
