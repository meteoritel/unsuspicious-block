package com.meteorite.unsuspiciousblock.core.loottable.simulation;

/** 当代条件提供方的准入结果，只有获准分支携带可执行契约。 */
public sealed interface ConditionAdmission {
    /** 禁止原生试探的原因。 */
    enum Blocked implements ConditionAdmission {
        STATIC, COMPOSITE, UNDECLARED, DENIED, CONFLICT, FAILED, UNTRUSTED
    }

    /** 经服务端确认的单个提供方与语义版本。 */
    record Allowed(String source, String version, ConditionSampling contract) implements ConditionAdmission {}
}
