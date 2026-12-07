package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.pan.ClientPanningState;
import net.minecraft.world.entity.LivingEntity;

import java.util.Map;

/** 客户端淘洗同步镜像。 */
public final class PanningClientProbe {
    private PanningClientProbe() {}

    /** 返回实体的同步淘洗状态，空闲时返回 JSON null。 */
    public static String state(LivingEntity entity) {
        var state = ClientPanningState.of(entity);
        return JournalSnapshot.json(state == null ? null : Map.of("medium", state.medium().name(),
                "hand", state.hand().name(), "duration", state.duration(), "startedAt", Long.toString(state.startedAt())));
    }
}
