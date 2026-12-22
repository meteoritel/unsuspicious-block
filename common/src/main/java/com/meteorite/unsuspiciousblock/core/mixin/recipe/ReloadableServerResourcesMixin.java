package com.meteorite.unsuspiciousblock.core.mixin.recipe;

import com.meteorite.unsuspiciousblock.core.recipe.SherdSmeltingRecipes;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.world.item.crafting.RecipeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 标签绑定完成后、平台发布标签事件和服务端同步配方前展开陶片配方。 */
@Mixin(ReloadableServerResources.class)
public abstract class ReloadableServerResourcesMixin {
    @Shadow
    public abstract RecipeManager getRecipeManager();

    @Inject(method = "updateRegistryTags()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/entity/AbstractFurnaceBlockEntity;invalidateCache()V"))
    private void unsuspiciousblock$registerSherdRecipes(CallbackInfo ci) {
        SherdSmeltingRecipes.register(getRecipeManager());
    }
}
