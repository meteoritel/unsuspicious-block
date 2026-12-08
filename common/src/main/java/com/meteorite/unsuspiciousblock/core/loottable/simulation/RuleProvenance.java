package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.Objects;

/** 规则发布者的稳定标识与语义版本，用于诊断与持久测量。 */
public record RuleProvenance(Tier tier, String sourceId, String semanticVersion) {
    public RuleProvenance {
        Objects.requireNonNull(tier);
        if (sourceId.isBlank() || semanticVersion.isBlank()) {
            throw new IllegalArgumentException("Rule provenance requires a source and semantic version");
        }
    }

    /** 产出当前语义的解析层级。 */
    public enum Tier { BUILTIN, SPI, CODEC_TYPE, DATAPACK_INSTANCE, OPAQUE_FALLBACK }

    /** 保留规则层级和来源，供高级提示定位。 */
    public String diagnostic() {
        return tier.name() + " " + sourceId + " @" + semanticVersion;
    }
}
