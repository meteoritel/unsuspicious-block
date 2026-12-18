package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 比较子调用的真实参数，避免观察器自身污染试抽读集。 */
@Mixin(LootParams.class)
public interface LootParamsAccess {
    /** 借用只读参数快照。 */
    @Accessor("params")
    Map<LootContextParam<?>, Object> unsuspiciousblock$params();
}
