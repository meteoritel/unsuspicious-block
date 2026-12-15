package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.state.HandOfCatClientState;

import java.util.Map;

/** 客户端羁绊同步镜像只读探针。 */
public final class CatClientProbe {
    private CatClientProbe() {}

    /** 读取经真实网络同步到客户端的羁绊状态。 */
    public static String mirror() {
        return JournalSnapshot.json(Map.of("bond", HandOfCatClientState.getCachedCatBond(),
                "lives", HandOfCatClientState.getCachedNineLivesCount(),
                "relationship", HandOfCatClientState.isRelationshipEstablished()));
    }
}
