package com.meteorite.unsuspiciousblock.core.loottable.graph;

import java.util.Objects;

/** 服务端目录当代签发的调用引用。跨代恢复使用其地址重新核验。 */
public record LootInvocationRef(long generation, LootInvocationAddress address, String token) {
    public LootInvocationRef {
        Objects.requireNonNull(address);
        Objects.requireNonNull(token);
    }
}
