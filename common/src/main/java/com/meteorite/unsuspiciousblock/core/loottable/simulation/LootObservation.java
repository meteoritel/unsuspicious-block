package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 可在同一次抽取中比较的原始观测。 */
final class LootObservation {
    private LootObservation() {}

    enum Stage { RAW_CALLBACK, CALL_OUTPUT, NATIVE_LIST, FINAL_LIST }

    record Source(List<LootCallSite> path, @Nullable String group) {
        Source {
            path = List.copyOf(path);
        }
    }

    record Target(@Nullable ResourceLocation item, @Nullable LootResultSignature signature,
                  @Nullable LootCallSite source, @Nullable String group, boolean acceptsEmpty) {
        static final Target NONEMPTY = new Target(null, null, null, null, false);
        static final Target CALLBACK = new Target(null, null, null, null, true);

        static Target item(ResourceLocation item) {
            return new Target(item, null, null, null, false);
        }

        static Target signature(LootResultSignature signature) {
            return new Target(signature.itemId(), signature, null, null, false);
        }
    }

    record Atom(Stage stage, List<LootCallSite> path, Target target) {
        Atom {
            path = List.copyOf(path);
        }
    }

    record Query(Set<Atom> atoms) {
        Query {
            atoms = Set.copyOf(atoms);
        }
    }

    record Cause(UnknownReason reason, Stage stage, List<LootCallSite> path, String operation) {
        Cause {
            path = List.copyOf(path);
        }
    }

    record Result(Map<Set<Atom>, Bounds> unions, Map<ResourceLocation, Set<Source>> items,
                  Map<LootResultSignature, Set<Source>> signatures, Map<Atom, Set<Cause>> causes,
                  LootObservationInputs.ReadValues reads) {
        Result {
            unions = Map.copyOf(unions);
            items = copySets(items);
            signatures = copySets(signatures);
            causes = copySets(causes);
        }

        Bounds at(Atom atom) {
            return union(Set.of(atom));
        }

        Bounds union(Set<Atom> atoms) {
            if (atoms.isEmpty()) return Bounds.ZERO;
            var observed = unions.get(atoms);
            if (observed != null) return observed;
            // 未展开的联合观测仍可由相同数据的边际概率界定。
            return atoms.stream().map(atom -> unions.getOrDefault(Set.of(atom),
                    Bounds.unknown(UnknownReason.BUDGET_EXHAUSTED))).reduce(Bounds.ZERO, Bounds::conservativeUnion);
        }

        private static <K, V> Map<K, Set<V>> copySets(Map<K, Set<V>> values) {
            var immutable = new LinkedHashMap<K, Set<V>>();
            values.forEach((key, set) -> immutable.put(key, Set.copyOf(set)));
            return Map.copyOf(immutable);
        }
    }
}
