package com.meteorite.unsuspiciousblock.core.loottable.source;

/** 条目通过自身条件后的候选展开方式。 */
public enum LootExpansion {
    LEAF, GROUP, SEQUENCE, ALTERNATIVES, OPAQUE;

    /** 组合展开一个子项后是否访问下一项。 */
    public boolean continuesAfter(boolean success) {
        return switch (this) {
            case SEQUENCE -> success;
            case ALTERNATIVES -> !success;
            case GROUP -> true;
            default -> throw new IllegalStateException("Expected a composite entry");
        };
    }
}
