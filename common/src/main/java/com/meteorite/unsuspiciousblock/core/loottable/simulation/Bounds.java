package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;

import java.util.Map;

record Bounds(double lower, double upper, UnknownReason reason, IntervalProof proof) {
    enum IntervalProof { NONE, CONDITION, ENVIRONMENT, REMOVAL }

    static final Bounds ZERO = new Bounds(0, 0, null);
    static final Bounds ONE = new Bounds(1, 1, null);

    Bounds(double lower, double upper, UnknownReason reason) {
        this(lower, upper, reason, IntervalProof.NONE);
    }

    static Bounds unknown(UnknownReason reason) { return new Bounds(0, 1, reason); }

    Bounds {
        if (lower == upper) {
            reason = null;
            proof = IntervalProof.NONE;
        } else if (reason == null && proof != IntervalProof.ENVIRONMENT) {
            reason = UnknownReason.UNSUPPORTED_EXECUTION;
        }
    }

    UnknownReason cause(Bounds other) {
        return UnknownReason.limitingCause(reason, other.reason);
    }

    IntervalProof mergeProof(Bounds other) {
        if (lower == upper) return other.proof;
        if (other.lower == other.upper) return proof;
        if (proof == IntervalProof.NONE || other.proof == IntervalProof.NONE) return IntervalProof.NONE;
        if (proof == IntervalProof.REMOVAL || other.proof == IntervalProof.REMOVAL) return IntervalProof.REMOVAL;
        return proof == other.proof ? proof : IntervalProof.ENVIRONMENT;
    }

    Probability.Evidence evidence(boolean all) {
        double minimum = LootProbabilityMath.clamp(lower);
        if (lower == upper) return new Probability.Exact(minimum);

        double maximum = LootProbabilityMath.clamp(upper);
        if (minimum < maximum && (minimum > 0 || maximum < 1) && allowsInterval(all)) {
            return new Probability.Interval(minimum, maximum, evidenceReason());
        }
        return Probability.unknown(evidenceReason());
    }

    private boolean allowsInterval(boolean all) {
        return switch (proof) {
            case CONDITION, ENVIRONMENT -> true;
            case REMOVAL -> all;
            case NONE -> reason == UnknownReason.WORLD_FACT || reason == UnknownReason.BOUNDED_TRIGGER
                    || reason == UnknownReason.UNSUPPORTED_EXECUTION || reason == UnknownReason.BUDGET_EXHAUSTED;
        };
    }

    UnknownReason evidenceReason() {
        return proof == IntervalProof.ENVIRONMENT ? UnknownReason.ENVIRONMENT_RANGE : reason;
    }

    boolean needsReference() { return lower < upper && proof != IntervalProof.CONDITION; }

    Bounds scale(double value) {
        return value == 0 ? ZERO : new Bounds(lower * value, upper * value, reason, proof);
    }

    Bounds divide(double value) {
        return new Bounds(lower / value, upper / value, reason, proof);
    }

    Bounds plus(Bounds other) {
        return new Bounds(lower + other.lower, upper + other.upper, cause(other), mergeProof(other));
    }

    Bounds union(Bounds other) {
        return new Bounds(LootProbabilityMath.union(lower, other.lower), LootProbabilityMath.union(upper, other.upper),
                cause(other), mergeProof(other));
    }

    Bounds conservativeUnion(Bounds other) {
        if (upper == 0) return other;
        if (other.upper == 0) return this;
        return new Bounds(Math.max(lower, other.lower), Math.min(1, upper + other.upper), cause(other));
    }

    Bounds repeat(Map<Integer, Double> rolls) {
        double low = 0;
        double high = 0;
        for (var count : rolls.entrySet()) {
            low += count.getValue() * LootProbabilityMath.repeat(LootProbabilityMath.clamp(lower), count.getKey());
            high += count.getValue() * LootProbabilityMath.repeat(LootProbabilityMath.clamp(upper), count.getKey());
        }
        return new Bounds(low, high, reason, proof);
    }

    Bounds envelope(Bounds other, UnknownReason cause) {
        return new Bounds(Math.min(lower, other.lower), Math.max(upper, other.upper),
                UnknownReason.limitingCause(cause, cause(other)));
    }

    Bounds acrossCondition(Bounds other) {
        if (equals(other)) return this;
        var coverage = lower == upper && other.lower == other.upper ? IntervalProof.CONDITION : mergeProof(other);
        return new Bounds(Math.min(lower, other.lower), Math.max(upper, other.upper),
                UnknownReason.limitingCause(cause(other), UnknownReason.BOUNDED_TRIGGER), coverage);
    }

    Bounds across(Bounds other) {
        if (equals(other)) return this;
        double low = Math.min(lower, other.lower);
        double high = Math.max(upper, other.upper);
        var proof = mergeProof(other);
        boolean differentBounds = lower != other.lower || upper != other.upper;
        boolean bothExact = lower == upper && other.lower == other.upper;
        if (differentBounds && proof != IntervalProof.REMOVAL && (bothExact || proof != IntervalProof.NONE)) {
            proof = IntervalProof.ENVIRONMENT;
        }
        // 地点汇总口径由 proof 标识，保留原始原因供后续合并时判断事实或执行缺口。
        return new Bounds(low, high, cause(other), proof);
    }

    Bounds multiply(Gate gate) {
        if (gate.known()) return scale(gate.chance());
        return new Bounds(lower * gate.lower(), upper * gate.chance(), cause(new Bounds(
                gate.lower(), gate.chance(), gate.reason())), withCondition());
    }

    Bounds mix(Bounds after, Gate gate) {
        double low = Math.min(mix(lower, after.lower, gate.lower()), mix(lower, after.lower, gate.chance()));
        double high = Math.max(mix(upper, after.upper, gate.lower()), mix(upper, after.upper, gate.chance()));
        var proof = mergeProof(after);
        if (lower == upper && after.lower == after.upper) proof = IntervalProof.CONDITION;
        return new Bounds(low, high, UnknownReason.limitingCause(cause(after), gate.reason()), proof);
    }

    private IntervalProof withCondition() {
        return lower == upper ? IntervalProof.CONDITION : proof;
    }

    private static double mix(double before, double after, double chance) {
        return before == after ? before : before + (after - before) * chance;
    }

    Bounds possible(UnknownReason cause) { return upper == 0 ? ZERO : unknown(cause); }
    Bounds gateUnknown(double chance, UnknownReason cause) {
        return upper == 0 ? ZERO : new Bounds(0, Math.min(upper, chance),
                UnknownReason.limitingCause(cause, reason));
    }
}
