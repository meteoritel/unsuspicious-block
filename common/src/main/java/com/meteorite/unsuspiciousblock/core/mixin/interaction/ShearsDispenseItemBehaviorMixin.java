package com.meteorite.unsuspiciousblock.core.mixin.interaction;

import com.meteorite.unsuspiciousblock.core.block.PurrmintBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.dispenser.BlockSource;
import net.minecraft.core.dispenser.OptionalDispenseItemBehavior;
import net.minecraft.core.dispenser.ShearsDispenseItemBehavior;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.DispenserBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 扩展原版剪刀发射器行为：在蜂巢与可剪毛实体均未命中时，尝试采剪前方耕地上的成熟咕噜荆芥。
 */
@Mixin(ShearsDispenseItemBehavior.class)
public abstract class ShearsDispenseItemBehaviorMixin extends OptionalDispenseItemBehavior {

    @Inject(method = "execute", at = @At("RETURN"))
    private void unsuspiciousblock$shearPurrmint(BlockSource blockSource, ItemStack item,
                                                CallbackInfoReturnable<ItemStack> cir) {
        if (this.isSuccess()) {
            return;
        }
        ServerLevel serverLevel = blockSource.level();
        if (serverLevel.isClientSide()) {
            return;
        }
        BlockPos targetPos = blockSource.pos().relative(blockSource.state().getValue(DispenserBlock.FACING));
        if (PurrmintBlock.tryShearByDispenser(serverLevel, targetPos)) {
            this.setSuccess(true);
            item.hurtAndBreak(1, serverLevel, null, ignored -> {});
        }
    }
}
