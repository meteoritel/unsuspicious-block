package com.meteorite.unsuspiciousblock.core.mixin.loottable;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootTrialAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 将跨平台上下文访问交给当前条件试探的守卫。 */
@Mixin(LootContext.class)
public abstract class LootContextTrialAccessMixin {
    @Redirect(method = "hasParam", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/LootParams;hasParam(Lnet/minecraft/world/level/storage/loot/parameters/LootContextParam;)Z"))
    private boolean unsuspiciousblock$readPresence(LootParams params, LootContextParam<?> parameter) {
        LootTrialAccess.readParameter(parameter);
        return params.hasParam(parameter);
    }

    @Redirect(method = "getParam", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/LootParams;getParameter(Lnet/minecraft/world/level/storage/loot/parameters/LootContextParam;)Ljava/lang/Object;"))
    private <T> T unsuspiciousblock$readRequiredParameter(LootParams params, LootContextParam<T> parameter) {
        LootTrialAccess.readParameter(parameter);
        return params.getParameter(parameter);
    }

    @Redirect(method = "getParamOrNull", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/LootParams;getParamOrNull(Lnet/minecraft/world/level/storage/loot/parameters/LootContextParam;)Ljava/lang/Object;"))
    private <T> T unsuspiciousblock$readOptionalParameter(LootParams params, LootContextParam<T> parameter) {
        LootTrialAccess.readParameter(parameter);
        return params.getParamOrNull(parameter);
    }

    @Redirect(method = "getLuck", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/LootParams;getLuck()F"))
    private float unsuspiciousblock$readLuck(LootParams params) {
        LootTrialAccess.readLuck();
        return params.getLuck();
    }

    @Redirect(method = "getLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/LootParams;getLevel()Lnet/minecraft/server/level/ServerLevel;"))
    private ServerLevel unsuspiciousblock$readLevel(LootParams params) {
        LootTrialAccess.readLevel();
        return params.getLevel();
    }
}
