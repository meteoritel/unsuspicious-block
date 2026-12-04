package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import java.util.EnumSet;
import java.util.Set;

/** 目录静态候选及路径说明的覆盖缺口。 */
public record ProjectionCoverage(Set<Gap> gaps) {
    public static final ProjectionCoverage COMPLETE = new ProjectionCoverage(Set.of());

    public ProjectionCoverage {
        gaps = Set.copyOf(gaps);
    }

    /** 候选完整时仍可能缺少额外的获取路径说明。 */
    public boolean candidatesComplete() {
        return gaps.stream().noneMatch(Gap::affectsCandidates);
    }

    /** 完整的获取说明要求候选和路径两个范围都已处理。 */
    public boolean pathsComplete() {
        return gaps.isEmpty();
    }

    /** 引入另一个影响同一观察范围的静态投影结果。 */
    public ProjectionCoverage merge(ProjectionCoverage other) {
        if (other.gaps.isEmpty()) return this;
        if (this.gaps.isEmpty()) return other;
        var merged = EnumSet.copyOf(this.gaps);
        merged.addAll(other.gaps);
        return new ProjectionCoverage(merged);
    }

    /** 出现缺口的输入原因或投影中止阶段。 */
    public enum Gap {
        MISSING_REFERENCE(true),
        COMPILATION_FAILED(true),
        PARTIAL_ENCODING(true),
        OPAQUE_ENTRY(true),
        CYCLIC_REFERENCE(true),
        REFERENCE_DEPTH(true),
        TABLE_VISIT_BUDGET(true),
        GENERATION_VISIT_BUDGET(true),
        TABLE_COPY_BUDGET(true),
        GENERATION_COPY_BUDGET(true),
        TABLE_OUTPUT_BUDGET(true),
        GENERATION_OUTPUT_BUDGET(true),
        TABLE_PATH_BUDGET(false),
        GENERATION_PATH_BUDGET(false),
        ENTRY_DEPTH(true),
        PATH_DESCRIPTION_TRUNCATED(false);

        private final boolean affectsCandidates;

        Gap(boolean affectsCandidates) {
            this.affectsCandidates = affectsCandidates;
        }

        public boolean affectsCandidates() {
            return this.affectsCandidates;
        }
    }
}
