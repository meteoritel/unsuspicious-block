package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintCatGoal;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Cat;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 接入原版猫的目标调度、来访冷却与驯服判定。 */
@Mixin(Cat.class)
public abstract class PurrmintCatMixin extends TamableAnimal {
    @Unique
    private PurrmintCatGoal unsuspiciousblock$purrmintGoal;

    protected PurrmintCatMixin(EntityType<? extends TamableAnimal> type, Level level) {
        super(type, level);
    }

    @Inject(method = "reassessTameGoals", at = @At("TAIL"))
    private void unsuspiciousblock$registerPurrmintGoal(CallbackInfo ci) {
        if (!(level() instanceof ServerLevel serverLevel) || getType() != EntityType.CAT) {
            return;
        }

        if (unsuspiciousblock$purrmintGoal == null) {
            unsuspiciousblock$purrmintGoal = new PurrmintCatGoal(serverLevel, (Cat) (Object) this);
        } else {
            goalSelector.removeGoal(unsuspiciousblock$purrmintGoal);
        }
        goalSelector.addGoal(unsuspiciousblock$purrmintGoal.priority(), unsuspiciousblock$purrmintGoal);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void unsuspiciousblock$saveVisit(CompoundTag tag, CallbackInfo ci) {
        if (unsuspiciousblock$purrmintGoal != null) {
            unsuspiciousblock$purrmintGoal.saveCooldown(tag);
        }
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void unsuspiciousblock$loadVisit(CompoundTag tag, CallbackInfo ci) {
        if (unsuspiciousblock$purrmintGoal != null) {
            unsuspiciousblock$purrmintGoal.loadCooldown(tag);
        }
    }

    @ModifyExpressionValue(method = "tryToTame", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/RandomSource;nextInt(I)I"))
    private int unsuspiciousblock$restingTameRoll(int roll) {
        return unsuspiciousblock$purrmintGoal != null && unsuspiciousblock$purrmintGoal.isResting() ? 0 : roll;
    }

    @Inject(method = "getAmbientSound", at = @At("HEAD"), cancellable = true)
    private void unsuspiciousblock$quietVisit(CallbackInfoReturnable<SoundEvent> cir) {
        if (Services.CAT.purrmintAnimation((Cat) (Object) this).pose() != PurrmintPose.IDLE) {
            cir.setReturnValue(null);
        }
    }
}
