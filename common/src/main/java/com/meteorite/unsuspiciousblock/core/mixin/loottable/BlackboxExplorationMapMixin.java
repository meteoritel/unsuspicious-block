package com.meteorite.unsuspiciousblock.core.mixin.loottable;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootScope;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 隔离黑盒试抽中的探险地图查找，避免主线程同步扫结构与写入地图存档。 */
@Mixin(ExplorationMapFunction.class)
public abstract class BlackboxExplorationMapMixin {
    @Inject(method = "run", at = @At("HEAD"), cancellable = true)
    private void unsuspiciousblock$skipStructureLookup(ItemStack stack, LootContext context,
                                                      CallbackInfoReturnable<ItemStack> cir) {
        if (BlackboxLootScope.active()) {
            cir.setReturnValue(BlackboxLootScope.explorationMap((ExplorationMapFunction) (Object) this, stack, context));
        }
    }
}
