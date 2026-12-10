package com.meteorite.unsuspiciousblock.core.loottable.cache;

import net.minecraft.resources.ResourceLocation;

/** 将签发调用与冻结的求值依赖绑定到一个跨进程可比较的最终测量键。 */
public record MeasurementFingerprint(ResourceLocation table, LootCacheDigest digest) {
    /** 修改复合键的规约时提升版本，派生测量会按需重算。 */
    public static final int SEMANTIC_VERSION = 12;
}
