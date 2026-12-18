package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 比较子调用的真实参数，避免观察器自身污染试抽读集。 */
@Mixin(LootContext.class)
public interface LootContextAccess {
    /** 借用只读参数快照。 */
    @Accessor("params")
    LootParams unsuspiciousblock$params();
}
