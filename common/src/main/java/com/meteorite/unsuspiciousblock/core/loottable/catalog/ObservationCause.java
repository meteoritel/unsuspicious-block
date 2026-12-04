package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;

import java.util.List;

/** 影响当前概率观测的执行位置与未决原因。 */
public record ObservationCause(UnknownReason reason, String stage, List<LootCallSite> path, String operation) {
    public ObservationCause {
        path = List.copyOf(path);
    }
}
