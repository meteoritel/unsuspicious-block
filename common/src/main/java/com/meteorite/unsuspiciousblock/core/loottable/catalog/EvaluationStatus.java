package com.meteorite.unsuspiciousblock.core.loottable.catalog;

/** 当前表输入的计算状态。已完成的输入可以没有数值证据。 */
public enum EvaluationStatus {
    PENDING,
    COMPLETE,
    FAILED,
    UNAVAILABLE
}
