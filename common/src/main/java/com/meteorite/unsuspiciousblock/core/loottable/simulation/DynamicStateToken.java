package com.meteorite.unsuspiciousblock.core.loottable.simulation;

/** 配置或 SPI 状态的快照标识，摘要变化时使依赖该输入的测量失效。 */
public record DynamicStateToken(String namespace, String key, String digest) {
    public DynamicStateToken {
        if (namespace.isBlank() || key.isBlank() || digest.isBlank()) {
            throw new IllegalArgumentException("Dynamic state token requires namespace, key and digest");
        }
    }
}
