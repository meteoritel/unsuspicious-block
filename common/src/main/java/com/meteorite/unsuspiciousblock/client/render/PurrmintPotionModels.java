package com.meteorite.unsuspiciousblock.client.render;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.potion.ModPotions;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Map;
import java.util.function.BiFunction;

/** 按瓶型和药水内容选择灵猫药水的客户端模型。 */
public final class PurrmintPotionModels {
    private static final Map<Item, ResourceLocation> MODEL_IDS = Map.of(
            Items.POTION, ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "item/purrmint_potion"),
            Items.SPLASH_POTION, ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "item/splash_purrmint_potion"),
            Items.LINGERING_POTION, ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "item/lingering_purrmint_potion"));

    private static BiFunction<ModelManager, ResourceLocation, @Nullable BakedModel> modelLookup;

    private PurrmintPotionModels() {
    }

    /** 提供由平台额外加载的模型路径，供每次资源重载使用。 */
    public static Collection<ResourceLocation> modelIds() {
        return MODEL_IDS.values();
    }

    /** 在客户端初始化时绑定平台的烘焙模型查询。 */
    public static void installLookup(BiFunction<ModelManager, ResourceLocation, @Nullable BakedModel> lookup) {
        modelLookup = lookup;
    }

    /** 返回灵猫药水的当前烘焙模型，其他物品及缺失模型沿用原版选择。 */
    public static @Nullable BakedModel find(ItemStack stack, ModelManager manager) {
        ResourceLocation id = MODEL_IDS.get(stack.getItem());
        if (id != null && ModPotions.isPurrmint(stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY))) {
            BakedModel model = modelLookup.apply(manager, id);
            return model == manager.getMissingModel() ? null : model;
        }
        return null;
    }
}
