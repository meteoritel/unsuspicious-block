package com.meteorite.unsuspiciousblock.platform.plugin.curio;

import net.neoforged.neoforge.common.NeoForge;
import top.theillusivec4.curios.api.event.CurioChangeEvent;
import top.theillusivec4.curios.api.event.SlotModifiersUpdatedEvent;
import com.meteorite.unsuspiciousblock.core.journal.catalog.PersonalLootSessions;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.platform.OptionalModIntegration;
import com.meteorite.unsuspiciousblock.platform.Services;
import top.theillusivec4.curios.api.CuriosApi;

/**
 * 仅在 Curios 已安装时加载的 NeoForge 注册入口。
 */
public final class NeoForgeCuriosIntegration implements Runnable {
    private static final String ARTIFACTS_PROVIDER =
            "com.meteorite.unsuspiciousblock.platform.plugin.artifacts.ArtifactsSpecimenBoxSlotProvider";

    public NeoForgeCuriosIntegration() {
    }

    @Override
    public void run() {
        SpecimenBoxCurio.Lifecycle lifecycle = SpecimenBoxCurio.Lifecycle.NONE;
        if (Services.PLATFORM.isModLoaded("artifacts")) {
            lifecycle = OptionalModIntegration.invokeFactory(
                    ARTIFACTS_PROVIDER, "register", SpecimenBoxCurio.Lifecycle.class);
        }
        NeoForge.EVENT_BUS.addListener((CurioChangeEvent event) -> PersonalLootSessions.equipmentChanged(event.getEntity()));
        NeoForge.EVENT_BUS.addListener((SlotModifiersUpdatedEvent event) -> PersonalLootSessions.equipmentChanged(event.getEntity()));
        CuriosApi.registerCurio(ModItems.SPECIMEN_BOX, new SpecimenBoxCurio(lifecycle));
    }
}
