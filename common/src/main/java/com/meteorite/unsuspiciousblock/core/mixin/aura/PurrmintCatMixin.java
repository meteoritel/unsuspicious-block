package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintCatGoal;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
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

/** 原版猫在驯服状态变化时重新排定荆芥行为，动作通过原版实体追踪同步。 */
@Mixin(Cat.class)
public abstract class PurrmintCatMixin extends TamableAnimal implements PurrmintPose.Access {
    // Mixin 将这两个字段合入 Cat，数据槽位按目标实体类分配。
    @Unique
    @SuppressWarnings("WrongEntityDataParameterClass")
    private static final EntityDataAccessor<Integer> PURRMINT_POSE =
            SynchedEntityData.defineId(Cat.class, EntityDataSerializers.INT);
    @Unique
    @SuppressWarnings("WrongEntityDataParameterClass")
    private static final EntityDataAccessor<Long> PURRMINT_START =
            SynchedEntityData.defineId(Cat.class, EntityDataSerializers.LONG);
    @Unique
    private static final PurrmintPose[] PURRMINT_POSES = PurrmintPose.values();
    @Unique
    private PurrmintCatGoal unsuspiciousblock$purrmintGoal;

    protected PurrmintCatMixin(EntityType<? extends TamableAnimal> type, Level level) {
        super(type, level);
    }

    @Inject(method = "defineSynchedData", at = @At("TAIL"))
    private void unsuspiciousblock$definePose(SynchedEntityData.Builder builder, CallbackInfo ci) {
        builder.define(PURRMINT_POSE, PurrmintPose.IDLE.ordinal());
        builder.define(PURRMINT_START, 0L);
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

    @Override
    public void unsuspiciousblock$play(PurrmintPose pose) {
        entityData.set(PURRMINT_POSE, pose.ordinal());
        entityData.set(PURRMINT_START, level().getGameTime());
    }

    @Inject(method = "getAmbientSound", at = @At("HEAD"), cancellable = true)
    private void unsuspiciousblock$quietVisit(CallbackInfoReturnable<SoundEvent> cir) {
        if (unsuspiciousblock$pose() != PurrmintPose.IDLE) {
            cir.setReturnValue(null);
        }
    }

    @Override
    public PurrmintPose unsuspiciousblock$pose() {
        return PURRMINT_POSES[entityData.get(PURRMINT_POSE)];
    }

    @Override
    public long unsuspiciousblock$poseStart() {
        return entityData.get(PURRMINT_START);
    }
}
