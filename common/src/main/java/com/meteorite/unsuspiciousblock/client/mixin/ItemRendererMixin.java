package com.meteorite.unsuspiciousblock.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.client.render.PurrmintPotionModels;
import net.minecraft.client.renderer.ItemModelShaper;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 让灵猫药水的专属模型进入原版物品渲染流程。 */
@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
    @WrapOperation(method = "getModel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemModelShaper;getItemModel(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/client/resources/model/BakedModel;"))
    private BakedModel unsuspiciousblock$selectPurrmintModel(ItemModelShaper shaper, ItemStack stack,
                                                            Operation<BakedModel> original) {
        BakedModel model = PurrmintPotionModels.find(stack, shaper.getModelManager());
        return model != null ? model : original.call(shaper, stack);
    }
}
