package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Candidate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.DeclaredPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Diagnostic;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Path;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.PathNotes;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableIds;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TablePrefix;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Trigger;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.WeightedChoice;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.WeightedDraw;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.DynamicOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemEntityPropertyCondition;
import net.minecraft.world.level.storage.loot.predicates.TimeCheck;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** 将数据包语义一次绑定到活跃 GLM 的已验证 Codec 字段。 */
final class NeoForgeLootRuleDeclarations {
    private static final int MAX_BRANCHES = 8;
    private static final int MAX_PATHS = 32;
    private static final int MAX_IDS = 256;
    private static final int QUANTIFIED_SCHEMA = 4;
    private static final String ARCHAEOLOGY_PREFIX = "archaeology/";
    private static final Pattern KEY = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    private final MinecraftServer server;
    private final Map<ResourceLocation, Patch> patches;
    private final Set<ResourceLocation> registeredTables;
    private final Map<ResourceLocation, String> conflicts = new HashMap<>();

    NeoForgeLootRuleDeclarations(MinecraftServer server) {
        this.server = server;
        this.registeredTables = Set.copyOf(server.reloadableRegistries().getKeys(Registries.LOOT_TABLE));
        this.patches = RuleDataPacks.load(server.getResourceManager(), "loot_modifier_rules",
                "target_modifier", true, Set.of(1, 2, 3, QUANTIFIED_SCHEMA), NeoForgeLootRuleDeclarations::parse,
                conflicts::put);
    }

    LootModifierRule complete(LootModifierRule compiled, IGlobalLootModifier modifier, Set<ResourceLocation> analysisScope) {
        ResourceLocation id = compiled.id();
        Patch patch = patches.get(id);
        if (patch == null) {
            String conflict = conflicts.get(id);
            return conflict == null ? compiled : diagnostic(compiled, id, conflict);
        }
        if (patch.version() != null) {
            String version = ModList.get().getModContainerById(id.getNamespace())
                    .map(container -> container.getModInfo().getVersion().toString()).orElse("unavailable");
            if (!patch.version().equals(version)) return diagnostic(compiled, patch.file(),
                    "version " + version + " does not match " + patch.version());
        }
        LootModifierRule completed = compiled;
        try {
            var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
            var encoded = IGlobalLootModifier.DIRECT_CODEC.encodeStart(ops, modifier).getOrThrow().getAsJsonObject();
            if (!patch.type().equals(ResourceLocation.parse(string(encoded, "type")))) {
                throw new IllegalArgumentException("Codec type does not match the declaration");
            }
            completed = bindOuterConditions(compiled, patch, encoded, ops);
            if (!patch.branches().isEmpty()) {
                if (modifier instanceof LootModifier && modifier.getClass()
                        .getMethod("apply", ObjectArrayList.class, LootContext.class).getDeclaringClass() == LootModifier.class) {
                    var diagnostics = new ArrayList<>(completed.diagnostics());
                    var declared = bindPaths(id, patch, encoded, diagnostics);
                    completed = completeRegions(completed, declared, patch, analysisScope, ops, diagnostics);
                } else {
                    completed = diagnostic(completed, patch.file(), "execution branches require the original outer conditions");
                }
            }
            completed = bindInlineConditions(completed, patch, analysisScope, ops);
            var entries = patch.candidates();
            if (entries == null) return completed;
            var bound = readCandidates(patch.file(), entries, analysisScope, ops);
            if (bound.isEmpty()) return completed;
            var candidates = new ArrayList<>(completed.candidates());
            candidates.addAll(bound);
            return new LootModifierRule(id, completed.conditions(), completed.paths(), completed.analysis(), candidates,
                    completed.partition(), completed.diagnostics(), completed.declarations());
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return diagnostic(completed, patch.file(), failure.getMessage() != null
                    ? failure.getMessage() : failure.getClass().getSimpleName());
        }
    }

    private static LootModifierRule diagnostic(LootModifierRule rule, ResourceLocation file, String reason) {
        reportBinding(file, rule.id().toString(), reason);
        var diagnostics = new ArrayList<>(rule.diagnostics());
        diagnostics.add(new LootModifierRule.Diagnostic("declaration", reason, file.toString(), List.of()));
        return new LootModifierRule(rule.id(), rule.conditions(), rule.paths(), rule.analysis(), rule.candidates(),
                rule.partition(), diagnostics, rule.declarations());
    }

    private LootModifierRule bindOuterConditions(LootModifierRule rule, Patch patch, JsonObject encoded,
                                                  DynamicOps<JsonElement> ops) {
        if (patch.bindings().isEmpty()) return rule;
        var conditions = new ArrayList<>(rule.conditions());
        for (var binding : patch.bindings()) {
            if (binding.conditionType() == null) continue;
            try {
                var registered = BuiltInRegistries.LOOT_CONDITION_TYPE.getOptional(binding.conditionType())
                        .orElseThrow(() -> new IllegalArgumentException("Unknown condition type: " + binding.conditionType()));
                var matching = new ArrayList<Integer>();
                for (int index = 0; index < conditions.size(); index++) {
                    var original = conditions.get(index);
                    if (original.getType() != registered
                            || NeoForgeLootProbabilityRules.tableCondition(original) != null
                            || NeoForgeLootProbabilityRules.configurationChance(original) != null
                            || LootConditionHandlers.get(binding.conditionType()) != null) continue;
                    if (binding.matches() != null) {
                        var raw = LootItemCondition.DIRECT_CODEC.encodeStart(ops, original).getOrThrow();
                        if (!binding.matches().equals(raw)) continue;
                    }
                    matching.add(index);
                }
                if (matching.size() != 1) throw new IllegalArgumentException("Condition binding requires exactly one unresolved outer condition");
                JsonElement value = binding.predicateFromCodec() == null ? binding.predicate()
                        : binding.predicateFromCodec().single(encoded);
                conditions.set(matching.getFirst(), readPredicate(ops, value));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(patch.file(), binding.id(), failure.getMessage());
            }
        }
        return conditions.equals(rule.conditions()) ? rule : new LootModifierRule(rule.id(), conditions, rule.paths(),
                "bytecode + declarative condition", rule.candidates(), rule.partition(), rule.diagnostics(), rule.declarations());
    }

    private LootModifierRule bindInlineConditions(LootModifierRule rule, Patch patch, Set<ResourceLocation> tables,
                                                  DynamicOps<JsonElement> ops) {
        var paths = rule.paths();
        Map<Path, Path> originals = new IdentityHashMap<>();
        paths.forEach(path -> originals.put(path, path));
        for (var binding : patch.bindings()) {
            if (binding.conditionType() != null) continue;
            try {
                TableTarget target = bindTable(Objects.requireNonNull(binding.tables()), new JsonObject());
                var scope = target instanceof TablePrefix(var prefix) && prefix.isEmpty()
                        ? List.<TableTest>of() : List.of(new TableTest(target, true));
                var selector = new Path(List.of(), List.of(), Operation.UNKNOWN, 1, List.of(), null, null,
                        List.of(), scope, Trigger.WORLD_FACT, PathNotes.DEFAULT);
                var candidates = paths.stream().filter(path -> path.trigger() != Trigger.INDEPENDENT
                        && matchesEffect(path, binding.effect())).toList();
                if (candidates.isEmpty()) continue;
                if (binding.completesTrigger() && ambiguous(candidates, selector, tables, ops, rule.partition(), originals))
                    throw new IllegalArgumentException("The inline condition matches multiple intersecting unresolved branches");
                var requirement = binding.equipment();
                if (requirement != null && BuiltInRegistries.ITEM.getOptional(requirement.item())
                        .map(ItemStack::new).filter(stack -> !stack.isEmpty()).isEmpty()) {
                    throw new IllegalArgumentException("Unknown equipment item: " + requirement.item());
                }
                var equipment = requirement;
                if (requirement != null && candidates.stream().filter(candidate -> tables.stream()
                        .anyMatch(table -> inScope(selector, table) && inScope(candidate, table)))
                        .anyMatch(candidate -> !selectsPlayer(candidate, requirement.role()))) {
                    reportBinding(patch.file(), binding.id(), "Equipment lookup requires a proven player role");
                    equipment = null;
                }
                var result = new ArrayList<Path>();
                for (var path : paths) {
                    if (!candidates.contains(path)) {
                        result.add(path);
                        continue;
                    }
                    var split = new ArrayList<Path>();
                    var matched = intersect(path, selector, tables, ops, split);
                    if (matched != null) split.add(bindInline(rule.id(), matched, binding, equipment, ops));
                    for (var segment : split) {
                        originals.put(segment, originals.get(path));
                        result.add(segment);
                    }
                }
                if (result.size() > Math.max(MAX_PATHS, paths.size()))
                    throw new IllegalArgumentException("Condition bindings exceed the path budget");
                paths = List.copyOf(result);
            } catch (IllegalArgumentException | IllegalStateException failure) {
                rule = diagnostic(rule, patch.file(), binding.id() + ": " + failure.getMessage());
            }
        }
        return paths.equals(rule.paths()) ? rule : new LootModifierRule(rule.id(), rule.conditions(), paths,
                "bytecode + declarative condition", rule.candidates(), retainedPartition(rule, paths, originals), rule.diagnostics(), rule.declarations());
    }

    private static LootModifierRule.Partition retainedPartition(LootModifierRule rule, List<Path> paths,
                                                                Map<Path, Path> originals) {
        Map<Path, List<LootModifierRule.RandomSpan>> spans = new IdentityHashMap<>();
        rule.partition().arms().forEach(arm -> spans.put(arm.path(), arm.random()));
        var arms = new ArrayList<LootModifierRule.Arm>();
        var retained = Collections.newSetFromMap(new IdentityHashMap<Path, Boolean>());
        boolean covered = rule.partition().covered() && paths.size() == rule.paths().size();
        for (var path : paths) {
            Path original = originals.get(path);
            var random = spans.get(original);
            if (random != null) arms.add(new LootModifierRule.Arm(path, random));
            covered &= original != null && retained.add(original)
                    && path.chance() == original.chance() && path.trigger() == original.trigger()
                    && path.tests().equals(original.tests()) && path.conditions().equals(original.conditions())
                    && path.tables().equals(original.tables()) && path.parameters().equals(original.parameters());
        }
        return new LootModifierRule.Partition(rule.partition().terminals(), arms, covered);
    }

    private static boolean ambiguous(List<Path> paths, Path selector, Collection<ResourceLocation> tables,
                                     DynamicOps<JsonElement> ops, LootModifierRule.Partition partition,
                                     Map<Path, Path> originals) {
        for (int first = 0; first < paths.size(); first++) {
            Path a = paths.get(first);
            for (int second = first + 1; second < paths.size(); second++) {
                Path b = paths.get(second);
                if (partition.disjoint(originals.get(a), originals.get(b))) continue;
                if (intersects(a, b, selector, tables, ops)) return true;
            }
        }
        return false;
    }

    private static boolean intersects(Path a, Path b, Path selector, Collection<ResourceLocation> tables,
                                      DynamicOps<JsonElement> ops) {
        if (a.parameters().stream().anyMatch(test ->
                b.parameters().contains(new ParameterTest(test.parameter(), test.type(), !test.matches())))) return false;
        Set<ConditionIdentity> inverted = new LinkedHashSet<>();
        for (var condition : b.conditions()) inverted.add(ConditionIdentity.ofRaw(invert(condition), ops));
        if (a.conditions().stream().map(condition -> ConditionIdentity.ofRaw(condition, ops)).anyMatch(inverted::contains))
            return false;
        return tables.stream().anyMatch(table -> inScope(selector, table) && inScope(a, table) && inScope(b, table));
    }

    private static boolean matchesEffect(Path path, @Nullable String effect) {
        if ("clear".equals(effect)) return path.operation() == Operation.REPLACE && path.items().isEmpty()
                && path.identityItems().isEmpty() && path.draws().isEmpty() && path.indexedDraws().isEmpty() && path.weightedDraws().isEmpty();
        return "append".equals(effect) && (path.operation() == Operation.APPEND || path.operation() == Operation.UNKNOWN_APPEND);
    }

    private static boolean selectsPlayer(Path path, EquipmentRequirement.Role role) {
        boolean self = path.parameters().stream().anyMatch(test -> test.parameter() == LootContextParams.THIS_ENTITY
                && test.matches() && (test.type() == null || test.type().isAssignableFrom(ServerPlayer.class)));
        boolean attacker = path.parameters().stream().anyMatch(test -> test.parameter() == LootContextParams.ATTACKING_ENTITY
                && test.matches() && (test.type() == null || test.type().isAssignableFrom(ServerPlayer.class)));
        boolean selfUnavailable = path.parameters().stream().anyMatch(test -> test.parameter() == LootContextParams.THIS_ENTITY
                && !test.matches() && (test.type() == null || test.type().isAssignableFrom(ServerPlayer.class)));
        return switch (role) {
            case THIS_ENTITY -> self;
            case ATTACKING_ENTITY -> attacker;
            case THIS_THEN_ATTACKING -> self || selfUnavailable && attacker;
        };
    }

    private static Path bindInline(ResourceLocation rule, Path path, ConditionBinding binding,
                                   @Nullable EquipmentRequirement equipment, DynamicOps<JsonElement> ops) {
        List<LootItemCondition> guards = new ArrayList<>(path.conditions());
        if (binding.predicate() != null) guards.add(readPredicate(ops, binding.predicate()));
        List<LootConditionInfo> descriptions = new ArrayList<>(path.notes().conditions());
        if (binding.assumption() != null) {
            var condition = new LootConditionInfo(rule, Component.translatable(binding.assumption()), null)
                    .withIdentity(new ConditionIdentity(rule + "|assumption|" + binding.id() + "|" + binding.assumption(), true))
                    .withSemantics(new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.HYPOTHETICAL));
            descriptions.add(equipment == null ? condition : equipment.attach(condition));
        }
        return new Path(path.tests(), guards, path.operation(), path.chance(), path.items(), path.removedItem(),
                path.parameters(), path.tables(), binding.completesTrigger() ? Trigger.INDEPENDENT : path.trigger(),
                new PathNotes(path.notes().countsForCompletion(), descriptions), path.draws(), path.possibleItems(), path.identityItems(), path.indexedDraws(), path.weightedDraws());
    }

    private static LootItemCondition readPredicate(DynamicOps<JsonElement> ops, JsonElement value) {
        var parsed = LootItemCondition.DIRECT_CODEC.parse(ops, value).getOrThrow(IllegalArgumentException::new);
        if (!(parsed instanceof LocationCheck || parsed instanceof LootWorldCondition || parsed instanceof TimeCheck
                || parsed instanceof WeatherCheck || parsed instanceof LootItemEntityPropertyCondition
                || parsed instanceof LootItemBlockStatePropertyCondition)) {
            throw new IllegalArgumentException("Supplemental conditions require a supported scenario predicate");
        }
        return parsed;
    }

    private LootModifierRule completeRegions(LootModifierRule compiled, List<Declaration> declarations, Patch patch,
                                             Set<ResourceLocation> tables, DynamicOps<JsonElement> ops,
                                             List<Diagnostic> diagnostics) {
        var result = new ArrayList<Path>();
        var retainedDeclarations = new ArrayList<DeclaredPath>();
        String pack = server.getResourceManager().getResource(patch.file()).orElseThrow().sourcePackId();
        Map<Path, Path> originals = new IdentityHashMap<>();
        int availableSplits = MAX_PATHS;
        for (var proved : compiled.paths()) {
            List<Path> remaining = List.of(proved);
            for (var declared : declarations) {
                var residual = new ArrayList<Path>();
                for (var region : remaining) {
                    if (declared.quantified() ? !canDescribeQuantified(region, declared.path())
                            : completePath(region, declared.path(), patch.descriptionsOnly()) == region) {
                        residual.add(region);
                        continue;
                    }
                    var split = new ArrayList<Path>();
                    var matched = intersect(region, declared.path(), tables, ops, split);
                    if (matched == null) {
                        residual.addAll(split);
                        continue;
                    }
                    if (declared.quantified() && overlapsOther(compiled, proved, matched, tables, ops)) {
                        branchDiagnostic(diagnostics, patch, declared.branch(), "intersects another executable region", matched.tables());
                        residual.add(region);
                        continue;
                    }
                    if (declared.quantified()) {
                        if (availableSplits == 0) {
                            branchDiagnostic(diagnostics, patch, declared.branch(), "execution branch split budget", matched.tables());
                        } else {
                            var source = declared.path();
                            var claimed = new Path(matched.tests(), matched.conditions(), source.operation(), source.chance(),
                                    source.items(), null, matched.parameters(), matched.tables(), source.trigger(), source.notes(),
                                    List.of(), List.of(), List.of(), List.of(), source.weightedDraws());
                            retainedDeclarations.add(new DeclaredPath(pack, patch.file(), declared.branch(), claimed));
                            availableSplits--;
                        }
                        residual.add(region);
                        continue;
                    }
                    if (split.size() > availableSplits) {
                        branchDiagnostic(diagnostics, patch, declared.branch(), "execution branch split budget", matched.tables());
                        residual.add(region);
                        continue;
                    }
                    availableSplits -= split.size();
                    residual.addAll(split);
                    var replacement = completePath(matched, declared.path(), patch.descriptionsOnly());
                    originals.put(replacement, proved);
                    result.add(replacement);
                }
                remaining = residual;
            }
            remaining.forEach(path -> originals.put(path, proved));
            result.addAll(remaining);
        }
        boolean pathsChanged = !result.equals(compiled.paths());
        if (!pathsChanged && retainedDeclarations.isEmpty() && diagnostics.equals(compiled.diagnostics())) return compiled;
        return new LootModifierRule(compiled.id(), compiled.conditions(), result,
                pathsChanged ? "bytecode + declarative" : compiled.analysis(), compiled.candidates(),
                pathsChanged ? retainedPartition(compiled, result, originals) : compiled.partition(),
                diagnostics.stream().distinct().toList(), retainedDeclarations);
    }

    private static boolean overlapsOther(LootModifierRule compiled, Path original, Path region,
                                         Collection<ResourceLocation> tables, DynamicOps<JsonElement> ops) {
        for (var other : compiled.paths()) {
            if (other == original || compiled.partition().disjoint(original, other)) continue;
            if (intersects(region, other, region, tables, ops)) return true;
        }
        return false;
    }

    private static @Nullable Path intersect(Path region, Path declared, Collection<ResourceLocation> tables,
                                            DynamicOps<JsonElement> ops, List<Path> residual) {
        for (var test : declared.parameters()) {
            if (region.parameters().contains(new ParameterTest(test.parameter(), test.type(), !test.matches()))) {
                residual.add(region);
                return null;
            }
        }
        var known = new LinkedHashSet<ConditionIdentity>();
        for (var guard : region.conditions()) known.add(ConditionIdentity.ofRaw(guard, ops));
        var additional = new ArrayList<LootItemCondition>();
        for (var guard : declared.conditions()) {
            var key = ConditionIdentity.ofRaw(guard, ops);
            if (!key.semantic() || known.contains(ConditionIdentity.ofRaw(invert(guard), ops))) {
                residual.add(region);
                return null;
            }
            if (known.add(key)) additional.add(guard);
        }
        List<TableTest> matchingTables = region.tables();
        if (!declared.tables().isEmpty()) {
            var inside = new LinkedHashSet<ResourceLocation>();
            for (var table : tables) {
                if (inScope(region, table) && inScope(declared, table)) inside.add(table);
            }
            if (inside.isEmpty()) {
                residual.add(region);
                return null;
            }
            var target = new TableIds(inside);
            var remainingTables = new ArrayList<>(region.tables());
            remainingTables.add(new TableTest(target, false));
            residual.add(restrict(region, remainingTables, region.conditions(), region.parameters()));
            matchingTables = List.of(new TableTest(target, true));
        }
        var parameters = new ArrayList<>(region.parameters());
        for (var test : declared.parameters()) {
            if (parameters.contains(test)) continue;
            var inverse = new ParameterTest(test.parameter(), test.type(), !test.matches());
            parameters.add(inverse);
            residual.add(restrict(region, matchingTables, region.conditions(), parameters));
            parameters.set(parameters.size() - 1, test);
        }
        var conditions = new ArrayList<>(region.conditions());
        for (var guard : additional) {
            conditions.add(invert(guard));
            residual.add(restrict(region, matchingTables, conditions, parameters));
            conditions.set(conditions.size() - 1, guard);
        }
        return restrict(region, matchingTables, conditions, parameters);
    }

    private static LootItemCondition invert(LootItemCondition guard) {
        return guard instanceof InvertedLootItemCondition(var term) ? term : new InvertedLootItemCondition(guard);
    }

    private static boolean inScope(Path path, ResourceLocation table) {
        return path.tables().stream().allMatch(test -> test.passes(table));
    }

    private static Path restrict(Path path, List<TableTest> tables, List<LootItemCondition> conditions,
                                 List<ParameterTest> parameters) {
        return new Path(path.tests(), conditions, path.operation(), path.chance(), path.items(), path.removedItem(),
                parameters, tables, path.trigger(), path.notes(), path.draws(), path.possibleItems(), path.identityItems(), path.indexedDraws(), path.weightedDraws());
    }

    private static Path completePath(Path proved, Path declared, boolean descriptionsOnly) {
        boolean hasOutputs = !proved.items().isEmpty() || !proved.possibleItems().isEmpty()
                || !proved.identityItems().isEmpty() || !proved.draws().isEmpty() || !proved.indexedDraws().isEmpty()
                || !proved.weightedDraws().isEmpty() || proved.removedItem() != null;
        boolean canSupplyEffect = !hasOutputs && proved.operation() == Operation.UNKNOWN
                && declared.operation() != Operation.UNKNOWN;
        boolean canSupplyItems = switch (proved.operation()) {
            case UNKNOWN_APPEND -> declared.operation() == Operation.APPEND_CANDIDATES || declared.operation() == Operation.UNKNOWN_APPEND;
            case UNKNOWN_REPLACE -> declared.operation() == Operation.REPLACE_CANDIDATES || declared.operation() == Operation.UNKNOWN_REPLACE;
            default -> false;
        } && !hasOutputs && !declared.items().isEmpty();
        if (!descriptionsOnly && (canSupplyEffect || canSupplyItems)) {
            double chance = Math.min(proved.chance(), declared.chance());
            Trigger trigger = chance < 1 ? Trigger.UPPER_BOUND : Trigger.WORLD_FACT;
            return new Path(proved.tests(), proved.conditions(), declared.operation(), chance, declared.items(), null, null,
                    proved.parameters(), proved.tables(), trigger, declared.notes());
        }
        if (descriptionsOnly && proved.trigger() == Trigger.INDEPENDENT) return proved;
        if (descriptionsOnly && declared.operation() == Operation.REPLACE
                && (proved.operation() != Operation.REPLACE || !proved.items().isEmpty() || !proved.draws().isEmpty())) return proved;
        if (descriptionsOnly && declared.operation() == Operation.UNKNOWN_APPEND
                && proved.operation() != Operation.UNKNOWN_APPEND && proved.operation() != Operation.APPEND
                && proved.operation() != Operation.APPEND_RAW_TABLE) return proved;
        if (declared.notes().conditions().isEmpty()) return proved;
        var conditions = new ArrayList<>(proved.notes().conditions());
        for (var condition : declared.notes().conditions()) {
            if (condition.semantics() instanceof ConditionSemantics.Unknown) conditions.add(condition);
        }
        var possibleItems = new LinkedHashSet<>(proved.possibleItems());
        if (!descriptionsOnly && hasOutputs && proved.outputsOpen() && proved.operation() == declared.operation()) {
            for (var item : declared.items()) possibleItems.add(BuiltInRegistries.ITEM.getKey(item.getItem()));
        }
        if (conditions.size() == proved.notes().conditions().size() && possibleItems.size() == proved.possibleItems().size())
            return proved;
        return new Path(proved.tests(), proved.conditions(), proved.operation(), proved.chance(), proved.items(),
                proved.removedItem(), proved.parameters(), proved.tables(), proved.trigger(),
                new PathNotes(proved.notes().countsForCompletion(), conditions), proved.draws(), List.copyOf(possibleItems),
                proved.identityItems(), proved.indexedDraws(), proved.weightedDraws());
    }

    private static boolean canDescribeQuantified(Path proved, Path declared) {
        if (proved.chance() != 1 && (proved.trigger() != Trigger.INDEPENDENT
                || proved.chance() != declared.chance())) return false;
        if (!proved.draws().isEmpty() || !proved.indexedDraws().isEmpty() || !proved.weightedDraws().isEmpty()
                || !proved.items().isEmpty() || !proved.identityItems().isEmpty()
                || !proved.possibleItems().isEmpty() || proved.removedItem() != null) return false;
        boolean clear = declared.operation() == Operation.REPLACE && declared.items().isEmpty();
        return switch (proved.operation()) {
            case UNKNOWN -> true;
            case UNKNOWN_APPEND -> declared.operation() == Operation.APPEND;
            case UNKNOWN_REPLACE -> declared.operation() == Operation.REPLACE;
            case REPLACE -> clear && proved.trigger() != Trigger.INDEPENDENT;
            default -> false;
        };
    }

    private List<Declaration> bindPaths(ResourceLocation id, Patch patch, JsonObject encoded, List<Diagnostic> diagnostics) {
        List<Claim> claims = new ArrayList<>();
        List<Declaration> paths = new ArrayList<>();
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        List<ParameterTest> parameters = new ArrayList<>();
        if (patch.requiresOrigin()) parameters.add(new ParameterTest(LootContextParams.ORIGIN, true));
        if (patch.requiresPlayer()) {
            parameters.add(new ParameterTest(LootContextParams.THIS_ENTITY, ServerPlayer.class, true));
            parameters.add(new ParameterTest(LootContextParams.THIS_ENTITY, FakePlayer.class, false));
        }
        for (Branch branch : patch.branches()) {
            TableTarget target;
            try {
                target = bindTable(branch, encoded);
            } catch (IllegalArgumentException | IllegalStateException failure) {
                branchDiagnostic(diagnostics, patch, branch.id(), failure.getMessage(), List.of());
                break;
            }

            var tableScope = target instanceof TablePrefix(var prefix) && prefix.isEmpty()
                    ? List.<TableTest>of() : List.of(new TableTest(target, true));
            LocationCheck location;
            try {
                location = branch.structures() == null ? null : location(branch.structures().resolve(encoded));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                branchDiagnostic(diagnostics, patch, branch.id(), failure.getMessage(), tableScope);
                claims.add(new Claim(target, null));
                continue;
            }

            var seed = new Scope(tableScope, location == null ? List.of() : List.of(location));
            List<Scope> regions = subtractClaims(seed, claims);
            if (regions.size() > MAX_PATHS) {
                branchDiagnostic(diagnostics, patch, branch.id(), "execution branch split budget", tableScope);
                break;
            }
            claims.add(new Claim(target, location));

            if (branch.quantified() != null) {
                try {
                    if (patch.descriptionsOnly() || !branch.world().isEmpty()) {
                        throw new IllegalArgumentException("Quantified branches require an execution declaration and evaluable conditions");
                    }
                    var quantified = bindQuantified(branch, encoded, ops);
                    if (paths.size() + regions.size() > MAX_PATHS) {
                        branchDiagnostic(diagnostics, patch, branch.id(), "execution branch split budget", tableScope);
                        break;
                    }
                    for (Scope region : regions) paths.add(new Declaration(
                            path(region, quantified.operation(), quantified.effect(), parameters), branch.id(), true));
                } catch (IllegalArgumentException | IllegalStateException failure) {
                    branchDiagnostic(diagnostics, patch, branch.id(), failure.getMessage(), tableScope);
                }
                continue;
            }

            BoundEffect effect;
            try {
                effect = bindEffect(id, branch, encoded);
            } catch (IllegalArgumentException | IllegalStateException failure) {
                branchDiagnostic(diagnostics, patch, branch.id(), failure.getMessage(), tableScope);
                continue;
            }
            if (effect.chance() == 0 || branch.items() instanceof CodecItems && effect.items().isEmpty()) continue;
            var additions = new ArrayList<Path>();
            for (Scope region : regions) addPaths(additions, region, branch, effect, parameters);
            if (paths.size() + additions.size() > MAX_PATHS) {
                branchDiagnostic(diagnostics, patch, branch.id(), "execution branch split budget", tableScope);
                break;
            }
            additions.forEach(path -> paths.add(new Declaration(path, branch.id(), false)));
        }
        return paths;
    }

    private static void branchDiagnostic(List<Diagnostic> diagnostics, Patch patch, String branch, String reason,
                                         List<TableTest> tables) {
        reportBinding(patch.file(), branch, reason);
        diagnostics.add(new Diagnostic("declaration", reason, patch.file() + "#" + branch, tables));
    }

    private static TableTarget bindTable(Branch branch, JsonObject encoded) {
        return bindTable(branch.tables(), encoded);
    }

    private static TableTarget bindTable(TableBinding binding, JsonObject encoded) {
        return switch (binding) {
            case CodecTables(var path) -> new TableIds(Set.copyOf(ids(readList(path, encoded))));
            case PrefixTables(var prefix) -> new TablePrefix(prefix);
            case ExplicitIds(var ids) -> new TableIds(Set.copyOf(ids));
        };
    }

    private static List<Scope> subtractClaims(Scope seed, List<Claim> claims) {
        List<Scope> regions = List.of(seed);
        for (Claim prior : claims) {
            List<Scope> remaining = new ArrayList<>();
            for (Scope region : regions) {
                remaining.add(region.with(new TableTest(prior.tables(), false), null));
                if (prior.location() != null)
                    remaining.add(region.with(new TableTest(prior.tables(), true), invert(prior.location())));
            }
            if (remaining.size() > MAX_PATHS) return remaining;
            regions = remaining;
        }
        return regions;
    }

    private static BoundEffect bindEffect(ResourceLocation id, Branch branch, JsonObject encoded) {
        List<ItemStack> items = new ArrayList<>();
        List<ResourceLocation> itemIds = switch (branch.items()) {
            case null -> List.of();
            case CodecItems(var path) -> ids(readList(path, encoded));
            case ExplicitIds(var entries) -> entries;
        };
        for (var itemId : itemIds) {
            var item = BuiltInRegistries.ITEM.getOptional(itemId)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown item: " + itemId));
            var stack = new ItemStack(item);
            if (stack.isEmpty()) throw new IllegalArgumentException("The output is empty: " + itemId);
            items.add(stack);
        }
        double chance = branch.upperBound() == null ? 1 : fraction(branch.upperBound().single(encoded));
        if (branch.upperBound() != null) chance = Math.ceil((double) (float) chance * 0x1.0p24) / 0x1.0p24;
        if (branch.seedThreshold() != null && fraction(branch.seedThreshold().single(encoded)) == 0) chance = 0;
        List<LootConditionInfo> descriptions = new ArrayList<>();
        for (Text text : branch.world()) {
            String formattedThreshold = text.threshold() == null ? ""
                    : String.format(Locale.ROOT, "%.3g%%", fraction(text.threshold().single(encoded)) * 100);
            Component label = text.threshold() == null ? Component.translatable(text.key())
                    : Component.translatable(text.key(), formattedThreshold);
            descriptions.add(new LootConditionInfo(id, label, null, ConditionTree.Kind.LEAF, List.of(), List.of(),
                    Map.of(), null, new ConditionIdentity(id + "|" + branch.id() + "|" + text.key() + "|" + formattedThreshold, true),
                    text.assumption()
                            ? new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.HYPOTHETICAL)
                            : new ConditionSemantics.Unknown("world_fact")));
        }
        Trigger trigger = branch.upperBound() == null ? Trigger.WORLD_FACT : Trigger.UPPER_BOUND;
        return new BoundEffect(chance, items, trigger, new PathNotes(branch.counts(), descriptions), List.of());
    }

    private static void addPaths(List<Path> paths, Scope region, Branch branch, BoundEffect effect,
                                 List<ParameterTest> parameters) {
        boolean complete = branch.items() instanceof CodecItems;
        Operation append = complete ? Operation.APPEND_CANDIDATES : Operation.UNKNOWN_APPEND;
        Operation replace = complete ? Operation.REPLACE_CANDIDATES : Operation.UNKNOWN_REPLACE;
        switch (branch.operation()) {
            case APPEND -> paths.add(path(region, append, effect, parameters));
            case REPLACE -> paths.add(path(region, replace, effect, parameters));
            case CLEAR -> paths.add(path(region, Operation.REPLACE, effect, parameters));
            case REPLACE_ARCHAEOLOGY -> {
                var archaeology = new TablePrefix(ARCHAEOLOGY_PREFIX);
                paths.add(path(region.with(new TableTest(archaeology, true), null), replace, effect, parameters));
                paths.add(path(region.with(new TableTest(archaeology, false), null), append, effect, parameters));
            }
        }
    }

    private static Path path(Scope scope, Operation operation, BoundEffect effect, List<ParameterTest> parameters) {
        return new Path(List.of(), scope.conditions(), operation, effect.chance(), effect.items(), null,
                parameters, scope.tables(), effect.trigger(), effect.notes(), List.of(), List.of(), List.of(),
                List.of(), effect.weighted());
    }

    private QuantifiedEffect bindQuantified(Branch branch, JsonObject encoded, DynamicOps<JsonElement> ops) {
        var raw = Objects.requireNonNull(branch.quantified());
        String mode = string(raw, "mode");
        boolean weighted = mode.equals("weighted_pool");
        if (!weighted && !mode.equals("exact")) throw new IllegalArgumentException("Unknown quantified probability mode");
        Set<String> fields = weighted ? Set.of("mode", "chance", "chance_from_codec", "entries")
                : Set.of("mode", "chance", "chance_from_codec");
        if (!fields.containsAll(raw.keySet()) || raw.has("chance") == raw.has("chance_from_codec")) {
            throw new IllegalArgumentException("A quantified branch requires exactly one probability source");
        }
        if (branch.tables() instanceof PrefixTables(var prefix) && prefix.isEmpty()
                || branch.tables() instanceof CodecTables) throw new IllegalArgumentException("A quantified branch requires an explicit loot table scope");
        if (branch.tables() instanceof ExplicitIds(var ids)
                && !registeredTables.containsAll(ids)) {
            throw new IllegalArgumentException("Quantified branch references an unknown loot table");
        }
        double chance = fraction(raw.has("chance") ? raw.get("chance")
                : new CodecPath(string(raw, "chance_from_codec")).single(encoded));
        List<ItemStack> items = List.of();
        List<WeightedDraw> draws = List.of();
        Operation operation;
        if (weighted) {
            if (branch.operation() != BranchOperation.APPEND || branch.items() != null) {
                throw new IllegalArgumentException("A weighted pool requires append and entries");
            }
            operation = Operation.APPEND;
            draws = List.of(weighted(raw, ops));
        } else {
            operation = switch (branch.operation()) {
                case APPEND -> Operation.APPEND;
                case REPLACE, CLEAR -> Operation.REPLACE;
                case REPLACE_ARCHAEOLOGY -> throw new IllegalArgumentException("A quantified branch requires exactly one list operation");
            };
            if (branch.operation() != BranchOperation.CLEAR && !(branch.items() instanceof ExplicitIds)) {
                throw new IllegalArgumentException("Exact outputs require an explicit closed list");
            }
            if (branch.items() instanceof ExplicitIds(var ids)) {
                items = ids.stream().map(NeoForgeLootRuleDeclarations::registeredStack).toList();
            }
        }
        return new QuantifiedEffect(operation, new BoundEffect(chance, items, Trigger.INDEPENDENT,
                new PathNotes(branch.counts(), List.of()), draws));
    }

    private static ItemStack registeredStack(ResourceLocation id) {
        var stack = BuiltInRegistries.ITEM.getOptional(id).map(ItemStack::new).orElse(ItemStack.EMPTY);
        if (stack.isEmpty()) throw new IllegalArgumentException("Invalid output: " + id);
        return stack;
    }

    private static WeightedDraw weighted(JsonObject raw, DynamicOps<JsonElement> ops) {
        var choices = new ArrayList<WeightedChoice>();
        double total = 0;
        for (var value : entries(raw, "entries")) {
            var row = value.getAsJsonObject();
            if (!Set.of("item", "tag", "weight", "conditions").containsAll(row.keySet())
                    || row.has("item") == row.has("tag")) throw new IllegalArgumentException("A weighted entry requires exactly one item or tag");
            var weightValue = row.get("weight");
            if (weightValue == null || !weightValue.isJsonPrimitive() || !weightValue.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("Weight must be a number");
            }
            double weight = weightValue.getAsDouble();
            if (!Double.isFinite(weight) || weight <= 0) throw new IllegalArgumentException("Weight must be finite and positive");
            var conditions = row.has("conditions") ? entries(row, "conditions").stream()
                    .map(condition -> readPredicate(ops, condition)).toList() : List.<LootItemCondition>of();
            List<ResourceLocation> items;
            if (row.has("item")) {
                items = List.of(ResourceLocation.parse(string(row, "item")));
            } else {
                var tag = TagKey.create(Registries.ITEM, ResourceLocation.parse(string(row, "tag")));
                items = BuiltInRegistries.ITEM.getTag(tag)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown item tag: " + tag.location()))
                        .stream().map(holder -> holder.unwrapKey().orElseThrow().location()).sorted().toList();
            }
            for (var id : items) {
                total += weight;
                if (!Double.isFinite(total) || choices.size() >= MAX_IDS) {
                    throw new IllegalArgumentException("Weighted pool exceeds the weight or candidate limit");
                }
                choices.add(new WeightedChoice(weight, List.of(registeredStack(id)), List.of(), conditions));
            }
        }
        return new WeightedDraw(choices, 0);
    }

    private LocationCheck location(List<JsonElement> values) {
        var registry = server.registryAccess().registryOrThrow(Registries.STRUCTURE);
        Set<Holder<Structure>> structures = new LinkedHashSet<>();
        for (var value : values) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Structures must be specified as registry IDs or tags");
            }
            String raw = value.getAsString();
            if (raw.startsWith("#")) {
                var key = TagKey.create(Registries.STRUCTURE, ResourceLocation.parse(raw.substring(1)));
                registry.getTag(key).orElseThrow(() -> new IllegalArgumentException("Unknown structure tag: " + raw))
                        .forEach(structures::add);
            } else {
                var key = ResourceKey.create(Registries.STRUCTURE, ResourceLocation.parse(raw));
                structures.add(registry.getHolder(key).orElseThrow(() -> new IllegalArgumentException("Unknown structure: " + raw)));
            }
        }
        return LoadedLootLocation.structurePieceCondition(HolderSet.direct(List.copyOf(structures)));
    }

    private static Patch parse(ResourceLocation file, JsonObject json) {
        var type = ResourceLocation.parse(string(json, "target_modifier_type"));
        String version = json.has("mod_version") ? string(json, "mod_version") : null;
        boolean descriptionsOnly = flag(json, "descriptions_only", false);
        var entries = json.getAsJsonArray("branches");
        var candidates = json.getAsJsonArray("candidates");
        int schema = json.get("schema_version").getAsInt();
        if (schema == 1 && candidates != null) throw new IllegalArgumentException("Candidate records require schema_version 2 or later");
        var rawBindings = json.getAsJsonArray("condition_bindings");
        if (rawBindings != null && schema < 3) throw new IllegalArgumentException("Condition bindings require schema_version 3 or later");
        if (entries == null && candidates == null && rawBindings == null || entries != null && entries.size() > MAX_BRANCHES
                || entries != null && entries.isEmpty() && candidates == null && rawBindings == null) {
            throw new IllegalArgumentException("Branch count is out of bounds");
        }
        if (candidates != null && (candidates.isEmpty() || candidates.size() > MAX_PATHS)) {
            throw new IllegalArgumentException("Candidate record count is out of bounds");
        }
        List<Branch> branches = new ArrayList<>();
        Set<String> branchIds = new LinkedHashSet<>();
        for (var entry : entries == null ? List.<JsonElement>of() : entries.asList()) {
            String id = "branches";
            try {
                var branch = entry.getAsJsonObject();
                id = string(branch, "id");
                if (!KEY.matcher(id).matches() || !branchIds.add(id)) throw new IllegalArgumentException("Invalid or duplicate branch ID");
                TableBinding tables = tables(branch.getAsJsonObject("tables"), descriptionsOnly);
                BranchOperation operation = switch (string(branch, "operation")) {
                    case "append" -> BranchOperation.APPEND;
                    case "replace" -> BranchOperation.REPLACE;
                    case "replace_archaeology" -> BranchOperation.REPLACE_ARCHAEOLOGY;
                    case "clear" -> BranchOperation.CLEAR;
                    default -> throw new IllegalArgumentException("Unknown branch operation");
                };
                var probability = branch.getAsJsonObject("probability");
                boolean quantified = schema >= QUANTIFIED_SCHEMA && !string(probability, "mode").equals("world_fact");
                if (!quantified && !string(probability, "mode").equals("world_fact"))
                    throw new IllegalArgumentException("Unknown probability mode");
                ItemBinding items = quantified && !branch.has("items") ? null
                        : items(branch.getAsJsonObject("items"), operation == BranchOperation.CLEAR, descriptionsOnly);
                StructureBinding structures = null;
                if (branch.has("location_structures")) {
                    var binding = branch.getAsJsonObject("location_structures");
                    var fallback = binding.has("when_absent") ? binding.getAsJsonArray("when_absent").asList() : null;
                    if (fallback != null && fallback.size() > MAX_IDS) throw new IllegalArgumentException("Structure list exceeds the size limit");
                    structures = new StructureBinding(new CodecPath(string(binding, "from_codec_id_list")),
                            fallback == null ? null : List.copyOf(fallback));
                }
                List<Text> world = new ArrayList<>();
                if (branch.has("world_conditions")) {
                    var rows = branch.getAsJsonArray("world_conditions");
                    if (rows.size() > MAX_BRANCHES) throw new IllegalArgumentException("Too many world conditions");
                    for (JsonElement element : rows) {
                        var row = element.getAsJsonObject();
                        String label = string(row, "key");
                        if (!KEY.matcher(label).matches()) throw new IllegalArgumentException("Invalid condition translation key");
                        world.add(new Text(label, optionalPath(row, "threshold_from_codec"), flag(row, "assumption", false)));
                    }
                }
                branches.add(new Branch(id, tables, operation, items, structures,
                        optionalPath(probability, "upper_bound_from_codec"), optionalPath(probability, "seed_threshold_from_codec"),
                        flag(branch, "counts_for_completion", true),
                        List.copyOf(world), quantified ? probability : null));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                if (schema < QUANTIFIED_SCHEMA) throw failure;
                reportBinding(file, id, failure.getMessage());
            }
        }
        return new Patch(file, type, version, descriptionsOnly, flag(json, "requires_origin", false),
                flag(json, "requires_player", false), List.copyOf(branches), candidates, parseBindings(file, rawBindings, schema));
    }

    private static List<ConditionBinding> parseBindings(ResourceLocation file, @Nullable JsonArray entries, int schema) {
        if (entries == null) return List.of();
        if (entries.isEmpty() || entries.size() > MAX_BRANCHES) throw new IllegalArgumentException("Condition binding count is out of bounds");
        Set<String> ids = new LinkedHashSet<>();
        List<ConditionBinding> result = new ArrayList<>();
        for (var element : entries) {
            String id = "condition_bindings";
            try {
                var row = element.getAsJsonObject();
                id = string(row, "id");
                if (!KEY.matcher(id).matches() || !ids.add(id)) throw new IllegalArgumentException("Invalid or duplicate binding ID");
                JsonElement predicate = row.get("predicate");
                CodecPath fromCodec = optionalPath(row, "predicate_from_codec");
                if (row.has("condition_type")) {
                    if ((predicate == null) == (fromCodec == null))
                        throw new IllegalArgumentException("An outer condition requires exactly one predicate source");
                    result.add(new ConditionBinding(id, ResourceLocation.parse(string(row, "condition_type")), row.get("matches"),
                            null, null, predicate, fromCodec, null, true, null));
                    continue;
                }
                String effect = string(row, "effect");
                if (!effect.equals("append") && !effect.equals("clear")) throw new IllegalArgumentException("Unknown inline effect");
                String assumption = row.has("assumption") ? string(row, "assumption") : null;
                if (assumption != null && !KEY.matcher(assumption).matches()) throw new IllegalArgumentException("Invalid scenario assumption key");
                if ((assumption == null) == (predicate == null) || fromCodec != null)
                    throw new IllegalArgumentException("An inline condition requires a predicate or an explicit scenario assumption");
                var scope = tables(row.getAsJsonObject("tables"), true);
                if (scope instanceof CodecTables) throw new IllegalArgumentException("Inline condition scope requires explicit loot table IDs or a path prefix");
                EquipmentRequirement equipment = equipment(row, schema, assumption);
                result.add(new ConditionBinding(id, null, null, scope, effect, predicate, null, assumption,
                        flag(row, "completes_trigger", true), equipment));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(file, id, failure.getMessage());
            }
        }
        return List.copyOf(result);
    }

    private static @Nullable EquipmentRequirement equipment(JsonObject binding, int schema, @Nullable String assumption) {
        if (!binding.has("necessary_equipped_item")) return null;
        if (schema < QUANTIFIED_SCHEMA || assumption == null) throw new IllegalArgumentException("Required equipment needs a v4 declaration with a scenario assumption");
        var raw = binding.getAsJsonObject("necessary_equipped_item");
        if (raw.size() != 3) throw new IllegalArgumentException("Invalid required equipment fields");
        var item = ResourceLocation.parse(string(raw, "item"));
        String provider = string(raw, "provider");
        if (!provider.equals(EquipmentRequirement.CURIOS)) throw new IllegalArgumentException("Unknown equipment provider");
        var role = switch (string(raw, "player")) {
            case "this_entity" -> EquipmentRequirement.Role.THIS_ENTITY;
            case "attacking_entity" -> EquipmentRequirement.Role.ATTACKING_ENTITY;
            case "this_then_attacking" -> EquipmentRequirement.Role.THIS_THEN_ATTACKING;
            default -> throw new IllegalArgumentException("Unknown player role for equipment lookup");
        };
        return new EquipmentRequirement(provider, item, role);
    }

    private List<Candidate> readCandidates(ResourceLocation file, JsonArray entries,
                                           Set<ResourceLocation> analysisScope, DynamicOps<JsonElement> ops) {
        var result = new ArrayList<Candidate>();
        Set<String> usedIds = new LinkedHashSet<>();
        for (int index = 0; index < entries.size(); index++) {
            String name = "[" + index + "]";
            try {
                var entry = entries.get(index).getAsJsonObject();
                name = string(entry, "id");
                if (!KEY.matcher(name).matches() || !usedIds.add(name)) throw new IllegalArgumentException("Invalid or duplicate candidate ID");
                Candidate candidate = bindCandidate(entry, registeredTables, analysisScope, ops);
                if (candidate != null) result.add(candidate);
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(file, name, failure.getMessage());
            }
        }
        return List.copyOf(result);
    }

    private static @Nullable Candidate bindCandidate(JsonObject entry, Set<ResourceLocation> registeredTables,
                                                     Set<ResourceLocation> analysisScope, DynamicOps<JsonElement> ops) {
        if (!(entry.get("tables") instanceof JsonObject scope) || scope.size() != 1) {
            throw new IllegalArgumentException("Expected exactly one candidate table scope");
        }
        Set<ResourceLocation> tables = new LinkedHashSet<>();
        boolean matchedRegistered;
        if (scope.has("ids")) {
            var ids = ids(entries(scope, "ids"));
            for (var id : ids) {
                if (!registeredTables.contains(id)) throw new IllegalArgumentException("Unknown loot table: " + id);
                if (analysisScope.contains(id)) tables.add(id);
            }
            matchedRegistered = !ids.isEmpty();
        } else {
            String rawPrefix = string(scope, "prefix");
            if (!rawPrefix.contains(":")) throw new IllegalArgumentException("Loot table prefix requires a namespace");
            var prefix = resourceId(rawPrefix);
            matchedRegistered = registeredTables.stream().anyMatch(id -> id.getNamespace().equals(prefix.getNamespace())
                    && id.getPath().startsWith(prefix.getPath()));
            analysisScope.stream().filter(id -> id.getNamespace().equals(prefix.getNamespace())
                    && id.getPath().startsWith(prefix.getPath())).forEach(tables::add);
        }
        if (!matchedRegistered) throw new IllegalArgumentException("The scope did not match any loot tables");
        if (tables.isEmpty()) return null;

        Set<ResourceLocation> items = new LinkedHashSet<>();
        for (var value : entries(entry, "items")) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Candidate items must be specified as registry IDs or item tags");
            }
            String raw = value.getAsString();
            if (raw.startsWith("#")) {
                var tag = TagKey.create(Registries.ITEM, resourceId(raw.substring(1)));
                var members = BuiltInRegistries.ITEM.getTag(tag)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown item tag: " + raw));
                for (var holder : members) {
                    if (holder.value() == Items.AIR) continue;
                    items.add(BuiltInRegistries.ITEM.getKey(holder.value()));
                    if (items.size() > MAX_IDS) throw new IllegalArgumentException("Expanded candidate list exceeds the size limit");
                }
            } else {
                var id = resourceId(raw);
                if (BuiltInRegistries.ITEM.get(id) == Items.AIR) {
                    throw new IllegalArgumentException("Invalid candidate item: " + id);
                }
                items.add(id);
            }
            if (items.size() > MAX_IDS) throw new IllegalArgumentException("Expanded candidate list exceeds the size limit");
        }
        if (items.isEmpty()) throw new IllegalArgumentException("The candidate item list is empty");
        List<LootItemCondition> conditions = new ArrayList<>();
        if (entry.has("conditions")) {
            for (var condition : entries(entry, "conditions")) {
                var parsed = LootItemCondition.DIRECT_CODEC.parse(ops, condition).getOrThrow(IllegalArgumentException::new);
                if (!(parsed instanceof LocationCheck)) throw new IllegalArgumentException("Candidate condition requires location_check");
                conditions.add(parsed);
            }
        }
        return new Candidate(tables, items.stream().sorted().toList(), conditions, flag(entry, "counts_for_completion", false));
    }

    private static List<JsonElement> entries(JsonObject object, String key) {
        if (!(object.get(key) instanceof JsonArray values) || values.isEmpty() || values.size() > MAX_IDS) {
            throw new IllegalArgumentException("Missing list or list exceeds the size limit: " + key);
        }
        return values.asList();
    }

    private static TableBinding tables(@Nullable JsonObject tables, boolean descriptionsOnly) {
        if (tables == null && descriptionsOnly) return new PrefixTables("");
        if (tables == null || tables.size() != 1) throw new IllegalArgumentException("Expected exactly one loot table scope");
        if (tables.has("ids")) return new ExplicitIds(ids(tables.getAsJsonArray("ids").asList()));
        if (tables.has("from_codec_id_list")) return new CodecTables(new CodecPath(string(tables, "from_codec_id_list")));
        String prefix = string(tables, "prefix");
        if (prefix.isEmpty() || ResourceLocation.tryBuild("minecraft", prefix) == null)
            throw new IllegalArgumentException("Invalid loot table path prefix");
        return new PrefixTables(prefix);
    }

    private static @Nullable ItemBinding items(@Nullable JsonObject items, boolean clears, boolean descriptionsOnly) {
        if (clears || descriptionsOnly) {
            if (items != null) throw new IllegalArgumentException("Branch does not define candidate item bindings");
            return null;
        }
        if (items == null || items.size() != 1) throw new IllegalArgumentException("Expected exactly one candidate item binding");
        if (items.has("ids")) return new ExplicitIds(ids(items.getAsJsonArray("ids").asList()));
        return new CodecItems(new CodecPath(string(items, "from_codec_item_list")));
    }

    private static String string(@Nullable JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Missing string field: " + key);
        }
        return value.getAsString();
    }

    private static boolean flag(JsonObject object, String key, boolean fallback) {
        var value = object.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Expected a boolean field: " + key);
        }
        return value.getAsBoolean();
    }

    private static @Nullable CodecPath optionalPath(JsonObject object, String key) {
        return object.has(key) ? new CodecPath(string(object, key)) : null;
    }

    private static List<JsonElement> readList(CodecPath path, JsonElement encoded) {
        var values = path.read(encoded);
        if (values.size() == 1 && values.getFirst().isJsonArray()) values = values.getFirst().getAsJsonArray().asList();
        if (values.size() > MAX_IDS) throw new IllegalArgumentException("Codec array exceeds the size limit");
        return values;
    }

    private static List<ResourceLocation> ids(List<JsonElement> values) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (var value : values) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Codec list entries must be registry IDs");
            }
            ids.add(resourceId(value.getAsString()));
        }
        return ids;
    }

    private static ResourceLocation resourceId(String value) {
        var id = ResourceLocation.tryParse(value);
        if (id == null) throw new IllegalArgumentException("Invalid resource ID: " + value);
        return id;
    }

    private static void reportBinding(ResourceLocation file, String record, String reason) {
        if (REPORTED.add(file + "|" + record + "|" + reason)) {
            Constants.LOG.warn("{}Failed to bind GLM declaration {} / {}: {}", Constants.LOG_TAG, file, record, reason);
        }
    }

    private static double fraction(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Probability must be numeric");
        }
        double fraction = value.getAsDouble();
        if (!Double.isFinite(fraction) || fraction < 0 || fraction > 1) throw new IllegalArgumentException("Probability is out of bounds");
        return fraction;
    }

    private record Patch(ResourceLocation file, ResourceLocation type, @Nullable String version, boolean descriptionsOnly,
                         boolean requiresOrigin, boolean requiresPlayer, List<Branch> branches, @Nullable JsonArray candidates, List<ConditionBinding> bindings) {}
    private record ConditionBinding(String id, @Nullable ResourceLocation conditionType, @Nullable JsonElement matches,
                                    @Nullable TableBinding tables, @Nullable String effect, @Nullable JsonElement predicate,
                                    @Nullable CodecPath predicateFromCodec, @Nullable String assumption, boolean completesTrigger,
                                    @Nullable EquipmentRequirement equipment) {}
    private record Branch(String id, TableBinding tables, BranchOperation operation, @Nullable ItemBinding items, @Nullable StructureBinding structures,
                          @Nullable CodecPath upperBound, @Nullable CodecPath seedThreshold, boolean counts, List<Text> world,
                          @Nullable JsonObject quantified) {}
    private record StructureBinding(CodecPath path, @Nullable List<JsonElement> fallback) {
        List<JsonElement> resolve(JsonElement encoded) {
            try {
                return readList(path, encoded);
            } catch (CodecPath.MissingField missing) {
                if (fallback == null) throw missing;
                return fallback;
            }
        }
    }

    private sealed interface TableBinding permits CodecTables, PrefixTables, ExplicitIds {}
    private sealed interface ItemBinding permits CodecItems, ExplicitIds {}
    private record CodecTables(CodecPath path) implements TableBinding {}
    private record CodecItems(CodecPath path) implements ItemBinding {}
    private record PrefixTables(String prefix) implements TableBinding {}
    private record ExplicitIds(List<ResourceLocation> ids) implements TableBinding, ItemBinding {}
    private record Text(String key, @Nullable CodecPath threshold, boolean assumption) {}
    private enum BranchOperation { APPEND, REPLACE, CLEAR, REPLACE_ARCHAEOLOGY }
    private record Declaration(Path path, String branch, boolean quantified) {}
    private record QuantifiedEffect(Operation operation, BoundEffect effect) {}
    private record BoundEffect(double chance, List<ItemStack> items, Trigger trigger, PathNotes notes, List<WeightedDraw> weighted) {}
    private record Claim(TableTarget tables, @Nullable LocationCheck location) {}

    private record Scope(List<TableTest> tables, List<LootItemCondition> conditions) {
        Scope with(TableTest table, @Nullable LootItemCondition condition) {
            List<TableTest> nextTables = new ArrayList<>(tables);
            nextTables.add(table);
            if (condition == null) return new Scope(nextTables, conditions);
            List<LootItemCondition> nextConditions = new ArrayList<>(conditions);
            nextConditions.add(condition);
            return new Scope(nextTables, nextConditions);
        }
    }
}
