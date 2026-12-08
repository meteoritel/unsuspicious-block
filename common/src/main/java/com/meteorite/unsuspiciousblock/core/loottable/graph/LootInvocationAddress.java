package com.meteorite.unsuspiciousblock.core.loottable.graph;

import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 资源重载后可重新核验的抽取地址，保留从根到当前表的物理调用位点。 */
public record LootInvocationAddress(Kind kind, ResourceLocation entryId, ResourceLocation rootTable,
                                    List<LootCallSite> path) {
    public static final int MAX_PATH = 64;
    public static final int MAX_POSITION = 1024;

    public LootInvocationAddress {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(entryId);
        Objects.requireNonNull(rootTable);
        path = List.copyOf(path);
        if (path.size() > MAX_PATH || path.stream().anyMatch(step -> step.position().length() > MAX_POSITION)) {
            throw new IllegalArgumentException("Loot invocation exceeds path bounds");
        }
        if (kind == Kind.PREVIEW && !entryId.equals(rootTable)) {
            throw new IllegalArgumentException("Preview entry must identify its root table");
        }
        ResourceLocation current = rootTable;
        for (LootCallSite call : path) {
            if (!call.source().equals(current)) {
                throw new IllegalArgumentException("Discontinuous loot invocation path");
            }
            current = call.target();
        }
    }

    /** 受当前地址描述的生效战利品表。 */
    public ResourceLocation tableId() {
        return path.isEmpty() ? rootTable : path.getLast().target();
    }

    /** 从实际调用方式导出执行出口。 */
    public Mode mode() {
        if (path.isEmpty()) {
            return kind == Kind.ENTRY ? Mode.FULL : Mode.PREVIEW_RAW;
        }
        return switch (path.getLast().kind()) {
            case NATIVE_RAW -> Mode.NATIVE_RAW;
            case MODIFIER_RAW -> Mode.MODIFIER_RAW;
            case MODIFIER_SPLIT_RAW -> Mode.MODIFIER_SPLIT_RAW;
            case MODIFIER_FRESH_RAW -> Mode.MODIFIER_FRESH_RAW;
            case MODIFIER_FULL -> Mode.MODIFIER_FULL;
        };
    }

    /** 用相对调用链派生可独立定位的子调用。 */
    public LootInvocationAddress descend(List<LootCallSite> relativePath) {
        List<LootCallSite> fullPath = new ArrayList<>(path);
        fullPath.addAll(relativePath);
        return new LootInvocationAddress(kind, entryId, rootTable, fullPath);
    }

    /** 地址从已知游戏入口或表内预览起步。 */
    public enum Kind { ENTRY, PREVIEW }

    /** 当前表体使用的上下文与输出阶段。 */
    public enum Mode {
        FULL, NATIVE_RAW, MODIFIER_RAW, MODIFIER_SPLIT_RAW, MODIFIER_FRESH_RAW, PREVIEW_RAW, MODIFIER_FULL;

        /** 完整抽取在功能旗标筛选及分栈后运行目标表的修改器链。 */
        public boolean runsModifiers() {
            return this == FULL || this == MODIFIER_FULL;
        }

        /** 当前入口在原始表体与调用方之间执行原版分栈。 */
        public boolean splitsRawOutput() {
            return runsModifiers() || this == MODIFIER_SPLIT_RAW;
        }
    }
}
