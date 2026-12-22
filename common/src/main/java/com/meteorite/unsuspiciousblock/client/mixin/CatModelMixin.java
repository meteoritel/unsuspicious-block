package com.meteorite.unsuspiciousblock.client.mixin;

import com.meteorite.unsuspiciousblock.client.model.PurrmintCatModel;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.client.model.CatModel;
import net.minecraft.client.model.OcelotModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.entity.animal.Cat;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 同时接入猫的基础模型和项圈层，仅在荆芥动作期间切换头部。 */
@Mixin(CatModel.class)
public abstract class CatModelMixin extends OcelotModel<Cat> {
    @Unique private PurrmintCatModel unsuspiciousblock$purrmint;
    @Unique private boolean unsuspiciousblock$animating;

    protected CatModelMixin(ModelPart root) {
        super(root);
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void unsuspiciousblock$bindCat(ModelPart root, CallbackInfo ci) {
        unsuspiciousblock$purrmint = new PurrmintCatModel(root);
    }

    @Inject(method = "prepareMobModel(Lnet/minecraft/world/entity/animal/Cat;FFF)V", at = @At("HEAD"))
    private void unsuspiciousblock$resetPose(Cat cat, float swing, float amount, float partialTick, CallbackInfo ci) {
        if (unsuspiciousblock$animating) {
            unsuspiciousblock$purrmint.reset();
            unsuspiciousblock$animating = false;
        }
    }

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/animal/Cat;FFFFF)V", at = @At("TAIL"))
    private void unsuspiciousblock$animate(Cat cat, float swing, float amount, float age, float yaw, float pitch,
                                         CallbackInfo ci) {
        if (Services.CAT.purrmintAnimation(cat).pose() != PurrmintPose.IDLE) {
            unsuspiciousblock$animating = true;
            unsuspiciousblock$purrmint.setupAnim(cat, swing, amount, age, yaw, pitch);
        }
    }

    @Override
    protected @NotNull Iterable<ModelPart> headParts() {
        return unsuspiciousblock$animating ? unsuspiciousblock$purrmint.heads() : super.headParts();
    }
}
