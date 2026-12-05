package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootTracking;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.Consumer;

/** 接入 NeoForge 的修饰器执行边界及其直接原始抽取。 */
@Mixin(LootTable.class)
public abstract class LootTableModifierTrackingMixin {
    @Shadow(remap = false)
    public abstract ResourceLocation getLootTableId();

    @WrapOperation(
            method = "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/neoforged/neoforge/common/CommonHooks;modifyLoot(Lnet/minecraft/resources/ResourceLocation;Lit/unimi/dsi/fastutil/objects/ObjectArrayList;Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;")
    )
    private ObjectArrayList<ItemStack> unsuspiciousblock$trackModifierHost(
            ResourceLocation tableId, ObjectArrayList<ItemStack> loot, LootContext context,
            Operation<ObjectArrayList<ItemStack>> original) {
        return NeoForgeLootTracking.applyModifiers(tableId, () -> original.call(tableId, loot, context));
    }

    @WrapMethod(method = "getRandomItemsRaw(Lnet/minecraft/world/level/storage/loot/LootContext;Ljava/util/function/Consumer;)V")
    private void unsuspiciousblock$trackModifierChild(LootContext context, Consumer<ItemStack> output,
                                                    Operation<Void> original) {
        NeoForgeLootTracking.drawRaw(getLootTableId(), output, consumer -> original.call(context, consumer));
    }
}
