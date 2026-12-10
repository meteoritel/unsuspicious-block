package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeBlackboxLootProbe;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ServerPlayer.class)
public abstract class BlackboxLootPlayerSpawnMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getSharedSpawnPos()Lnet/minecraft/core/BlockPos;"),
            require = 2)
    private static BlockPos unsuspiciousblock$useLoadedProbeOrigin(ServerLevel target, MinecraftServer server,
                                                                  ServerLevel level, GameProfile profile,
                                                                  ClientInformation options) {
        var origin = NeoForgeBlackboxLootProbe.constructionOrigin(target, profile);
        return origin == null ? target.getSharedSpawnPos() : origin;
    }
}
