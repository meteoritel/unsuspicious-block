package com.meteorite.unsuspiciousblock.core.plugin.jade;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.resources.ResourceLocation;

/** Jade 双端共用的 provider 标识和数据字段。 */
public final class JadeData {
    public static final ResourceLocation SCANNED_LOOT_ID =
            ResourceLocation.fromNamespaceAndPath("unsuspiciousblock", "scanned_loot");
    public static final ResourceLocation SEALED_CONTENTS_ID =
            ResourceLocation.fromNamespaceAndPath("unsuspiciousblock", "sealed_contents");
    // 保留 Jade 配置中用于启用此 provider 的标识。
    public static final ResourceLocation SHIMMER_STATUS_ID =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "shimmer_lifetime");

    public static final String TAG_SHIMMER_DEADLINE = "ShimmerDeadline";
    public static final ResourceLocation POT_FIRING_ID =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "pot_firing");
    public static final String TAG_FIRING_STATE = "FiringState";
    public static final String TAG_FIRING_PROGRESS = "FiringProgress";

    public static final String TAG_SEALED_ITEM = "SealedItem";
    public static final String TAG_CRAFTER_NAME = "CrafterName";
    public static final String TAG_SCANNED_LOOT_PRESENT = "ScannedLootPresent";
    public static final String TAG_SCANNED_LOOT_ITEM = "ScannedLootItem";


    private JadeData() {
    }
}
