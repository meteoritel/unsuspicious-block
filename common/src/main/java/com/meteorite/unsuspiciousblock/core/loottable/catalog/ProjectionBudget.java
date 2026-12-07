package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage.Gap;

import java.util.EnumSet;

/** 当代目录共享的投影额度，限制每张表的访问、逻辑规则引用与输出。 */
public final class ProjectionBudget {
    public static final Limits DEFAULT = new Limits(120_000, 2_400_000, 24_000, 480_000, 128);

    private final Limits limits;
    private long workRemaining;
    private long pathsRemaining;

    /** 总工作额度及额外路径说明额度分别受每表和整代上限约束。 */
    public record Limits(long tableWork, long generationWork, long tablePaths, long generationPaths, int depth) {
        public Limits {
            if (tableWork < 0 || generationWork < 0 || tablePaths < 0 || generationPaths < 0 || depth < 0) {
                throw new IllegalArgumentException("Projection limits must be nonnegative");
            }
        }
    }

    public ProjectionBudget(Limits limits) {
        this.limits = limits;
        this.workRemaining = limits.generationWork();
        this.pathsRemaining = limits.generationPaths();
    }

    /** 为一张投影表开始计费，原生投影和注入扩展使用同一游标。 */
    public Table startTable() {
        return new Table();
    }

    /** 本代已消费的访问、规则引用和输出额度。 */
    public long workSpent() {
        return limits.generationWork() - workRemaining;
    }

    /** 本代用于额外获取路径说明的额度。 */
    public long pathsSpent() {
        return limits.generationPaths() - pathsRemaining;
    }

    /** 计费拒绝时记录受到影响的处理阶段。 */
    public enum Stage {
        VISIT(Gap.TABLE_VISIT_BUDGET, Gap.GENERATION_VISIT_BUDGET),
        // 每条路径按逻辑展开的长度计费，池命中不改变覆盖缺口和截断顺序。
        RULE_REFERENCES(Gap.TABLE_COPY_BUDGET, Gap.GENERATION_COPY_BUDGET),
        OUTPUT(Gap.TABLE_OUTPUT_BUDGET, Gap.GENERATION_OUTPUT_BUDGET);

        private final Gap tableGap;
        private final Gap generationGap;

        Stage(Gap tableGap, Gap generationGap) {
            this.tableGap = tableGap;
            this.generationGap = generationGap;
        }
    }

    /** 当前表的消费状态，发生关键工作缺口后停止继续遍历其投影事件。 */
    public final class Table {
        private final EnumSet<Gap> gaps = EnumSet.noneOf(Gap.class);
        private long work = limits.tableWork();
        private long paths = limits.tablePaths();
        private boolean stopped;

        private Table() {}

        /**
         * 申请关键工作额度。超额时记录该阶段的覆盖缺口，并停止当前表的后续关键工作。
         *
         * @param stage 即将执行的投影阶段
         * @param units 非负工作量
         * @return 当前表尚未停止且每表和整代额度都足以支付时返回 {@code true}
         */
        public boolean spend(Stage stage, long units) {
            if (stopped) return false;
            if (units > work) gaps.add(stage.tableGap);
            if (units > workRemaining) gaps.add(stage.generationGap);
            if (units > work || units > workRemaining) {
                stopped = true;
                return false;
            }
            work -= units;
            workRemaining -= units;
            return true;
        }

        /**
         * 申请额外来源路径的说明额度。超额时记录路径缺口，仍允许当前表继续处理候选。
         *
         * @param units 非负路径工作量
         * @return 每表和整代路径额度都足以支付时返回 {@code true}
         */
        public boolean spendExtraPath(long units) {
            if (units > paths) gaps.add(Gap.TABLE_PATH_BUDGET);
            if (units > pathsRemaining) gaps.add(Gap.GENERATION_PATH_BUDGET);
            if (units > paths || units > pathsRemaining) return false;
            paths -= units;
            pathsRemaining -= units;
            return true;
        }

        /** 进入子表前校验深度，允许同层的后续健康分支继续。 */
        public boolean enterReference(int depth) {
            if (depth <= limits.depth()) return true;
            gaps.add(Gap.REFERENCE_DEPTH);
            return false;
        }

        boolean stopped() {
            return stopped;
        }

        /** 归集当前表在预算阶段产生的覆盖缺口。 */
        public ProjectionCoverage coverage() {
            return gaps.isEmpty() ? ProjectionCoverage.COMPLETE : new ProjectionCoverage(gaps);
        }
    }
}
