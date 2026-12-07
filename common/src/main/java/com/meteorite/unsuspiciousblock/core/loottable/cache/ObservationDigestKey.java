package com.meteorite.unsuspiciousblock.core.loottable.cache;

/** 查询与其依赖分别寻址，使分片能区分首次查询与规则失效。 */
public record ObservationDigestKey(LootCacheDigest queryDigest, LootCacheDigest dependencyDigest) {}
