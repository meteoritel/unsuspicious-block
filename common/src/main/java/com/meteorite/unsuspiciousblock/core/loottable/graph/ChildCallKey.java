package com.meteorite.unsuspiciousblock.core.loottable.graph;

import net.minecraft.resources.ResourceLocation;

/** 一个宿主场景内可共享子表求值的物理调用。 */
public record ChildCallKey(ResourceLocation tableId, LootCallSite.Kind callMode, ChildContextKey context) {
    /** 同参调用按查询表来源区分，新参数只记录差异，不借用宿主概率。 */
    public enum ChildContextKey {
        INHERITED, CHILD_QUERY, CHANGED_LUCK, CHANGED_TOOL, CHANGED_ORIGIN, UNREPRESENTABLE;

        public boolean supported() {
            return this == INHERITED || this == CHILD_QUERY;
        }
    }

    /** 同一修改器的所有直接调用共享一次输入与输出核对。 */
    public enum Effect { APPEND_VERBATIM, REPLACE_IF_NONEMPTY, NON_PASSTHROUGH }

    /** 查询表可能继承自上层 FULL，物理宿主决定挂载位置。 */
    public record Slot(ResourceLocation host, ResourceLocation query, ResourceLocation modifier) {}

    /** 发现边和调用地址共用稳定位置，来源变化保留同一调用。 */
    public LootCallSite site(Slot slot) {
        String position = LootCallSite.DISCOVERY + context + "|" + slot.modifier() + "|" + slot.query();
        return new LootCallSite(slot.host(), tableId, position, callMode);
    }
}
