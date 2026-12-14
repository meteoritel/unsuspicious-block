package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import net.minecraft.resources.ResourceLocation;

/** 当前调用和场景中经过前态、顺序操作和终态核实的移除来源。 */
public record ConfirmedRemoval(String ownerModId, ResourceLocation modifierId, Kind kind) {
    /** 只标注能从实际列表操作证明的移除。 */
    public enum Kind { REMOVE_ITEM }
}
