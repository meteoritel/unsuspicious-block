package com.meteorite.unsuspiciousblock.core.loottable.graph;

import java.util.Objects;

/** 服务端目录当代签发的调用引用。跨代恢复使用其地址重新核验。 */
public record LootInvocationRef(long generation, LootInvocationAddress address, String token) {
    /** 绑定目录入口到公告代次，静态地址可跨代复用。 */
    public static LootInvocationRef forGeneration(long generation, LootInvocationAddress address) {
        return new LootInvocationRef(generation, address, generationToken(generation));
    }

    /** 从公告代次派生调用票据，服务端另行核验地址及玩家可见性。 */
    public static String generationToken(long generation) {
        return Long.toUnsignedString(generation, Character.MAX_RADIX);
    }

    public LootInvocationRef {
        Objects.requireNonNull(address);
        Objects.requireNonNull(token);
    }
}
