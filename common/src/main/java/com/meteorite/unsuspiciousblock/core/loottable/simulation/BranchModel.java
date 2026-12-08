package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.List;

/** 显式声明分支的选择关系，供列表求值和抽样共享。 */
public sealed interface BranchModel {
    /** 按声明顺序读取分支，供目录分配稳定位置。 */
    List<RuleBranch> branches();

    /** 单次最多命中一个分支，各可同时满足前提的分支与无动作质量共用同一个概率单位。 */
    record Exclusive(List<RuleBranch> branches, double noOpMass) implements BranchModel {
        public Exclusive {
            branches = List.copyOf(branches);
            TriggerSpec.validateProbability(noOpMass);
        }
    }

    /** 按顺序执行，每一步读取上一步交付的列表。 */
    record Sequential(List<RuleBranch> steps) implements BranchModel {
        public Sequential { steps = List.copyOf(steps); }
        public List<RuleBranch> branches() { return steps; }
    }
}
