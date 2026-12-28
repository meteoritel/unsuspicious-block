package com.meteorite.unsuspiciousblock.core.mixin.compat.lootr;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.meteorite.unsuspiciousblock.core.plugin.lootr.LootrBrushableCompat;
import com.meteorite.unsuspiciousblock.core.plugin.lootr.LootrBrushableCompat.PreparedBrushDrop;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import noobanidus.mods.lootr.common.block.entity.LootrBrushableBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 仅在 Lootr 可疑方块刷拭掉落边界接入精掘附魔与考古笔记结算，不向方块实体混入状态字段或 NBT。
 */
@Mixin(LootrBrushableBlockEntity.class)
public abstract class LootrBrushableBlockEntityMixin {
    @WrapOperation(
            method = "dropContent",
            remap = false,
            at = @At(
                    value = "INVOKE",
                    target = "Lnoobanidus/mods/lootr/common/block/entity/LootrBrushableBlockEntity;popItem(Lnet/minecraft/world/entity/player/Player;)Lnet/minecraft/world/item/ItemStack;",
                    remap = true
            )
    )
    private ItemStack unsuspiciousblock$prepareDrop(
            LootrBrushableBlockEntity instance,
            Player player,
            Operation<ItemStack> original,
            @Share("originalLoot") LocalRef<ItemStack> originalRef,
            @Share("extraDropCount") LocalIntRef extraCount) {
        ItemStack popped = original.call(instance, player);
        if (!(player instanceof ServerPlayer serverPlayer) || popped.isEmpty()) {
            return popped;
        }

        PreparedBrushDrop prepared = LootrBrushableCompat.prepareBrushDrop(
                instance, instance.getHitDirection(), serverPlayer, popped);
        originalRef.set(prepared.originalLoot());
        extraCount.set(prepared.sameItemExtraCount());
        return prepared.rolledItem();
    }

    @WrapOperation(
            method = "dropContent",
            remap = false,
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z",
                    remap = true
            )
    )
    private boolean unsuspiciousblock$recordDrop(
            Level level,
            Entity entity,
            Operation<Boolean> spawn,
            @Local(argsOnly = true) Player player,
            @Share("originalLoot") LocalRef<ItemStack> originalRef,
            @Share("extraDropCount") LocalIntRef extraCount) {
        boolean spawned = spawn.call(level, entity);
        ItemStack origin = originalRef.get();
        if (origin != null && player instanceof ServerPlayer serverPlayer && entity instanceof ItemEntity itemEntity) {
            LootrBrushableBlockEntity host = (LootrBrushableBlockEntity) (Object) this;
            LootrBrushableCompat.completeBrushDrop(
                    host, serverPlayer, origin, itemEntity.getItem(), spawned, extraCount.get());
        }
        return spawned;
    }
}
