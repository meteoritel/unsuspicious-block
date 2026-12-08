package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootTracking;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 仅包装 NeoForge 调度器的接口调用，覆盖直接实现与基类子类。 */
@Mixin(value = CommonHooks.class, remap = false)
public abstract class CommonHooksLootModifierTrackingMixin {
    @WrapOperation(
            method = "modifyLoot(Lnet/minecraft/resources/ResourceLocation;Lit/unimi/dsi/fastutil/objects/ObjectArrayList;Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/neoforged/neoforge/common/loot/IGlobalLootModifier;apply(Lit/unimi/dsi/fastutil/objects/ObjectArrayList;Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;"),
            remap = false)
    private static ObjectArrayList<ItemStack> unsuspiciousblock$observeApply(
            IGlobalLootModifier modifier, ObjectArrayList<ItemStack> loot, LootContext context,
            Operation<ObjectArrayList<ItemStack>> original) {
        return NeoForgeLootTracking.apply(modifier, loot, context, original);
    }
}
