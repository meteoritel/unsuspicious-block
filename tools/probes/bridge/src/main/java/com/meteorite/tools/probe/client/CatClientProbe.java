package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.state.HandOfCatClientState;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncCatFavorPayload;

import java.util.Map;

/** 客户端羁绊同步镜像和物品提示夹具。 */
public final class CatClientProbe {
    private CatClientProbe() {}

    /** 读取已同步到客户端的羁绊状态。 */
    public static String mirror() {
        return JournalSnapshot.json(Map.of("bond", HandOfCatClientState.getCachedCatBond(),
                "lives", HandOfCatClientState.getCachedNineLivesCount(),
                "relationship", HandOfCatClientState.isRelationshipEstablished()));
    }

    /** 为提示观察通过同步处理器装入指定的羁绊值。 */
    public static void prepareTooltip(int favor, int lives, boolean established) {
        HandOfCatClientState.receive(new SyncCatFavorPayload(favor, lives, established));
    }
}
