package com.meteorite.unsuspiciousblock.core.mixin.container;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.meteorite.unsuspiciousblock.core.inventory.anvil.AnvilCostAccess;
import com.meteorite.unsuspiciousblock.core.inventory.anvil.AnvilCostSession;
import com.meteorite.unsuspiciousblock.core.inventory.anvil.AnvilCosts;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.ItemCombinerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在原版材料修复入口接入古代金币，并读取原生结算费用。 */
@Mixin(AnvilMenu.class)
public abstract class AnvilMenuMixin extends ItemCombinerMenu implements AnvilCostAccess {
    @Unique
    private static final int SUBTOTAL_LOCAL = 2;
    @Unique
    private static final int PRIOR_WORK_LOCAL = 3;
    @Unique
    private static final int RENAME_FEE_LOCAL = 5;

    @Unique
    private final AnvilCostSession unsuspiciousblock$anvilCosts = new AnvilCostSession();

    protected AnvilMenuMixin(MenuType<?> menuType, int containerId, Inventory inventory, ContainerLevelAccess access) {
        super(menuType, containerId, inventory, access);
    }

    @Override
    public AnvilCostSession unsuspiciousblock$anvilCosts() {
        return unsuspiciousblock$anvilCosts;
    }

    @WrapOperation(method = "createResult", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/item/Item;isValidRepairItem(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z"))
    private boolean unsuspiciousblock$allowCoinRepair(Item item, ItemStack target, ItemStack material,
                                                     Operation<Boolean> original) {
        return original.call(item, target, material) || material.is(ModItems.ANCIENT_COIN);
    }

    @WrapOperation(method = "createResult", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AnvilMenu;calculateIncreasedRepairCost(I)I"))
    private int unsuspiciousblock$keepCoinRepairPenalty(int priorWork, Operation<Integer> original) {
        if (getSlot(AnvilMenu.ADDITIONAL_SLOT).getItem().is(ModItems.ANCIENT_COIN)) {
            return getSlot(AnvilMenu.INPUT_SLOT).getItem().getOrDefault(DataComponents.REPAIR_COST, 0);
        }
        return original.call(priorWork);
    }

    @Inject(method = "createResult", at = @At("HEAD"))
    private void unsuspiciousblock$beginQuote(CallbackInfo ci) {
        if (player instanceof ServerPlayer) {
            unsuspiciousblock$anvilCosts.clear();
        }
    }

    // 材料用量写回及右槽附魔迭代之前，小计均只包含修复费。
    @Inject(method = "createResult", at = {
            @At(value = "FIELD", target = "Lnet/minecraft/world/inventory/AnvilMenu;repairItemCountCost:I",
                    opcode = Opcodes.PUTFIELD, ordinal = 1, shift = At.Shift.AFTER),
            @At(value = "INVOKE", ordinal = 1, target =
                    "Lnet/minecraft/world/item/enchantment/EnchantmentHelper;getEnchantmentsForCrafting(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/enchantment/ItemEnchantments;")
    }, require = 2)
    private void unsuspiciousblock$captureRepairFee(CallbackInfo ci, @Local(index = SUBTOTAL_LOCAL) int subtotal,
                                                   @Share("repairFee") LocalIntRef repairFee) {
        repairFee.set(subtotal);
    }

    // 只在原生结果提交路径读取小计，接管结果的 NeoForge 事件不会进入此处。
    @Inject(method = "createResult", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AnvilMenu;broadcastChanges()V"))
    private void unsuspiciousblock$captureQuote(CallbackInfo ci, @Local(index = SUBTOTAL_LOCAL) int subtotal,
                                               @Local(index = PRIOR_WORK_LOCAL) long priorWork,
                                               @Local(index = RENAME_FEE_LOCAL) int renameFee,
                                               @Share("repairFee") LocalIntRef repairFee) {
        if (!(player instanceof ServerPlayer) || !getSlot(AnvilMenu.RESULT_SLOT).hasItem()) {
            return;
        }
        var menu = (AnvilMenu) (Object) this;
        int repair = repairFee.get();
        int enchantmentFee = subtotal - repair - renameFee;
        unsuspiciousblock$anvilCosts.capture(menu,
                new AnvilCosts(menu.getCost(), priorWork, renameFee, repair, enchantmentFee));
    }
}
