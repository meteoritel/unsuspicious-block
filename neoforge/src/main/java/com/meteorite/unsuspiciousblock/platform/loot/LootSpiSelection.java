package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Entry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Layer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 快照已按来源排序。每层先完成实例筛选，唯一适用时才调用绑定器。 */
record LootSpiSelection<T, R>(@Nullable Entry<T> owner, @Nullable R value, @Nullable Problem problem,
                              List<Binding> bindings) {
    enum Problem { CONFLICT, FAILED }

    record Attempt<R>(@Nullable R value, @Nullable String reason) {}

    List<Binding> ownerDecision(String decision, String reason) {
        return bindings.stream().map(binding -> binding.decision().equals("selected")
                ? new Binding(binding.kind(), binding.source(), decision, binding.layer(), binding.semanticVersion(), reason)
                : binding).toList();
    }

    static <T, R> LootSpiSelection<T, R> select(List<Entry<T>> entries, Layer lastLayer,
                                                Function<T, String> unsupported,
                                                Function<Entry<T>, Attempt<R>> bind) {
        var trace = new ArrayList<Binding>(entries.size());
        int start = 0;
        while (start < entries.size()) {
            var layer = entries.get(start).layer();
            if (layer.compareTo(lastLayer) > 0) {
                return finish(entries, trace, null, null, null, "below_public_spi:" + lastLayer.id());
            }
            int end = start + 1;
            while (end < entries.size() && entries.get(end).layer() == layer) {
                end++;
            }
            var group = entries.subList(start, end);
            var screening = screen(group, unsupported);
            if (screening.problem != null) {
                trace.addAll(screening.bindings());
                return finish(entries, trace, null, null, screening.problem, "stopped_at:" + layer.id());
            }
            var candidate = screening.owner;
            if (candidate == null) {
                trace.addAll(screening.bindings());
                start = end;
                continue;
            }

            Attempt<R> attempt;
            try {
                attempt = bind.apply(candidate);
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                screening.record(candidate, "failed", failure.toString());
                trace.addAll(screening.bindings());
                return finish(entries, trace, null, null, Problem.FAILED, "binding_failed:" + layer.id());
            }
            boolean selected = attempt.value() != null;
            screening.record(candidate, selected ? "selected" : "declined", attempt.reason());
            trace.addAll(screening.bindings());
            if (selected) {
                return finish(entries, trace, candidate, attempt.value(), null, "owned_by:" + layer.id());
            }
            start = end;
        }
        return new LootSpiSelection<>(null, null, null, List.copyOf(trace));
    }

    private static <T, R> LootSpiSelection<T, R> finish(List<Entry<T>> entries, List<Binding> trace,
                                                        @Nullable Entry<T> owner, @Nullable R value,
                                                        @Nullable Problem problem, String reason) {
        for (int index = trace.size(); index < entries.size(); index++) {
            trace.add(entries.get(index).binding("superseded", reason));
        }
        return new LootSpiSelection<>(owner, value, problem, List.copyOf(trace));
    }

    private static <T> Screening<T> screen(List<Entry<T>> group, Function<T, String> unsupported) {
        var screening = new Screening<>(group);
        Map<String, Class<?>> implementations = new HashMap<>();
        var applicable = new ArrayList<Entry<T>>();
        var collisions = new LinkedHashSet<String>();
        for (var entry : group) {
            var target = entry.target();
            var implementation = entry.provider().getClass();
            var previous = implementations.putIfAbsent(target.sourceId(), implementation);
            if (previous != null && previous != implementation) {
                collisions.add(target.sourceId());
            }
            try {
                String reason = ModVersionRange.mismatch(target.typeId().getNamespace(), target.modVersionRange(), null);
                if (reason == null) {
                    reason = unsupported.apply(entry.provider());
                }
                if (reason == null) {
                    applicable.add(entry);
                } else {
                    screening.record(entry, "not_applicable", reason);
                }
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                screening.problem = Problem.FAILED;
                screening.record(entry, "failed", failure.toString());
                for (var peer : group) {
                    screening.decisions.putIfAbsent(peer, peer.binding("superseded", "screening_failed:" + target.sourceId()));
                }
                return screening;
            }
        }
        if (!collisions.isEmpty() || applicable.size() > 1) {
            screening.problem = Problem.CONFLICT;
            String reason = collisions.isEmpty() ? "multiple_applicable" : "duplicate_source_id:" + String.join(",", collisions);
            for (var entry : group) {
                if (!screening.decisions.containsKey(entry) || collisions.contains(entry.target().sourceId())) {
                    screening.record(entry, "conflict", reason + ":" + entry.provider().getClass().getName());
                }
            }
        } else if (!applicable.isEmpty()) {
            screening.owner = applicable.getFirst();
        }
        return screening;
    }

    private static final class Screening<T> {
        private final List<Entry<T>> group;
        private final Map<Entry<T>, Binding> decisions = new IdentityHashMap<>();
        private @Nullable Entry<T> owner;
        private @Nullable Problem problem;

        private Screening(List<Entry<T>> group) {
            this.group = group;
        }

        private void record(Entry<T> entry, String decision, @Nullable String reason) {
            decisions.put(entry, entry.binding(decision, reason));
        }

        private List<Binding> bindings() {
            return group.stream().map(decisions::get).toList();
        }
    }
}
