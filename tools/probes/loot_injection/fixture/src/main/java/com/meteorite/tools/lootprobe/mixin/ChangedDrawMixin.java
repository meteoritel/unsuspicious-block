package com.meteorite.tools.lootprobe.mixin;

import com.meteorite.tools.lootprobe.ChangedDraw;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ChangedDraw.class, remap = false)
abstract class ChangedDrawMixin {
    @Inject(method = "doApply", at = @At("HEAD"), cancellable = true)
    private void change(ObjectArrayList<ItemStack> drops, LootContext context,
                        CallbackInfoReturnable<ObjectArrayList<ItemStack>> callback) {
        drops.add(new ItemStack(Items.EMERALD));
        callback.setReturnValue(drops);
    }
}
