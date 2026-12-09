package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** 把有序列表操作需要的联合事件归约到原始表上的并集观测。 */
final class LootListProjection {
    private static final int MAX_QUERIES = 4096;
    private static final int MAX_TRANSFERS = 65536;
    private final List<LootProgram.Modifier> modifiers;
    private final List<List<Selection>> selections;
    private final List<Set<Query>> needed;
    private final Map<Integer, LootListProjection> sequences = new HashMap<>();
    private final Set<Query> observations = new LinkedHashSet<>();
    private final long transfers;

    LootListProjection(List<LootProgram.Modifier> modifiers, Set<Query> goals) {
        this.modifiers = modifiers;
        this.selections = modifiers.stream().map(modifier -> modifier.paths().stream()
                .map(path -> Selection.of(path.tests())).toList()).toList();
        this.needed = new ArrayList<>(Collections.nCopies(modifiers.size() + 1, Set.of()));
        Set<Query> suffix = goals;
        long transfers = 0;
        for (int index = modifiers.size() - 1; index >= 0; index--) {
            var step = modifiers.get(index);
            var before = new LinkedHashSet<Query>();
            if (step.sequential() && step.paths().size() > 1) {
                var sequence = new LootListProjection(step.paths().stream().map(step::step).toList(), suffix);
                sequences.put(index, sequence);
                before.addAll(sequence.needed.getFirst());
                before.addAll(suffix);
                observations.addAll(sequence.observations());
                transfers += sequence.transfers;
            } else if (overwrites(step)) {
                for (Query query : suffix) before.add(query.persistent());
            } else {
                before.addAll(suffix);
                for (int arm = 0; arm < step.paths().size(); arm++) {
                    var effect = step.paths().get(arm);
                    var selection = selections.get(index).get(arm);
                    selection.require(null, before);
                    for (Query query : suffix) {
                        selection.require(query, before);
                        var surviving = survives(effect, query);
                        selection.require(surviving, before);
                    }
                    transfers += (long) (suffix.size() + 1) * selection.terms().size();
                    if (transfers > MAX_TRANSFERS || before.size() > MAX_QUERIES) throw new LimitExceeded();
                }
            }
            this.needed.set(index + 1, suffix);
            this.observations.addAll(before);
            this.observations.addAll(suffix);
            transfers += suffix.size() + before.size();
            if (observations.size() > MAX_QUERIES || transfers > MAX_TRANSFERS) throw new LimitExceeded();
            suffix = before;
        }
        this.needed.set(0, suffix);
        this.transfers = transfers;
    }

    Set<Query> observations() {
        return this.observations;
    }

    /** 排除不会改变目标或后续列表观测的不透明追加。 */
    static Sampling sampling(LootProgram program) {
        List<LootProgram.Modifier> retained = new ArrayList<>();
        Set<Item> affectedItems = new LinkedHashSet<>();
        Set<String> affectedGroups = new LinkedHashSet<>();
        boolean openItems = false;
        var observedItems = new LinkedHashSet<Item>();
        boolean observesAny = false;
        for (var modifier : program.modifiers().reversed()) {
            if (requiresSampling(modifier) || observesAny || touches(modifier, observedItems)) {
                retained.add(modifier);
                if (overwrites(modifier)) {
                    observedItems.clear();
                    observesAny = false;
                }
                for (var path : modifier.paths()) {
                    for (var test : path.tests()) {
                        if (test.item() == null) observesAny = true;
                        else observedItems.add(test.item());
                    }
                }
                continue;
            }
            for (var path : modifier.paths()) {
                openItems |= path.opaqueMutation() == RuleEffect.OpaqueMutationKind.APPEND_ONLY
                        || path.operation() == LootProgram.Operation.UNKNOWN_APPEND;
                if (path.inlineSource() != null) affectedGroups.add(path.inlineSource());
                affectedItems.addAll(path.possibleItems());
                for (var draw : path.weightedDraws()) {
                    for (var choice : draw.choices()) {
                        choice.items().forEach(stack -> affectedItems.add(stack.getItem()));
                    }
                }
                for (ItemStack item : path.items()) {
                    if (!item.isEmpty()) affectedItems.add(item.getItem());
                }
            }
        }
        if (retained.size() == program.modifiers().size())
            return new Sampling(program, true, false, Set.of(), Set.of());
        return new Sampling(new LootProgram(program.root(), List.copyOf(retained.reversed()), program.splitRoot()), false, openItems,
                Set.copyOf(affectedItems), Set.copyOf(affectedGroups));
    }

    /** 入口历史在调用的位置结束，之后的列表规则不参与该观测。 */
    static LootProgram replayCalls(LootProgram program, Set<List<LootCallSite>> paths) {
        int lastStage = -1;
        for (int index = 0; index < program.modifiers().size(); index++) {
            for (var effect : program.modifiers().get(index).paths()) {
                for (var draw : effect.draws()) {
                    if (paths.stream().anyMatch(path -> path.getFirst().equals(draw.site()))) lastStage = index;
                }
            }
        }
        if (lastStage == -1) return new LootProgram(historyTable(program.root(), paths), List.of(), false);

        var retained = new ArrayList<LootProgram.Modifier>();
        var observedItems = new LinkedHashSet<Item>();
        boolean observesAny = false;
        for (int index = lastStage; index >= 0; index--) {
            var modifier = program.modifiers().get(index);
            boolean invokesTarget = modifier.paths().stream().flatMap(effect -> effect.draws().stream())
                    .anyMatch(draw -> paths.stream().anyMatch(path -> path.getFirst().equals(draw.site())));
            boolean changesList = observesAny || !observedItems.isEmpty()
                    && (requiresSampling(modifier) || touches(modifier, observedItems));
            if (!invokesTarget && !changesList) continue;
            retained.add(modifier);
            if (overwrites(modifier)) {
                observedItems.clear();
                observesAny = false;
            }
            for (var effect : modifier.paths()) {
                for (var test : effect.tests()) {
                    if (test.item() == null) observesAny = true;
                    else observedItems.add(test.item());
                }
            }
        }
        boolean readsNativeList = observesAny || !observedItems.isEmpty();
        var root = readsNativeList ? program.root() : historyTable(program.root(), paths);
        return new LootProgram(root, List.copyOf(retained.reversed()), readsNativeList && program.splitRoot());
    }

    private static LootProgram.Table historyTable(LootProgram.Table table, Set<List<LootCallSite>> paths) {
        var pools = new ArrayList<LootProgram.Pool>();
        for (var pool : table.pools()) {
            var entries = pool.entries().stream().map(entry -> historyEntry(entry, paths)).toList();
            if (entries.stream().noneMatch(LootListProjection::invokesHistory)) continue;
            pools.add(new LootProgram.Pool(pool.gate(), pool.rolls(), entries, List.of(), pool.opaque()));
        }
        return new LootProgram.Table(List.copyOf(pools), List.of(), table.address());
    }

    private static LootProgram.Entry historyEntry(LootProgram.Entry entry, Set<List<LootCallSite>> paths) {
        var entries = entry.children().stream().map(child -> historyEntry(child, paths)).toList();
        var tickets = entry.tickets().stream().map(ticket -> new LootProgram.Ticket(ticket.weight(), List.of(),
                historyCall(ticket.child(), paths), List.of(), ticket.opaqueOutput())).toList();
        return new LootProgram.Entry(entry.gate(), entry.mode(), entries, tickets);
    }

    private static @Nullable LootProgram.Call historyCall(@Nullable LootProgram.Call call, Set<List<LootCallSite>> paths) {
        if (call == null) return null;
        var site = call.site();
        var remaining = new LinkedHashSet<List<LootCallSite>>();
        if (site == null) {
            remaining.addAll(paths);
        } else {
            for (var path : paths) {
                if (!site.equals(path.getFirst())) continue;
                if (path.size() == 1) return call;
                remaining.add(path.subList(1, path.size()));
            }
        }
        if (remaining.isEmpty()) return null;
        var table = historyTable(call.table(), remaining);
        return table.pools().isEmpty() ? null : new LootProgram.Call(site, table, call.modifiers());
    }

    private static boolean invokesHistory(LootProgram.Entry entry) {
        return entry.tickets().stream().anyMatch(ticket -> ticket.child() != null)
                || entry.children().stream().anyMatch(LootListProjection::invokesHistory);
    }

    private static boolean touches(LootProgram.Modifier modifier, Set<Item> observed) {
        if (observed.isEmpty()) return false;
        for (var path : modifier.paths()) {
            if (path.opaqueMutation() != null || path.operation().opaque()) return true;
            if (!Collections.disjoint(observed, path.possibleItems())) return true;
            for (var stack : path.items()) {
                if (observed.contains(stack.getItem())) return true;
            }
            for (var draw : path.weightedDraws()) {
                for (var choice : draw.choices()) {
                    if (choice.items().stream().anyMatch(stack -> observed.contains(stack.getItem()))) return true;
                }
            }
        }
        return false;
    }

    private static boolean requiresSampling(LootProgram.Modifier modifier) {
        boolean unsupported = !modifier.outer().known();
        for (var path : modifier.paths()) {
            if (!path.draws().isEmpty() || modifier.sequential() && !path.tests().isEmpty()) return true;
            if (path.opaqueMutation() != null && path.opaqueMutation() != RuleEffect.OpaqueMutationKind.APPEND_ONLY) return true;
            switch (path.operation()) {
                case APPEND, UNKNOWN_APPEND -> {}
                default -> { return true; }
            }
            unsupported |= !path.gate().known() || path.operation().opaque();
        }
        return !unsupported;
    }

    record Sampling(LootProgram program, boolean complete, boolean openItems, Set<Item> affectedItems,
                    Set<String> affectedGroups) {
        boolean item(Probability.Evidence evidence, Item item) {
            return needsSample(evidence) && !openItems && !affectedItems.contains(item);
        }

        boolean group(Probability.Evidence evidence, String source) {
            return needsSample(evidence) && !affectedGroups.contains(source);
        }

        private static boolean needsSample(Probability.Evidence evidence) {
            return evidence instanceof Probability.Unknown;
        }
    }

    record Evaluation(Map<Query, Bounds> probabilities, Map<Query, Set<LootObservation.Cause>> causes) {}

    Evaluation evaluate(Function<Query, Bounds> root,
                        Function<LootProgram.Effect, Function<Query, Bounds>> additions,
                        Function<LootProgram.Gate, LootProgram.Gate> resolveGate,
                        Function<LootProgram.Effect, Origin> origins) {
        return evaluate(root, additions, resolveGate, origins, Map.of());
    }

    private Evaluation evaluate(Function<Query, Bounds> root,
                                Function<LootProgram.Effect, Function<Query, Bounds>> additions,
                                Function<LootProgram.Gate, LootProgram.Gate> resolveGate,
                                Function<LootProgram.Effect, Origin> origins,
                                Map<Query, Set<LootObservation.Cause>> rootCauses) {
        Map<Query, Bounds> before = new HashMap<>();
        var causes = rootCauses;
        for (Query query : needed.getFirst()) before.put(query, root.apply(query));
        for (int index = 0; index < modifiers.size(); index++) {
            var step = modifiers.get(index);
            var choices = selections.get(index);
            var outer = resolveGate.apply(step.outer());
            var sequence = sequences.get(index);
            var sequential = sequence == null || outer.chance() == 0 ? null
                    : sequence.evaluate(before::get, additions, resolveGate, origins, causes);
            var extras = sequence == null ? step.paths().stream().map(additions).toList() : List.<Function<Query, Bounds>>of();
            var next = new HashMap<Query, Bounds>();
            var nextCauses = new HashMap<Query, Set<LootObservation.Cause>>();
            for (Query query : needed.get(index + 1)) {
                Bounds previous = before.getOrDefault(query, Bounds.ZERO);
                Bounds result;
                var reasons = new LinkedHashSet<LootObservation.Cause>();
                if (sequence != null) {
                    if (sequential == null) {
                        result = previous;
                        reasons.addAll(causes.getOrDefault(query, Set.of()));
                    } else {
                        var after = sequential.probabilities().get(query);
                        if (outer.known() || outer.conditionRange()) {
                            result = previous.mix(after, outer);
                        } else {
                            result = bounds(Math.clamp(after.lower(), previous.lower() - outer.chance(), previous.lower()),
                                    Math.clamp(after.upper(), previous.upper(), previous.upper() + outer.chance()),
                                    UnknownReason.limitingCause(previous.cause(after), outer.reason()));
                        }
                        reasons.addAll(causes.getOrDefault(query, Set.of()));
                        reasons.addAll(sequential.causes().getOrDefault(query, Set.of()));
                        if (!result.equals(previous)) addCause(reasons, step, query, outer.reason());
                    }
                } else if (overwrites(step)) {
                    var persistent = before.get(query.persistent());
                    var added = extras.getFirst().apply(query);
                    result = persistent.union(added);
                    reasons.addAll(causes.getOrDefault(query.persistent(), Set.of()));
                    addCause(reasons, step, query, added.reason());
                } else {
                    double low = previous.lower();
                    double high = previous.upper();
                    UnknownReason reason = previous.reason();
                    reasons.addAll(causes.getOrDefault(query, Set.of()));
                    for (int arm = 0; arm < choices.size(); arm++) {
                        var effect = step.paths().get(arm);
                        var selection = choices.get(arm);
                        var selected = selection.mass(before, null);
                        if (selected.upper() == 0) continue;
                        var gate = resolveGate.apply(effect.gate()).and(outer);
                        if (gate.chance() == 0) continue;
                        if (effect.opaqueMutation() != null) {
                            var survival = survives(effect, query);
                            double mass = Math.min(gate.chance(), Math.min(selected.upper(), 1 - step.noOpMass()));
                            double loss = survival.equals(query) ? 0
                                    : Math.max(0, selection.mass(before, query).upper() - selection.mass(before, survival).lower());
                            double gain = query.acceptsOpaqueOutput(origins.apply(effect))
                                    ? Math.max(0, selected.upper() - selection.mass(before, query).lower()) : 0;
                            low -= Math.min(mass, loss);
                            high += Math.min(mass, gain);
                            if (mass > 0 && (loss > 0 || gain > 0)) {
                                var cause = gate.reason() == null ? UnknownReason.UNSUPPORTED_EXECUTION : gate.reason();
                                reason = UnknownReason.limitingCause(reason, cause);
                                addCause(reasons, step, query, cause);
                            }
                            continue;
                        }
                        var surviving = survives(effect, query);
                        var retained = selection.mass(before, surviving);
                        var present = selection.mass(before, query);
                        var extra = extras.get(arm);
                        var added = extra.apply(query);
                        var replacement = switch (effect.operation()) {
                            case REPLACE_IF_NONEMPTY -> extra.apply(Query.RAW);
                            case UNKNOWN -> Bounds.unknown(UnknownReason.UNSUPPORTED_EXECUTION);
                            default -> Bounds.ONE;
                        };
                        var loss = surviving.equals(query) ? Bounds.ZERO : product(difference(present, retained), replacement);
                        var gain = product(difference(selected, retained), added);
                        if (loss.upper() == 0 && gain.upper() == 0) continue;
                        reason = UnknownReason.limitingCause(reason, loss.cause(gain));
                        reason = UnknownReason.limitingCause(reason, gate.reason());
                        reasons.addAll(causes.getOrDefault(surviving, Set.of()));
                        addCause(reasons, step, query, loss.reason());
                        addCause(reasons, step, query, gain.reason());
                        addCause(reasons, step, query, gate.reason());
                        effect.causes().forEach(cause -> addCause(reasons, step, query, cause));
                        boolean disjointTransfer = step.disjoint() && (gate.known() || gate.conditionRange());
                        if (disjointTransfer && choices.size() == 1 && selected.lower() == 1 && surviving.equals(query)) {
                            // 原列表命中与缺失互为补事件，追加时共用同一个前序概率端点。
                            var afterAppend = previous.union(added.multiply(gate));
                            low = afterAppend.lower();
                            high = afterAppend.upper();
                        } else if (disjointTransfer) {
                            double minimum = gain.lower() - loss.upper();
                            double maximum = gain.upper() - loss.lower();
                            low += Math.min(gate.lower() * minimum, gate.chance() * minimum);
                            high += Math.max(gate.lower() * maximum, gate.chance() * maximum);
                        } else if (gate.known()) {
                            low -= gate.chance() * loss.upper();
                            high += gate.chance() * gain.upper();
                        } else {
                            // 重叠分支与未绑定门控各自贡献损失及新增事件的上界。
                            low -= Math.min(loss.upper(), gate.chance());
                            high += Math.min(gain.upper(), gate.chance());
                        }
                    }
                    result = bounds(low, high, reason);
                }
                next.put(query, result);
                if (result.reason() != null && !reasons.isEmpty()) nextCauses.put(query, Set.copyOf(reasons));
            }
            before = next;
            causes = nextCauses;
        }
        return new Evaluation(before, causes);
    }

    private static Query survives(LootProgram.Effect effect, Query query) {
        if (effect.opaqueMutation() != null) {
            return effect.opaqueMutation() == RuleEffect.OpaqueMutationKind.APPEND_ONLY ? query : query.persistent();
        }
        return switch (effect.operation()) {
            case REPLACE, REPLACE_IF_NONEMPTY, UNKNOWN_REPLACE, UNKNOWN -> query.persistent();
            case REMOVE_ITEM -> query.without(Objects.requireNonNull(effect.removedItem()));
            default -> effect.removedItem() == null ? query : query.without(effect.removedItem());
        };
    }

    private static void addCause(Set<LootObservation.Cause> causes, LootProgram.Modifier modifier,
                                 Query query, @Nullable UnknownReason reason) {
        if (reason == null) return;
        var entrance = query.entrance();
        if (entrance == null) {
            causes.add(new LootObservation.Cause(reason, LootObservation.Stage.FINAL_LIST, List.of(), modifier.diagnostic()));
        } else {
            for (var path : entrance.paths()) {
                causes.add(new LootObservation.Cause(reason, LootObservation.Stage.CALL_OUTPUT, path, modifier.diagnostic()));
            }
        }
    }

    private static Bounds difference(Bounds whole, Bounds subset) {
        return bounds(whole.lower() - subset.upper(), whole.upper() - subset.lower(), whole.cause(subset));
    }

    private static Bounds product(Bounds first, Bounds second) {
        return bounds(first.lower() * second.lower(), first.upper() * second.upper(), first.cause(second));
    }

    private static Bounds bounds(double lower, double upper, @Nullable UnknownReason reason) {
        double low = LootProbabilityMath.clamp(lower);
        double high = Math.max(low, LootProbabilityMath.clamp(upper));
        return new Bounds(low, high, reason);
    }

    private static boolean overwrites(LootProgram.Modifier step) {
        if (step.paths().size() != 1 || step.noOpMass() != 0 || step.readsList()
                || !step.outer().equals(LootProgram.Gate.ALWAYS)) return false;
        var path = step.paths().getFirst();
        return path.operation() == LootProgram.Operation.REPLACE && path.gate().equals(LootProgram.Gate.ALWAYS);
    }

    /** 用容斥把列表路径上的合取归约为同一加权池已支持的并集观测。 */
    private record Selection(Map<Query, Integer> terms) {
        static Selection of(List<InputTest> tests) {
            var absence = Query.NONE;
            for (var test : tests) if (!test.present()) absence = absence.with(test);
            Map<Query, Integer> terms = new LinkedHashMap<>();
            terms.put(absence, 1);
            for (var test : tests) {
                if (!test.present()) continue;
                Map<Query, Integer> next = new LinkedHashMap<>(terms);
                terms.forEach((query, sign) -> next.merge(query.with(test), -sign, Integer::sum));
                next.values().removeIf(sign -> sign == 0);
                if (next.size() > MAX_QUERIES) throw new LimitExceeded();
                terms = next;
            }
            return new Selection(terms);
        }

        void require(@Nullable Query query, Set<Query> needed) {
            for (Query forbidden : terms.keySet()) {
                if (!forbidden.equals(Query.NONE)) needed.add(forbidden);
                if (query != null) needed.add(query.withTests(forbidden));
            }
        }

        Bounds mass(Map<Query, Bounds> probabilities, @Nullable Query observed) {
            if (Query.NONE.equals(observed)) return Bounds.ZERO;
            double low = 0;
            double high = 0;
            UnknownReason reason = null;
            for (var term : terms.entrySet()) {
                Query forbidden = term.getKey();
                Bounds probability = observed == null ? Bounds.ONE : probabilities.get(observed);
                if (!forbidden.equals(Query.NONE)) {
                    Bounds whole = observed == null ? Bounds.ONE : probabilities.get(observed.withTests(forbidden));
                    probability = difference(whole, probabilities.get(forbidden));
                }
                int sign = term.getValue();
                low += sign * (sign > 0 ? probability.lower() : probability.upper());
                high += sign * (sign > 0 ? probability.upper() : probability.lower());
                reason = UnknownReason.limitingCause(reason, probability.reason());
            }
            return bounds(low, high, reason);
        }
    }

    record Origin(@Nullable LootCallSite site, @Nullable String inlineSource) {}

    record Entrance(ResourceLocation target, @Nullable LootCallSite site, Set<List<LootCallSite>> paths) {
        Entrance(ResourceLocation target, @Nullable LootCallSite site) {
            this(target, site, Set.of());
        }

        boolean matches(List<LootCallSite> path, @Nullable LootCallSite displayed) {
            if (!paths.isEmpty()) return paths.contains(path);
            return displayed != null && displayed.target().equals(target) && (site == null || site.equals(displayed));
        }
    }

    record Query(@Nullable String signature, @Nullable Origin origin, @Nullable Entrance entrance,
                 Set<Item> items, boolean raw, Set<Item> excluded, @Nullable String group, @Nullable Item identity,
                 boolean nonEmpty) {
        static final Query NONE = new Query(null, null, null, Set.of(), false, Set.of(), null);
        static final Query RAW = new Query(null, null, null, Set.of(), true, Set.of(), null);
        static final Query NONEMPTY = new Query(null, null, null, Set.of(), false, Set.of(), null, null, true);

        Query(@Nullable String signature, @Nullable Origin origin, @Nullable Entrance entrance,
              Set<Item> items, boolean raw, Set<Item> excluded, @Nullable String group, @Nullable Item identity) {
            this(signature, origin, entrance, items, raw, excluded, group, identity, false);
        }

        Query(@Nullable String signature, @Nullable Origin origin, @Nullable Entrance entrance,
              Set<Item> items, boolean raw, Set<Item> excluded, @Nullable String group) {
            this(signature, origin, entrance, items, raw, excluded, group, null);
        }

        static Query signature(String signature) {
            return signature(signature, null);
        }

        static Query signature(String signature, @Nullable Origin origin) {
            return new Query(signature, origin, null, Set.of(), false, Set.of(), null);
        }

        static Query identity(Item item, @Nullable Origin origin) {
            return new Query(null, origin, null, Set.of(), false, Set.of(), null, item);
        }

        static Query entrance(ResourceLocation target, @Nullable LootCallSite site) {
            return new Query(null, null, new Entrance(target, site), Set.of(), false, Set.of(), null);
        }

        static Query entrances(ResourceLocation target, Set<List<LootCallSite>> paths) {
            return new Query(null, null, new Entrance(target, null, paths), Set.of(), false, Set.of(), null);
        }

        static Query group(String source) {
            return new Query(null, null, null, Set.of(), false, Set.of(), source);
        }

        Query with(InputTest test) {
            if (test.item() == null) return RAW;
            if (items.contains(test.item()) || raw && !excluded.contains(test.item())) return this;
            var union = new LinkedHashSet<>(items);
            union.add(test.item());
            return new Query(signature, origin, entrance, Set.copyOf(union), raw, excluded, group, identity, nonEmpty);
        }

        Query withTests(Query testUnion) {
            if (testUnion.raw()) return entrance == null ? RAW
                    : new Query(null, null, entrance, Set.of(), true, Set.of(), null);
            if (testUnion.items().isEmpty() || raw && Collections.disjoint(testUnion.items(), excluded)) return this;
            var union = new LinkedHashSet<>(items);
            union.addAll(testUnion.items());
            return items.equals(union) ? this : new Query(signature, origin, entrance, Set.copyOf(union), raw, excluded, group, identity, nonEmpty);
        }

        Query without(Item item) {
            Set<Item> retained = items;
            if (items.contains(item)) {
                var filtered = new LinkedHashSet<>(items);
                filtered.remove(item);
                retained = Set.copyOf(filtered);
            }
            if (identity == item) {
                return new Query(signature, null, entrance, retained, raw, excluded, group);
            }
            if ((!raw && !nonEmpty && signature == null && group == null) || excluded.contains(item)) {
                return new Query(signature, origin, entrance, retained, raw, excluded, group, identity, nonEmpty);
            }
            var rejected = new LinkedHashSet<>(excluded);
            rejected.add(item);
            return new Query(signature, origin, entrance, retained, raw, Set.copyOf(rejected), group, identity, nonEmpty);
        }

        boolean acceptsOpaqueOutput(Origin produced) {
            if (raw || nonEmpty || !items.isEmpty()) return true;
            if (group != null) return group.equals(produced.inlineSource());
            return (signature != null || identity != null) && (origin == null || origin.equals(produced));
        }

        Query persistent() {
            return entrance == null ? NONE : new Query(null, null, entrance, Set.of(), false, Set.of(), null);
        }

        boolean synthetic() {
            return !items.isEmpty() || !excluded.isEmpty() || entrance != null && raw;
        }

        boolean matches(Item item, @Nullable String key, @Nullable LootCallSite site, @Nullable String sourceGroup,
                        boolean empty) {
            return items.contains(item) || !excluded.contains(item) && (raw || !empty
                    && (nonEmpty || group != null && group.equals(sourceGroup)
                    || (identity == item || signature != null && signature.equals(key))
                    && (origin == null || Objects.equals(origin.site(), site)
                    && Objects.equals(origin.inlineSource(), sourceGroup))));
        }
    }

    static final class LimitExceeded extends RuntimeException {}
}
