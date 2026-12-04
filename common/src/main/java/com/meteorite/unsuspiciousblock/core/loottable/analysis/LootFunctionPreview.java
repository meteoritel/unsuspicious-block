package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;

/** 可选静态预览能力；调用方提供隔离副本，失败结果不发布该副本。 */
@FunctionalInterface
public interface LootFunctionPreview {
    FunctionPreviewResult apply(ItemStack previewStack, LootItemFunction function, LootFunctionInfo description);

}
