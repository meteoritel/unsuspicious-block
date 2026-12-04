package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;

import java.util.List;

/** 抽取各阶段的观测出处。 */
final class LootObservation {
    private LootObservation() {}

    enum Stage { RAW_CALLBACK, CALL_OUTPUT, NATIVE_LIST, FINAL_LIST }

    record Cause(UnknownReason reason, Stage stage, List<LootCallSite> path, String operation) {
        Cause {
            path = List.copyOf(path);
        }
    }
}
