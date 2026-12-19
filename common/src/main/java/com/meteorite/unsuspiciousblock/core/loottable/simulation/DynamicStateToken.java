package com.meteorite.unsuspiciousblock.core.loottable.simulation;

/** 配置或 SPI 状态的快照标识。用途由绑定方决定，不改变刷新时比较的令牌身份。 */
public record DynamicStateToken(String namespace, String key, String digest) {
    /** 模型未表达的状态必须参与语义键；已完整表达的状态只需驱动重新捕获。 */
    public enum Usage { SEMANTIC, REFRESH_ONLY }

    public DynamicStateToken {
        if (namespace.isBlank() || key.isBlank() || digest.isBlank()) {
            throw new IllegalArgumentException("Dynamic state token requires namespace, key and digest");
        }
    }
}
