package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootTracking;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.Consumer;

/** 接入完整抽取、调度外围与 raw 边界，并把已知拆栈关系交给同一账本。 */
@Mixin(LootTable.class)
public abstract class LootTableModifierTrackingMixin {
    @Shadow(remap = false)
    public abstract ResourceLocation getLootTableId();

    @Shadow
    public abstract LootContextParamSet getParamSet();

    @WrapMethod(method = "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;")
    private ObjectArrayList<ItemStack> unsuspiciousblock$trackFullRoll(
            LootContext context, Operation<ObjectArrayList<ItemStack>> original) {
        return NeoForgeLootTracking.drawFull(getLootTableId(), getParamSet(), context, original);
    }

    @WrapOperation(
            method = "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/neoforged/neoforge/common/CommonHooks;modifyLoot(Lnet/minecraft/resources/ResourceLocation;Lit/unimi/dsi/fastutil/objects/ObjectArrayList;Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;")
    )
    private ObjectArrayList<ItemStack> unsuspiciousblock$trackModifierHost(
            ResourceLocation tableId, ObjectArrayList<ItemStack> loot, LootContext context,
            Operation<ObjectArrayList<ItemStack>> original) {
        return NeoForgeLootTracking.dispatch(tableId, loot, context, original);
    }

    @WrapMethod(method = "getRandomItemsRaw(Lnet/minecraft/world/level/storage/loot/LootContext;Ljava/util/function/Consumer;)V")
    private void unsuspiciousblock$trackModifierChild(LootContext context, Consumer<ItemStack> output,
                                                    Operation<Void> original) {
        NeoForgeLootTracking.drawRaw(getLootTableId(), context, output, original);
    }

    @WrapMethod(method = "createStackSplitter")
    private static Consumer<ItemStack> unsuspiciousblock$trackStackSplitter(
            ServerLevel level, Consumer<ItemStack> output, Operation<Consumer<ItemStack>> original) {
        return NeoForgeLootTracking.stackSplitter(level, output, original);
    }

    @WrapOperation(method = "shuffleAndSplitItems", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;split(I)Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack unsuspiciousblock$trackContainerSplit(ItemStack stack, int count, Operation<ItemStack> original) {
        return NeoForgeLootTracking.splitForContainer(stack, count, original);
    }
}
