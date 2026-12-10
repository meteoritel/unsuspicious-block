package com.meteorite.unsuspiciousblock.core.mixin.loottable;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootScope;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelReader.class)
public interface BlackboxLootBiomeMixin {
    @Redirect(method = "getBiome", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/BiomeManager;getBiome(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;"))
    private Holder<Biome> unsuspiciousblock$probeBiome(BiomeManager manager, BlockPos pos) {
        var biome = BlackboxLootScope.biome((LevelReader) this);
        return biome == null ? manager.getBiome(pos) : biome;
    }

    @ModifyReturnValue(method = "getNoiseBiome", at = @At("RETURN"))
    private Holder<Biome> unsuspiciousblock$probeNoiseBiome(Holder<Biome> actual) {
        var biome = BlackboxLootScope.biome((LevelReader) this);
        return biome == null ? actual : biome;
    }
}
