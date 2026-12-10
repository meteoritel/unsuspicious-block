package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootTrialAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 将 NeoForge 查询表标识的读取交给条件试探守卫。 */
@Mixin(LootContext.class)
public abstract class LootContextTrialQueryMixin {
    @Shadow(remap = false)
    private @Nullable ResourceLocation queriedLootTableId;

    @Redirect(method = "getQueriedLootTableId", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, ordinal = 0,
            target = "Lnet/minecraft/world/level/storage/loot/LootContext;queriedLootTableId:Lnet/minecraft/resources/ResourceLocation;"),
            remap = false)
    private @Nullable ResourceLocation unsuspiciousblock$readQuery(LootContext context) {
        LootTrialAccess.readQuery();
        return this.queriedLootTableId;
    }
}
