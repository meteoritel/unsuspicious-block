package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.nbt.CompoundTag;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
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

    /** 最终列表只依赖能产生或删除目标及前置列表测试读取的物品。 */
    static LootProgram replayOutput(LootProgram program, Query target) {
        Item targetItem = target.targetItem();
        var observed = new LinkedHashSet<Item>();
        if (targetItem != null) observed.add(targetItem);
        boolean observesAny = target.raw() || target.nonEmpty();
        var replayItems = new LinkedHashSet<>(observed);
        boolean replayReadsAny = observesAny;
        var retained = new ArrayList<LootProgram.Modifier>();
        for (var modifier : program.modifiers().reversed()) {
            if (!observesAny && !touches(modifier, observed) && !touchesGroup(modifier, target.group())) continue;
            retained.add(modifier);
            replayItems.addAll(observed);
            replayReadsAny |= observesAny;
            if (target.group() != null && modifier.paths().stream().anyMatch(effect -> effect.removedItem() != null)) {
                observesAny = true;
            }
            if (overwrites(modifier)) {
                observed.clear();
                observesAny = false;
            }
            for (var effect : modifier.paths()) {
                for (var test : effect.tests()) {
                    if (test.item() == null) observesAny = true;
                    else observed.add(test.item());
                }
            }
        }
        var root = observesAny ? program.root() : outputTable(program.root(), observed, false);
        var modifiers = observesAny || replayReadsAny || target.group() != null ? List.copyOf(retained.reversed())
                : retained.reversed().stream().map(modifier -> replayModifier(modifier, replayItems)).toList();
        return new LootProgram(root, modifiers, program.splitRoot());
    }

    private static LootProgram.Modifier replayModifier(LootProgram.Modifier modifier, Set<Item> observed) {
        var paths = new ArrayList<LootProgram.Effect>();
        for (var effect : modifier.paths()) {
            if (effect.operation() == LootProgram.Operation.REPLACE_IF_NONEMPTY || effect.draws().isEmpty()) {
                paths.add(effect);
                continue;
            }
            var calls = new ArrayList<LootProgram.Call>();
            for (var call : effect.draws()) {
                if (call.full()) {
                    calls.add(call);
                } else {
                    var table = outputTable(call.table(), observed, false);
                    if (!table.pools().isEmpty()) calls.add(new LootProgram.Call(call.site(), table, call.modifiers()));
                }
            }
            paths.add(new LootProgram.Effect(effect.gate(), effect.operation(), effect.items(), List.copyOf(calls),
                    effect.itemChance(), effect.tests(), effect.removedItem(), effect.injectionOwner(),
                    effect.unreadableCondition(), effect.possibleItems(),
                    effect.weightedDraws(), effect.causes(), effect.opaqueEffect()));
        }
        return modifier.withPaths(List.copyOf(paths));
    }

    private static boolean touchesGroup(LootProgram.Modifier modifier, @Nullable String source) {
        if (source == null) return false;
        return modifier.paths().stream().anyMatch(effect -> source.equals(effect.inlineSource())
                || effect.removedItem() != null || effect.operation() != LootProgram.Operation.APPEND
                && effect.operation() != LootProgram.Operation.UNKNOWN_APPEND);
    }

    private static LootProgram.Table outputTable(LootProgram.Table table, Set<Item> observed,
                                                 boolean changingIdentity) {
        if (observed.isEmpty()) return LootProgram.Table.EMPTY;
        var pools = new ArrayList<LootProgram.Pool>();
        boolean tableChangesIdentity = changingIdentity || changesIdentity(table.functions());
        for (var pool : table.pools()) {
            boolean poolChangesIdentity = tableChangesIdentity || changesIdentity(pool.functions());
            if (pool.opaque() || pool.entries().stream()
                    .anyMatch(entry -> produces(entry, observed, poolChangesIdentity))) {
                var entries = pool.entries().stream()
                        .map(entry -> replayEntry(entry, observed, poolChangesIdentity)).toList();
                pools.add(new LootProgram.Pool(pool.gate(), pool.rolls(), entries, pool.functions(), pool.opaque()));
            }
        }
        return new LootProgram.Table(List.copyOf(pools), table.functions(), table.address());
    }

    private static LootProgram.Entry replayEntry(LootProgram.Entry entry, Set<Item> observed, boolean changesIdentity) {
        var children = entry.children().stream().map(child -> replayEntry(child, observed, changesIdentity)).toList();
        var tickets = entry.tickets().stream().map(ticket -> {
            boolean changes = changesIdentity || changesIdentity(ticket.functions());
            var call = ticket.child();
            if (call != null && !call.full()) {
                call = new LootProgram.Call(call.site(), outputTable(call.table(), observed, changes), call.modifiers());
            }
            var items = changes ? ticket.items() : ticket.items().stream()
                    .filter(stack -> observed.contains(stack.getItem())).toList();
            var functions = items.isEmpty() && (call == null || call.table().pools().isEmpty() && !call.full())
                    ? List.<LootProgram.Function>of() : ticket.functions();
            return new LootProgram.Ticket(ticket.weight(), items, call, functions, ticket.opaqueOutput());
        }).toList();
        return new LootProgram.Entry(entry.gate(), entry.mode(), children, tickets);
    }

    private static boolean produces(LootProgram.Entry entry, Set<Item> observed, boolean changesIdentity) {
        if (entry.gate().equals(LootProgram.Gate.NEVER)) return false;
        if (entry.mode() == LootExpansion.OPAQUE) return true;
        for (var ticket : entry.tickets()) {
            boolean changes = changesIdentity || changesIdentity(ticket.functions());
            if (ticket.opaqueOutput() != null || ticket.items().stream()
                    .anyMatch(stack -> changes || observed.contains(stack.getItem()))) return true;
            var child = ticket.child();
            if (child != null && (child.full() || child.table().pools().stream().anyMatch(pool ->
                    pool.opaque() || pool.entries().stream().anyMatch(nested -> produces(nested, observed,
                            changes || changesIdentity(child.table().functions()) || changesIdentity(pool.functions())))))) {
                return true;
            }
        }
        return entry.children().stream().anyMatch(child -> produces(child, observed, changesIdentity));
    }

    private static boolean changesIdentity(List<LootProgram.Function> functions) {
        return functions.stream().anyMatch(function -> function.replacement() != null
                || function.effect().transfer() != null
                || function.group() != null && changesIdentity(function.group().steps())
                || function.uncertainty() != null && function.uncertainReplacement() != Items.AIR
                || function.input() instanceof CompoundTag input && LootNativeFunctions.SMELTING.equals(input.getString("kind")));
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
                    && touches(modifier, observedItems);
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
            boolean invokesReplacement = pool.functions().stream().anyMatch(function -> function.replacement() != null
                    && paths.stream().anyMatch(path -> path.getFirst().equals(function.replacement().site())));
            if (invokesReplacement) {
                pools.add(pool);
                continue;
            }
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
            var opaque = path.opaqueEffect();
            if (opaque != null && (!opaque.preservesInput() || observed.stream()
                    .map(BuiltInRegistries.ITEM::getKey).anyMatch(opaque.outputScope()::includes))) {
                return true;
            }
            if (!path.draws().isEmpty() || path.removedItem() != null && observed.contains(path.removedItem())
                    || path.operation() == LootProgram.Operation.REPLACE
                    || path.operation() == LootProgram.Operation.REPLACE_IF_NONEMPTY
                    || !Collections.disjoint(observed, path.possibleItems())) return true;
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

    record Evaluation(Map<Query, Bounds> probabilities, Map<Query, Set<LootObservation.Cause>> causes) {}

    Evaluation evaluate(Function<Query, Bounds> root,
                        Function<LootProgram.Effect, Function<Query, Bounds>> additions,
                        Function<LootProgram.Gate, LootProgram.Gate> resolveGate,
                        Function<LootProgram.Effect, Route<LootCallSite>> routes) {
        return evaluate(root, additions, resolveGate, routes, Map.of());
    }

    private Evaluation evaluate(Function<Query, Bounds> root,
                                Function<LootProgram.Effect, Function<Query, Bounds>> additions,
                                Function<LootProgram.Gate, LootProgram.Gate> resolveGate,
                                Function<LootProgram.Effect, Route<LootCallSite>> routes,
                                Map<Query, Set<LootObservation.Cause>> rootCauses) {
        Map<Query, Bounds> before = new HashMap<>();
        var causes = rootCauses;
        for (Query query : needed.getFirst()) before.put(query, root.apply(query));
        for (int index = 0; index < modifiers.size(); index++) {
            var step = modifiers.get(index);
            var choices = selections.get(index);
            var outer = resolveGate.apply(step.outer());
            var sequence = sequences.get(index);
            var sequential = sequence == null || outer.impossible() ? null
                    : sequence.evaluate(before::get, additions, resolveGate, routes, causes);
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
                    var proof = previous.proof();
                    boolean estimated = previous.estimated();
                    reasons.addAll(causes.getOrDefault(query, Set.of()));
                    for (int arm = 0; arm < choices.size(); arm++) {
                        var effect = step.paths().get(arm);
                        var selection = choices.get(arm);
                        var selected = selection.mass(before);
                        if (selected.impossible()) continue;
                        var gate = resolveGate.apply(effect.gate()).and(outer);
                        if (gate.impossible()) continue;
                        if (effect.opaqueEffect() instanceof RuleEffect.OpaqueEffect opaque) {
                            var survival = survives(effect, query);
                            double mass = Math.min(gate.chance(), Math.min(selected.upper(), 1 - step.noOpMass()));
                            double loss = selection.difference(before, query, survival).upper();
                            double gain = query.acceptsOpaqueOutput(opaque.outputScope(), routes.apply(effect))
                                    ? selection.difference(before, null, query).upper() : 0;
                            low -= Math.min(mass, loss);
                            high += Math.min(mass, gain);
                            if (mass > 0 && (loss > 0 || gain > 0)) {
                                var cause = UnknownReason.limitingCause(gate.reason(), step.opaqueReason());
                                reason = UnknownReason.limitingCause(reason, cause);
                                proof = Bounds.IntervalProof.NONE;
                                addCause(reasons, step, query, cause);
                            }
                            continue;
                        }
                        var surviving = survives(effect, query);
                        var extra = extras.get(arm);
                        var added = extra.apply(query);
                        var replacement = switch (effect.operation()) {
                            case REPLACE_IF_NONEMPTY -> extra.apply(Query.RAW);
                            case UNKNOWN -> Bounds.unknown(UnknownReason.UNSUPPORTED_EXECUTION);
                            default -> Bounds.ONE;
                        };
                        var loss = selection.difference(before, query, surviving).product(replacement);
                        var gain = selection.difference(before, null, surviving).product(added);
                        if (loss.impossible() && gain.impossible()) continue;
                        estimated |= loss.estimated() || gain.estimated() || gate.estimated();
                        reason = UnknownReason.limitingCause(reason, loss.cause(gain));
                        reason = UnknownReason.limitingCause(reason, gate.reason());
                        reasons.addAll(causes.getOrDefault(surviving, Set.of()));
                        addCause(reasons, step, query, loss.reason());
                        addCause(reasons, step, query, gain.reason());
                        addCause(reasons, step, query, gate.reason());
                        effect.causes().forEach(cause -> addCause(reasons, step, query, cause));
                        boolean disjointTransfer = step.disjoint() && (gate.known() || gate.conditionRange());
                        if (disjointTransfer && choices.size() == 1 && surviving.equals(query)) {
                            var afterAppend = selection.append(before, query, added.multiply(gate));
                            low = afterAppend.lower();
                            high = afterAppend.upper();
                            proof = afterAppend.proof();
                            estimated = afterAppend.estimated();
                        } else if (disjointTransfer && choices.size() == 1 && effect.tests().isEmpty()
                                && (effect.operation() == LootProgram.Operation.REPLACE
                                || effect.operation() == LootProgram.Operation.REMOVE_ITEM)) {
                            var survivingBounds = before.getOrDefault(surviving, Bounds.ZERO);
                            var after = survivingBounds.union(added);
                            var mixed = previous.mix(after, gate);
                            low = mixed.lower();
                            high = mixed.upper();
                            proof = mixed.proof();
                            estimated = mixed.estimated();
                        } else if (disjointTransfer) {
                            proof = Bounds.IntervalProof.NONE;
                            double minimum = gain.lower() - loss.upper();
                            double maximum = gain.upper() - loss.lower();
                            low += Math.min(gate.lower() * minimum, gate.chance() * minimum);
                            high += Math.max(gate.lower() * maximum, gate.chance() * maximum);
                        } else if (gate.known()) {
                            proof = Bounds.IntervalProof.NONE;
                            low -= gate.chance() * loss.upper();
                            high += gate.chance() * gain.upper();
                        } else {
                            proof = Bounds.IntervalProof.NONE;
                            // 重叠分支与未绑定门控各自贡献损失及新增事件的上界。
                            low -= Math.min(loss.upper(), gate.chance());
                            high += Math.min(gain.upper(), gate.chance());
                        }
                    }
                    result = bounds(low, high, reason, proof).withEstimate(estimated);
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
        if (effect.opaqueEffect() != null) {
            return effect.opaqueEffect().preservesInput() ? query : query.persistent();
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

    private static Bounds bounds(double lower, double upper, @Nullable UnknownReason reason) {
        return bounds(lower, upper, reason, Bounds.IntervalProof.NONE);
    }

    private static Bounds bounds(double lower, double upper, @Nullable UnknownReason reason, Bounds.IntervalProof proof) {
        double low = LootProbabilityMath.clamp(lower);
        double high = Math.max(low, LootProbabilityMath.clamp(upper));
        return new Bounds(low, high, reason, proof);
    }

    /** 仅查询终表时，无条件整体替换切断前缀。未知读写和嵌套调用保留完整链。 */
    static int firstOutputModifier(List<LootProgram.Modifier> modifiers) {
        int first = -1;
        for (int index = modifiers.size() - 1; index >= 0; index--) {
            var modifier = modifiers.get(index);
            for (var path : modifier.paths()) {
                if (path.opaqueEffect() != null || !path.draws().isEmpty()) return -1;
            }
            if (first < 0 && overwrites(modifier)) first = index;
        }
        return first;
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

        Bounds mass(Map<Query, Bounds> probabilities) {
            return measure(probabilities, expression(null));
        }

        Bounds difference(Map<Query, Bounds> probabilities, @Nullable Query whole, Query subset) {
            if (Objects.equals(whole, subset)) return Bounds.ZERO;
            Map<Query, Double> difference = expression(whole);
            expression(subset).forEach((query, coefficient) -> difference.merge(query, -coefficient, Double::sum));
            return measure(probabilities, difference);
        }

        Bounds append(Map<Query, Bounds> probabilities, Query observed, Bounds added) {
            Map<Query, Double> missing = expression(null);
            expression(observed).forEach((query, coefficient) -> missing.merge(query, -coefficient, Double::sum));
            Bounds lower = appendAt(probabilities, observed, missing, added.lower());
            Bounds upper = appendAt(probabilities, observed, missing, added.upper());
            var proof = lower.mergeProof(upper);
            if (added.hasRange() && proof == Bounds.IntervalProof.NONE
                    && !lower.hasRange() && !upper.hasRange()) proof = added.proof();
            return new Bounds(lower.lower(), upper.upper(),
                    UnknownReason.limitingCause(lower.cause(upper), added.reason()), proof,
                    lower.estimated() || upper.estimated() || added.estimated() && !measure(probabilities, missing).impossible());
        }

        private static Bounds appendAt(Map<Query, Bounds> probabilities, Query observed,
                                       Map<Query, Double> missing, double chance) {
            Map<Query, Double> updated = new LinkedHashMap<>();
            updated.put(observed, 1.0);
            missing.forEach((query, coefficient) -> updated.merge(query, coefficient * chance, Double::sum));
            return measure(probabilities, updated);
        }

        private Map<Query, Double> expression(@Nullable Query observed) {
            Map<Query, Double> expression = new LinkedHashMap<>();
            if (Query.NONE.equals(observed)) return expression;
            for (var term : terms.entrySet()) {
                Query forbidden = term.getKey();
                double sign = term.getValue();
                Query union = observed == null ? null : observed.withTests(forbidden);
                expression.merge(union, sign, Double::sum);
                if (!forbidden.equals(Query.NONE)) expression.merge(forbidden, -sign, Double::sum);
            }
            return expression;
        }

        private static Bounds measure(Map<Query, Bounds> probabilities, Map<Query, Double> expression) {
            double low = 0;
            double high = 0;
            UnknownReason reason = null;
            var coverage = Bounds.ZERO;
            for (var term : expression.entrySet()) {
                double coefficient = term.getValue();
                if (coefficient == 0) continue;
                Query query = term.getKey();
                Bounds probability = query == null ? Bounds.ONE : probabilities.getOrDefault(query, Bounds.ZERO);
                low += coefficient * (coefficient > 0 ? probability.lower() : probability.upper());
                high += coefficient * (coefficient > 0 ? probability.upper() : probability.lower());
                reason = UnknownReason.limitingCause(reason, probability.reason());
                coverage = coverage.plus(probability.scale(Math.abs(coefficient)));
            }
            return bounds(low, high, reason, coverage.proof()).withEstimate(coverage.estimated());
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
            if (includesItemTest(test.item())) return this;
            var union = new LinkedHashSet<>(items);
            union.add(test.item());
            return new Query(signature, origin, entrance, Set.copyOf(union), raw, excluded, group, identity, nonEmpty);
        }

        Query withTests(Query testUnion) {
            if (testUnion.raw()) return entrance == null ? RAW
                    : new Query(null, null, entrance, Set.of(), true, Set.of(), null);
            var union = new LinkedHashSet<>(items);
            for (var item : testUnion.items()) {
                if (!includesItemTest(item)) union.add(item);
            }
            return items.equals(union) ? this : new Query(signature, origin, entrance, Set.copyOf(union), raw, excluded, group, identity, nonEmpty);
        }

        private boolean includesItemTest(Item item) {
            return items.contains(item) || !excluded.contains(item)
                    && (raw || nonEmpty || identity == item && origin == null);
        }

        @Nullable Item targetItem() {
            if (signature == null) return identity;
            var itemId = Objects.requireNonNull(LootResultSignature.fromStoredKey(signature)).itemId();
            return BuiltInRegistries.ITEM.get(itemId);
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

        boolean acceptsOpaqueOutput(ItemScope scope, Route<LootCallSite> produced) {
            for (var item : items) {
                if (scope.includes(BuiltInRegistries.ITEM.getKey(item))) {
                    return true;
                }
            }
            if (raw || nonEmpty || group != null && group.equals(produced.inlineSource())) {
                return !(scope instanceof ItemScope.Items(var outputs))
                        || outputs.stream().anyMatch(id -> !excluded.contains(BuiltInRegistries.ITEM.get(id)));
            }
            if (origin != null && (!Objects.equals(origin.site(), produced.child())
                    || !Objects.equals(origin.inlineSource(), produced.inlineSource()))) {
                return false;
            }
            if (signature != null) {
                var targetSignature = Objects.requireNonNull(LootResultSignature.fromStoredKey(signature));
                if (!Objects.equals(targetSignature.similarInjectionSource(), produced.similarInjectionSource())) {
                    return false;
                }
            }
            var target = targetItem();
            return target != null && !excluded.contains(target) && scope.includes(BuiltInRegistries.ITEM.getKey(target));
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
