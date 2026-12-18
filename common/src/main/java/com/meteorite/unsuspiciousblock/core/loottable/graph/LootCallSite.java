package com.meteorite.unsuspiciousblock.core.loottable.graph;

import net.minecraft.resources.ResourceLocation;

/** 生效表中的具名调用。位置在资源代次内稳定，独立于导航边与动态抽取次数。 */
public record LootCallSite(ResourceLocation source, ResourceLocation target, String position, Kind kind) {
    static final String DISCOVERY = "discovered/";

    /** 调用地址沿用位点字段，客户端可原样回传。 */
    public boolean discovered() {
        return position.startsWith(DISCOVERY);
    }

    public boolean queriesChild() {
        return position.startsWith(DISCOVERY + ChildCallKey.ChildContextKey.CHILD_QUERY + "|");
    }

    /** 调用时使用的上下文与输出阶段。 */
    public enum Kind {
        NATIVE_RAW,
        MODIFIER_RAW,
        MODIFIER_SPLIT_RAW,
        MODIFIER_FRESH_RAW,
        MODIFIER_FULL;

        /** 下一层继续执行自身的修改器链。 */
        public boolean runsModifiers() {
            return this == MODIFIER_FULL;
        }
    }
}
