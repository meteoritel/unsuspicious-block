package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;

import java.util.Map;

record Bounds(double lower, double upper, UnknownReason reason, IntervalProof proof, boolean estimated, boolean marginal) {
    Bounds(double lower, double upper, UnknownReason reason, IntervalProof proof, boolean estimated) {
        this(lower, upper, reason, proof, estimated, false);
    }

    enum IntervalProof { NONE, CONDITION, ENVIRONMENT, REMOVAL }

    static final Bounds ZERO = new Bounds(0, 0, null);
    static final Bounds ONE = new Bounds(1, 1, null);

    Bounds(double lower, double upper, UnknownReason reason) {
        this(lower, upper, reason, IntervalProof.NONE);
    }

    Bounds(double lower, double upper, UnknownReason reason, IntervalProof proof) {
        this(lower, upper, reason, proof, false);
    }

    static Bounds mass(double value) { return new Bounds(value, value, null); }

    static Bounds chance(Gate gate) {
        return new Bounds(gate.lower(), gate.chance(), gate.reason(), IntervalProof.NONE, gate.estimated(), gate.marginal());
    }

    boolean impossible() { return upper == 0 && !estimated; }

    Bounds withEstimate(boolean dependency) {
        return dependency && !estimated ? new Bounds(lower, upper, reason, proof, true, marginal) : this;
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

    Probability.Evidence evidence() {
        double minimum = LootProbabilityMath.clamp(lower);
        if (lower == upper) {
            return estimated ? new Probability.Estimated(minimum, minimum) : new Probability.Exact(minimum);
        }
        double maximum = LootProbabilityMath.clamp(upper);
        if (minimum < maximum && (minimum > 0 || maximum < 1)) {
            if (reason == UnknownReason.UNMODELED_MODIFIER) return new Probability.Interval(minimum, maximum, reason);
            if (estimated && proof != IntervalProof.NONE) return new Probability.Estimated(minimum, maximum);
            return new Probability.Interval(minimum, maximum, evidenceReason());
        }
        return Probability.unknown(reason == UnknownReason.UNMODELED_MODIFIER ? reason : evidenceReason());
    }

    UnknownReason evidenceReason() {
        return proof == IntervalProof.ENVIRONMENT ? UnknownReason.ENVIRONMENT_RANGE : reason;
    }

    boolean hasRange() { return lower < upper; }

    Bounds scale(double value) {
        return value == 0 ? ZERO : new Bounds(lower * value, upper * value, reason, proof, estimated, marginal);
    }

    Bounds divide(double value) {
        return new Bounds(lower / value, upper / value, reason, proof, estimated, marginal);
    }

    Bounds plus(Bounds other) {
        return new Bounds(lower + other.lower, upper + other.upper, cause(other), mergeProof(other), estimated || other.estimated, marginal || other.marginal);
    }

    Bounds union(Bounds other) {
        if (marginal && other.marginal) return conservativeUnion(other);
        if (equals(ONE) || other.equals(ONE)) return ONE;
        return new Bounds(LootProbabilityMath.union(lower, other.lower), LootProbabilityMath.union(upper, other.upper),
                cause(other), mergeProof(other), estimated || other.estimated, marginal || other.marginal);
    }

    Bounds conservativeUnion(Bounds other) {
        if (impossible()) return other;
        if (other.impossible()) return this;
        if (equals(ONE) || other.equals(ONE)) return ONE;
        return new Bounds(Math.max(lower, other.lower), Math.min(1, upper + other.upper), cause(other),
                IntervalProof.NONE, estimated || other.estimated, marginal || other.marginal);
    }

    Bounds repeat(Map<Integer, Double> rolls) {
        double low = 0;
        double high = 0;
        for (var count : rolls.entrySet()) {
            if (marginal && count.getKey() > 1) {
                low += count.getValue() * LootProbabilityMath.clamp(lower);
                high += count.getValue() * Math.min(1, upper * count.getKey());
                continue;
            }
            low += count.getValue() * LootProbabilityMath.repeat(LootProbabilityMath.clamp(lower), count.getKey());
            high += count.getValue() * LootProbabilityMath.repeat(LootProbabilityMath.clamp(upper), count.getKey());
        }
        boolean positiveRoll = rolls.keySet().stream().anyMatch(count -> count > 0);
        return new Bounds(low, high, reason, proof, estimated && positiveRoll, marginal && positiveRoll);
    }

    Bounds envelope(Bounds other, UnknownReason cause) {
        return new Bounds(Math.min(lower, other.lower), Math.max(upper, other.upper),
                UnknownReason.limitingCause(cause, cause(other)), IntervalProof.NONE,
                estimated || other.estimated, marginal || other.marginal);
    }

    Bounds acrossCondition(Bounds other) {
        if (equals(other)) return this;
        var coverage = lower == upper && other.lower == other.upper ? IntervalProof.CONDITION : mergeProof(other);
        return new Bounds(Math.min(lower, other.lower), Math.max(upper, other.upper),
                UnknownReason.limitingCause(cause(other), UnknownReason.BOUNDED_TRIGGER), coverage, estimated || other.estimated, marginal || other.marginal);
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
        return new Bounds(low, high, cause(other), proof, estimated || other.estimated, marginal || other.marginal);
    }

    Bounds multiply(Gate gate) {
        if (gate.impossible() || impossible()) return ZERO;
        if (marginal && gate.marginal()) {
            return new Bounds(Math.max(0, lower + gate.lower() - 1), Math.min(upper, gate.chance()),
                    UnknownReason.BOUNDED_TRIGGER, IntervalProof.CONDITION, true, true);
        }
        if (gate.known()) return product(chance(gate));
        var chance = chance(gate);
        var coverage = lower == upper ? IntervalProof.CONDITION : proof;
        return new Bounds(lower * chance.lower, upper * chance.upper, cause(chance), coverage,
                estimated || gate.estimated(), marginal || gate.marginal());
    }

    Bounds product(Bounds other) {
        if (impossible() || other.impossible()) return ZERO;
        return new Bounds(lower * other.lower, upper * other.upper, cause(other),
                mergeProof(other), estimated || other.estimated, marginal || other.marginal);
    }

    Bounds complement() {
        return new Bounds(1 - upper, 1 - lower, reason, proof, estimated, marginal);
    }

    Bounds mix(Bounds after, Gate gate) {
        if (gate.impossible() || equals(after) && !estimated) return this;
        if (gate.equals(Gate.ALWAYS)) return after;
        if (gate.marginal() && (marginal || after.marginal)) {
            double low = Math.max(0, lower - gate.chance()) + Math.max(0, after.lower + gate.lower() - 1);
            double high = Math.min(upper, 1 - gate.lower()) + Math.min(after.upper, gate.chance());
            return new Bounds(low, Math.min(1, high), UnknownReason.BOUNDED_TRIGGER, IntervalProof.CONDITION, true, true);
        }
        double low = Math.min(mix(lower, after.lower, gate.lower()), mix(lower, after.lower, gate.chance()));
        double high = Math.max(mix(upper, after.upper, gate.lower()), mix(upper, after.upper, gate.chance()));
        var coverage = mergeProof(after);
        if (lower == upper && after.lower == after.upper) coverage = IntervalProof.CONDITION;
        return new Bounds(low, high, UnknownReason.limitingCause(cause(after), gate.reason()), coverage,
                estimated || after.estimated || gate.estimated(), marginal || after.marginal || gate.marginal());
    }

    private static double mix(double before, double after, double chance) {
        return before == after ? before : before + (after - before) * chance;
    }

    Bounds gateUnknown(double chance, UnknownReason cause) {
        return impossible() ? ZERO : new Bounds(0, Math.min(upper, chance),
                UnknownReason.limitingCause(cause, reason));
    }
}
