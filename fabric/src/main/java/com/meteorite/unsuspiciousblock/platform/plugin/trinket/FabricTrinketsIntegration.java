package com.meteorite.unsuspiciousblock.platform.plugin.trinket;

import dev.emi.trinkets.api.event.TrinketEquipCallback;
import dev.emi.trinkets.api.event.TrinketUnequipCallback;
import com.meteorite.unsuspiciousblock.core.journal.catalog.PersonalLootSessions;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.platform.OptionalModIntegration;
import dev.emi.trinkets.api.TrinketsApi;
import net.fabricmc.loader.api.FabricLoader;

/**
 * 仅在 Trinkets 已安装时加载的 Fabric 注册入口。
 */
public final class FabricTrinketsIntegration implements Runnable {
    private static final String ARTIFACTS_PROVIDER =
            "com.meteorite.unsuspiciousblock.platform.plugin.artifacts.ArtifactsSpecimenBoxSlotProvider";

    public FabricTrinketsIntegration() {
    }

    @Override
    public void run() {
        SpecimenBoxTrinket.Lifecycle lifecycle = SpecimenBoxTrinket.Lifecycle.NONE;
        if (FabricLoader.getInstance().isModLoaded("artifacts")) {
            lifecycle = OptionalModIntegration.invokeFactory(
                    ARTIFACTS_PROVIDER, "register", SpecimenBoxTrinket.Lifecycle.class);
        }
        TrinketEquipCallback.EVENT.register((stack, slot, entity) -> PersonalLootSessions.equipmentChanged(entity));
        TrinketUnequipCallback.EVENT.register((stack, slot, entity) -> PersonalLootSessions.equipmentChanged(entity));
        TrinketsApi.registerTrinket(ModItems.SPECIMEN_BOX, new SpecimenBoxTrinket(lifecycle));
    }
}
