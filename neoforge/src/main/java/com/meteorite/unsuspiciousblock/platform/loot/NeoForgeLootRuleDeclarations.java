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
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Path;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.PathNotes;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableIds;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TablePrefix;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Trigger;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.DynamicOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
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
import java.util.Collection;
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
    private static final String ARCHAEOLOGY_PREFIX = "archaeology/";
    private static final Pattern KEY = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    private final MinecraftServer server;
    private final Map<ResourceLocation, Patch> patches;
    private final Map<ResourceLocation, List<Candidate>> candidateBindings = new HashMap<>();

    NeoForgeLootRuleDeclarations(MinecraftServer server) {
        this.server = server;
        this.patches = RuleDataPacks.load(server.getResourceManager(), "loot_modifier_rules",
                "target_modifier", true, Set.of(1, 2, 3), NeoForgeLootRuleDeclarations::parse);
    }

    LootModifierRule complete(LootModifierRule compiled, IGlobalLootModifier modifier) {
        ResourceLocation id = compiled.id();
        Patch patch = patches.get(id);
        if (patch == null) return compiled;
        if (patch.version() != null && !ModList.get().getModContainerById(id.getNamespace())
                .map(container -> patch.version().equals(container.getModInfo().getVersion().toString())).orElse(false)) {
            return compiled;
        }
        try {
            var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
            var encoded = IGlobalLootModifier.DIRECT_CODEC.encodeStart(ops, modifier).getOrThrow().getAsJsonObject();
            if (!patch.type().equals(ResourceLocation.parse(string(encoded, "type")))) {
                throw new IllegalArgumentException("Codec 类型与声明不符");
            }
            var completed = bindOuterConditions(compiled, patch, encoded, ops);
            if (!patch.branches().isEmpty()) {
                if (modifier instanceof LootModifier && modifier.getClass()
                        .getMethod("apply", ObjectArrayList.class, LootContext.class).getDeclaringClass() == LootModifier.class) {
                    var declared = bindPaths(id, patch, encoded);
                    completed = completeRegions(completed, declared, patch.descriptionsOnly(), ops);
                } else {
                    reportBinding(patch.file(), "branches", "执行分支需要沿用 LootModifier 的外层条件");
                }
            }
            completed = bindInlineConditions(completed, patch, ops);
            var entries = patch.candidates();
            if (entries == null) return completed;
            var bound = candidateBindings.computeIfAbsent(id, key -> readCandidates(patch.file(), entries, ops));
            if (bound.isEmpty()) return completed;
            var candidates = new ArrayList<>(completed.candidates());
            candidates.addAll(bound);
            return new LootModifierRule(id, completed.conditions(), completed.paths(), completed.analysis(), candidates);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            String reason = id + "|" + failure.getClass().getSimpleName() + "|" + failure.getMessage();
            if (REPORTED.add(reason)) {
                Constants.LOG.warn("{}GLM 声明绑定失败 {}：{}", Constants.LOG_TAG, id, failure.getMessage());
            }
            return compiled;
        }
    }

    private LootModifierRule bindOuterConditions(LootModifierRule rule, Patch patch, JsonObject encoded,
                                                  DynamicOps<JsonElement> ops) {
        if (patch.bindings().isEmpty()) return rule;
        var conditions = new ArrayList<>(rule.conditions());
        for (var binding : patch.bindings()) {
            if (binding.conditionType() == null) continue;
            try {
                var registered = BuiltInRegistries.LOOT_CONDITION_TYPE.getOptional(binding.conditionType())
                        .orElseThrow(() -> new IllegalArgumentException("未知条件类型 " + binding.conditionType()));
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
                if (matching.size() != 1) throw new IllegalArgumentException("条件绑定需要一个唯一且尚未解析的外层条件");
                JsonElement value = binding.predicateFromCodec() == null ? binding.predicate()
                        : binding.predicateFromCodec().single(encoded);
                conditions.set(matching.getFirst(), readPredicate(ops, value));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(patch.file(), binding.id(), failure.getMessage());
            }
        }
        return conditions.equals(rule.conditions()) ? rule : new LootModifierRule(rule.id(), conditions, rule.paths(),
                "bytecode + declarative condition", rule.candidates());
    }

    private LootModifierRule bindInlineConditions(LootModifierRule rule, Patch patch, DynamicOps<JsonElement> ops) {
        var paths = rule.paths();
        var tables = server.reloadableRegistries().getKeys(Registries.LOOT_TABLE);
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
                if (binding.completesTrigger() && ambiguous(candidates, selector, tables, ops))
                    throw new IllegalArgumentException("内联条件匹配多个相交的未解析分支");
                var result = new ArrayList<Path>();
                for (var path : paths) {
                    if (!candidates.contains(path)) {
                        result.add(path);
                        continue;
                    }
                    var matched = intersect(path, selector, tables, ops, result);
                    if (matched == null) continue;
                    result.add(bindInline(rule.id(), matched, binding, ops));
                }
                if (result.size() > Math.max(MAX_PATHS, paths.size()))
                    throw new IllegalArgumentException("条件绑定超出路径预算");
                paths = List.copyOf(result);
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(patch.file(), binding.id(), failure.getMessage());
            }
        }
        return paths.equals(rule.paths()) ? rule : new LootModifierRule(rule.id(), rule.conditions(), paths,
                "bytecode + declarative condition", rule.candidates());
    }

    private static boolean ambiguous(List<Path> paths, Path selector, Collection<ResourceLocation> tables,
                                     DynamicOps<JsonElement> ops) {
        for (int first = 0; first < paths.size(); first++) {
            Path a = paths.get(first);
            for (int second = first + 1; second < paths.size(); second++) {
                Path b = paths.get(second);
                if (a.parameters().stream().anyMatch(test ->
                        b.parameters().contains(new ParameterTest(test.parameter(), test.type(), !test.matches())))) continue;
                Set<ConditionIdentity> inverted = new LinkedHashSet<>();
                for (var condition : b.conditions()) inverted.add(ConditionIdentity.ofRaw(invert(condition), ops));
                if (a.conditions().stream().map(condition -> ConditionIdentity.ofRaw(condition, ops)).anyMatch(inverted::contains))
                    continue;
                if (tables.stream().anyMatch(table -> inScope(selector, table) && inScope(a, table) && inScope(b, table))) return true;
            }
        }
        return false;
    }

    private static boolean matchesEffect(Path path, @Nullable String effect) {
        if ("clear".equals(effect)) return path.operation() == Operation.REPLACE && path.items().isEmpty()
                && path.identityItems().isEmpty() && path.draws().isEmpty() && path.indexedDraws().isEmpty();
        return "append".equals(effect) && (path.operation() == Operation.APPEND || path.operation() == Operation.UNKNOWN_APPEND);
    }

    private static Path bindInline(ResourceLocation rule, Path path, ConditionBinding binding, DynamicOps<JsonElement> ops) {
        List<LootItemCondition> guards = new ArrayList<>(path.conditions());
        if (binding.predicate() != null) guards.add(readPredicate(ops, binding.predicate()));
        List<LootConditionInfo> descriptions = new ArrayList<>(path.notes().conditions());
        if (binding.assumption() != null) {
            descriptions.add(new LootConditionInfo(rule, Component.translatable(binding.assumption()), null)
                    .withIdentity(new ConditionIdentity(rule + "|assumption|" + binding.id() + "|" + binding.assumption(), true))
                    .withSemantics(new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.HYPOTHETICAL)));
        }
        return new Path(path.tests(), guards, path.operation(), path.chance(), path.items(), path.removedItem(),
                path.parameters(), path.tables(), binding.completesTrigger() ? Trigger.INDEPENDENT : path.trigger(),
                new PathNotes(path.notes().countsForCompletion(), descriptions), path.draws(), path.possibleItems(), path.identityItems(), path.indexedDraws());
    }

    private static LootItemCondition readPredicate(DynamicOps<JsonElement> ops, JsonElement value) {
        var parsed = LootItemCondition.DIRECT_CODEC.parse(ops, value).getOrThrow(IllegalArgumentException::new);
        if (!(parsed instanceof LocationCheck || parsed instanceof LootWorldCondition || parsed instanceof TimeCheck
                || parsed instanceof WeatherCheck || parsed instanceof LootItemEntityPropertyCondition
                || parsed instanceof LootItemBlockStatePropertyCondition)) {
            throw new IllegalArgumentException("补充条件需要一个受支持的场景谓词");
        }
        return parsed;
    }

    private LootModifierRule completeRegions(LootModifierRule compiled, List<Path> declarations, boolean descriptionsOnly,
                                             DynamicOps<JsonElement> ops) {
        var tables = server.reloadableRegistries().getKeys(Registries.LOOT_TABLE);
        var result = new ArrayList<Path>();
        boolean amended = false;
        for (var proved : compiled.paths()) {
            List<Path> remaining = List.of(proved);
            for (var declared : declarations) {
                var residual = new ArrayList<Path>();
                for (var region : remaining) {
                    if (completePath(region, declared, descriptionsOnly) == region) {
                        residual.add(region);
                        continue;
                    }
                    var matched = intersect(region, declared, tables, ops, residual);
                    if (matched == null) continue;
                    result.add(completePath(matched, declared, descriptionsOnly));
                    amended = true;
                }
                remaining = residual;
                if (result.size() + remaining.size() > MAX_PATHS) return compiled;
            }
            result.addAll(remaining);
        }
        return amended ? new LootModifierRule(compiled.id(), compiled.conditions(), result, "bytecode + declarative",
                compiled.candidates()) : compiled;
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
                parameters, tables, path.trigger(), path.notes(), path.draws(), path.possibleItems(), path.identityItems(), path.indexedDraws());
    }

    private static Path completePath(Path proved, Path declared, boolean descriptionsOnly) {
        boolean canSupplyEffect = proved.operation() == Operation.UNKNOWN && declared.operation() != Operation.UNKNOWN;
        boolean canSupplyItems = switch (proved.operation()) {
            case UNKNOWN_APPEND -> declared.operation() == Operation.APPEND_CANDIDATES || declared.operation() == Operation.UNKNOWN_APPEND;
            case UNKNOWN_REPLACE -> declared.operation() == Operation.REPLACE_CANDIDATES || declared.operation() == Operation.UNKNOWN_REPLACE;
            default -> false;
        } && proved.items().isEmpty() && proved.possibleItems().isEmpty() && !declared.items().isEmpty();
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
        if (conditions.size() == proved.notes().conditions().size()) return proved;
        return new Path(proved.tests(), proved.conditions(), proved.operation(), proved.chance(), proved.items(),
                proved.removedItem(), proved.parameters(), proved.tables(), proved.trigger(),
                new PathNotes(proved.notes().countsForCompletion(), conditions), proved.draws(), proved.possibleItems(), proved.identityItems(), proved.indexedDraws());
    }

    private List<Path> bindPaths(ResourceLocation id, Patch patch, JsonObject encoded) {
        List<Claim> claims = new ArrayList<>();
        List<Path> paths = new ArrayList<>();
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
                reportBinding(patch.file(), branch.id(), failure.getMessage());
                break;
            }

            LocationCheck location;
            try {
                location = branch.structures() == null ? null : location(branch.structures().resolve(encoded));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(patch.file(), branch.id(), failure.getMessage());
                claims.add(new Claim(target, null));
                continue;
            }

            var seed = new Scope(target instanceof TablePrefix(var prefix) && prefix.isEmpty()
                    ? List.of() : List.of(new TableTest(target, true)),
                    location == null ? List.of() : List.of(location));
            List<Scope> regions = subtractClaims(seed, claims);
            if (regions.size() > MAX_PATHS) break;
            claims.add(new Claim(target, location));

            BoundEffect effect;
            try {
                effect = bindEffect(id, branch, encoded);
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(patch.file(), branch.id(), failure.getMessage());
                continue;
            }
            if (effect.chance() == 0 || branch.items() instanceof CodecItems && effect.items().isEmpty()) continue;
            var additions = new ArrayList<Path>();
            for (Scope region : regions) addPaths(additions, region, branch, effect, parameters);
            if (paths.size() + additions.size() > MAX_PATHS) break;
            paths.addAll(additions);
        }
        return paths;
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
                    .orElseThrow(() -> new IllegalArgumentException("未知物品 " + itemId));
            var stack = new ItemStack(item);
            if (stack.isEmpty()) throw new IllegalArgumentException("产物为空 " + itemId);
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
        return new BoundEffect(chance, items, trigger, new PathNotes(branch.counts(), descriptions));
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
        return new Path(List.of(), scope.conditions(), operation, effect.chance(), effect.items(), null, null,
                parameters, scope.tables(), effect.trigger(), effect.notes());
    }

    private LocationCheck location(List<JsonElement> values) {
        var registry = server.registryAccess().registryOrThrow(Registries.STRUCTURE);
        Set<Holder<Structure>> structures = new LinkedHashSet<>();
        for (var value : values) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("结构应使用注册 ID 或标签");
            }
            String raw = value.getAsString();
            if (raw.startsWith("#")) {
                var key = TagKey.create(Registries.STRUCTURE, ResourceLocation.parse(raw.substring(1)));
                registry.getTag(key).orElseThrow(() -> new IllegalArgumentException("未知结构标签 " + raw))
                        .forEach(structures::add);
            } else {
                var key = ResourceKey.create(Registries.STRUCTURE, ResourceLocation.parse(raw));
                structures.add(registry.getHolder(key).orElseThrow(() -> new IllegalArgumentException("未知结构 " + raw)));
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
        if (schema == 1 && candidates != null) throw new IllegalArgumentException("候选记录需要 schema_version 2");
        var rawBindings = json.getAsJsonArray("condition_bindings");
        if (rawBindings != null && schema < 3) throw new IllegalArgumentException("条件绑定需要 schema_version 3");
        if (entries == null && candidates == null && rawBindings == null || entries != null && entries.size() > MAX_BRANCHES
                || entries != null && entries.isEmpty() && candidates == null && rawBindings == null) {
            throw new IllegalArgumentException("分支数量越界");
        }
        if (candidates != null && (candidates.isEmpty() || candidates.size() > MAX_PATHS)) {
            throw new IllegalArgumentException("候选记录数量越界");
        }
        List<Branch> branches = new ArrayList<>();
        Set<String> branchIds = new LinkedHashSet<>();
        for (var entry : entries == null ? List.<JsonElement>of() : entries.asList()) {
            var branch = entry.getAsJsonObject();
            String id = string(branch, "id");
            if (!KEY.matcher(id).matches() || !branchIds.add(id)) throw new IllegalArgumentException("无效或重复分支 ID");
            TableBinding tables = tables(branch.getAsJsonObject("tables"), descriptionsOnly);
            BranchOperation operation = switch (string(branch, "operation")) {
                case "append" -> BranchOperation.APPEND;
                case "replace" -> BranchOperation.REPLACE;
                case "replace_archaeology" -> BranchOperation.REPLACE_ARCHAEOLOGY;
                case "clear" -> BranchOperation.CLEAR;
                default -> throw new IllegalArgumentException("未知分支操作");
            };
            var probability = branch.getAsJsonObject("probability");
            if (!string(probability, "mode").equals("world_fact")) throw new IllegalArgumentException("未知概率模式");
            ItemBinding items = items(branch.getAsJsonObject("items"), operation == BranchOperation.CLEAR, descriptionsOnly);
            StructureBinding structures = null;
            if (branch.has("location_structures")) {
                var binding = branch.getAsJsonObject("location_structures");
                var fallback = binding.has("when_absent") ? binding.getAsJsonArray("when_absent").asList() : null;
                if (fallback != null && fallback.size() > MAX_IDS) throw new IllegalArgumentException("结构列表过大");
                structures = new StructureBinding(new CodecPath(string(binding, "from_codec_id_list")),
                        fallback == null ? null : List.copyOf(fallback));
            }
            List<Text> world = new ArrayList<>();
            if (branch.has("world_conditions")) {
                var rows = branch.getAsJsonArray("world_conditions");
                if (rows.size() > MAX_BRANCHES) throw new IllegalArgumentException("世界条件过多");
                for (JsonElement element : rows) {
                    var row = element.getAsJsonObject();
                    String label = string(row, "key");
                    if (!KEY.matcher(label).matches()) throw new IllegalArgumentException("无效的条件本地化键");
                    world.add(new Text(label, optionalPath(row, "threshold_from_codec"), flag(row, "assumption", false)));
                }
            }
            branches.add(new Branch(id, tables, operation, items, structures,
                    optionalPath(probability, "upper_bound_from_codec"), optionalPath(probability, "seed_threshold_from_codec"),
                    flag(branch, "counts_for_completion", true),
                    List.copyOf(world)));
        }
        return new Patch(file, type, version, descriptionsOnly, flag(json, "requires_origin", false),
                flag(json, "requires_player", false), List.copyOf(branches), candidates, parseBindings(file, rawBindings));
    }

    private static List<ConditionBinding> parseBindings(ResourceLocation file, @Nullable JsonArray entries) {
        if (entries == null) return List.of();
        if (entries.isEmpty() || entries.size() > MAX_BRANCHES) throw new IllegalArgumentException("条件绑定数量越界");
        Set<String> ids = new LinkedHashSet<>();
        List<ConditionBinding> result = new ArrayList<>();
        for (var element : entries) {
            String id = "condition_bindings";
            try {
                var row = element.getAsJsonObject();
                id = string(row, "id");
                if (!KEY.matcher(id).matches() || !ids.add(id)) throw new IllegalArgumentException("无效或重复绑定 ID");
                JsonElement predicate = row.get("predicate");
                CodecPath fromCodec = optionalPath(row, "predicate_from_codec");
                if (row.has("condition_type")) {
                    if ((predicate == null) == (fromCodec == null))
                        throw new IllegalArgumentException("外层条件需要唯一的谓词来源");
                    result.add(new ConditionBinding(id, ResourceLocation.parse(string(row, "condition_type")), row.get("matches"),
                            null, null, predicate, fromCodec, null, true));
                    continue;
                }
                String effect = string(row, "effect");
                if (!effect.equals("append") && !effect.equals("clear")) throw new IllegalArgumentException("未知内联效果");
                String assumption = row.has("assumption") ? string(row, "assumption") : null;
                if (assumption != null && !KEY.matcher(assumption).matches()) throw new IllegalArgumentException("无效的场景假设键");
                if ((assumption == null) == (predicate == null) || fromCodec != null)
                    throw new IllegalArgumentException("内联条件需要一个谓词或显式场景假设");
                var scope = tables(row.getAsJsonObject("tables"), true);
                if (scope instanceof CodecTables) throw new IllegalArgumentException("内联条件范围需要显式表 ID 或路径前缀");
                result.add(new ConditionBinding(id, null, null, scope, effect, predicate, null, assumption,
                        flag(row, "completes_trigger", true)));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(file, id, failure.getMessage());
            }
        }
        return List.copyOf(result);
    }

    private List<Candidate> readCandidates(ResourceLocation file, JsonArray entries, DynamicOps<JsonElement> ops) {
        var tables = Set.copyOf(server.reloadableRegistries().getKeys(Registries.LOOT_TABLE));
        var result = new ArrayList<Candidate>();
        Set<String> usedIds = new LinkedHashSet<>();
        for (int index = 0; index < entries.size(); index++) {
            String name = "[" + index + "]";
            try {
                var entry = entries.get(index).getAsJsonObject();
                name = string(entry, "id");
                if (!KEY.matcher(name).matches() || !usedIds.add(name)) throw new IllegalArgumentException("无效或重复候选 ID");
                result.add(bindCandidate(entry, tables, ops));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                reportBinding(file, name, failure.getMessage());
            }
        }
        return List.copyOf(result);
    }

    private static Candidate bindCandidate(JsonObject entry, Set<ResourceLocation> liveTables, DynamicOps<JsonElement> ops) {
        if (!(entry.get("tables") instanceof JsonObject scope) || scope.size() != 1) {
            throw new IllegalArgumentException("需要一种候选表范围");
        }
        Set<ResourceLocation> tables = new LinkedHashSet<>();
        if (scope.has("ids")) {
            var ids = ids(entries(scope, "ids"));
            for (var id : ids) {
                if (!liveTables.contains(id)) throw new IllegalArgumentException("未知战利品表 " + id);
                tables.add(id);
            }
        } else {
            String rawPrefix = string(scope, "prefix");
            if (!rawPrefix.contains(":")) throw new IllegalArgumentException("表前缀需要命名空间");
            var prefix = resourceId(rawPrefix);
            liveTables.stream().filter(id -> id.getNamespace().equals(prefix.getNamespace())
                    && id.getPath().startsWith(prefix.getPath())).forEach(tables::add);
        }
        if (tables.isEmpty()) throw new IllegalArgumentException("范围未命中战利品表");

        Set<ResourceLocation> items = new LinkedHashSet<>();
        for (var value : entries(entry, "items")) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("候选物品应为注册 ID 或物品标签");
            }
            String raw = value.getAsString();
            if (raw.startsWith("#")) {
                var tag = TagKey.create(Registries.ITEM, resourceId(raw.substring(1)));
                var members = BuiltInRegistries.ITEM.getTag(tag)
                        .orElseThrow(() -> new IllegalArgumentException("未知物品标签 " + raw));
                for (var holder : members) {
                    if (holder.value() == Items.AIR) continue;
                    items.add(BuiltInRegistries.ITEM.getKey(holder.value()));
                    if (items.size() > MAX_IDS) throw new IllegalArgumentException("候选物品展开超限");
                }
            } else {
                var id = resourceId(raw);
                if (BuiltInRegistries.ITEM.get(id) == Items.AIR) {
                    throw new IllegalArgumentException("无效候选物品 " + id);
                }
                items.add(id);
            }
            if (items.size() > MAX_IDS) throw new IllegalArgumentException("候选物品展开超限");
        }
        if (items.isEmpty()) throw new IllegalArgumentException("候选物品为空");
        List<LootItemCondition> conditions = new ArrayList<>();
        if (entry.has("conditions")) {
            for (var condition : entries(entry, "conditions")) {
                var parsed = LootItemCondition.DIRECT_CODEC.parse(ops, condition).getOrThrow(IllegalArgumentException::new);
                if (!(parsed instanceof LocationCheck)) throw new IllegalArgumentException("候选条件需要 location_check");
                conditions.add(parsed);
            }
        }
        return new Candidate(tables, items.stream().sorted().toList(), conditions, flag(entry, "counts_for_completion", false));
    }

    private static List<JsonElement> entries(JsonObject object, String key) {
        if (!(object.get(key) instanceof JsonArray values) || values.isEmpty() || values.size() > MAX_IDS) {
            throw new IllegalArgumentException("缺少列表或列表超限 " + key);
        }
        return values.asList();
    }

    private static TableBinding tables(@Nullable JsonObject tables, boolean descriptionsOnly) {
        if (tables == null && descriptionsOnly) return new PrefixTables("");
        if (tables == null || tables.size() != 1) throw new IllegalArgumentException("需要一种表范围");
        if (tables.has("ids")) return new ExplicitIds(ids(tables.getAsJsonArray("ids").asList()));
        if (tables.has("from_codec_id_list")) return new CodecTables(new CodecPath(string(tables, "from_codec_id_list")));
        String prefix = string(tables, "prefix");
        if (prefix.isEmpty() || ResourceLocation.tryBuild("minecraft", prefix) == null)
            throw new IllegalArgumentException("无效表路径前缀");
        return new PrefixTables(prefix);
    }

    private static @Nullable ItemBinding items(@Nullable JsonObject items, boolean clears, boolean descriptionsOnly) {
        if (clears || descriptionsOnly) {
            if (items != null) throw new IllegalArgumentException("此分支没有候选物品绑定");
            return null;
        }
        if (items == null || items.size() != 1) throw new IllegalArgumentException("需要一种候选物品绑定");
        if (items.has("ids")) return new ExplicitIds(ids(items.getAsJsonArray("ids").asList()));
        return new CodecItems(new CodecPath(string(items, "from_codec_item_list")));
    }

    private static String string(@Nullable JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("缺少字符串字段 " + key);
        }
        return value.getAsString();
    }

    private static boolean flag(JsonObject object, String key, boolean fallback) {
        var value = object.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("需要布尔字段 " + key);
        }
        return value.getAsBoolean();
    }

    private static @Nullable CodecPath optionalPath(JsonObject object, String key) {
        return object.has(key) ? new CodecPath(string(object, key)) : null;
    }

    private static List<JsonElement> readList(CodecPath path, JsonElement encoded) {
        var values = path.read(encoded);
        if (values.size() == 1 && values.getFirst().isJsonArray()) values = values.getFirst().getAsJsonArray().asList();
        if (values.size() > MAX_IDS) throw new IllegalArgumentException("Codec 数组过大");
        return values;
    }

    private static List<ResourceLocation> ids(List<JsonElement> values) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (var value : values) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Codec 列表元素应为注册 ID");
            }
            ids.add(resourceId(value.getAsString()));
        }
        return ids;
    }

    private static ResourceLocation resourceId(String value) {
        var id = ResourceLocation.tryParse(value);
        if (id == null) throw new IllegalArgumentException("无效的资源 ID " + value);
        return id;
    }

    private static void reportBinding(ResourceLocation file, String record, String reason) {
        if (REPORTED.add(file + "|" + record + "|" + reason)) {
            Constants.LOG.warn("{}GLM 声明绑定失败 {} / {}：{}", Constants.LOG_TAG, file, record, reason);
        }
    }

    private static double fraction(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("概率需要数字");
        }
        double fraction = value.getAsDouble();
        if (!Double.isFinite(fraction) || fraction < 0 || fraction > 1) throw new IllegalArgumentException("概率越界");
        return fraction;
    }

    private record Patch(ResourceLocation file, ResourceLocation type, @Nullable String version, boolean descriptionsOnly,
                         boolean requiresOrigin, boolean requiresPlayer, List<Branch> branches, @Nullable JsonArray candidates, List<ConditionBinding> bindings) {}
    private record ConditionBinding(String id, @Nullable ResourceLocation conditionType, @Nullable JsonElement matches,
                                    @Nullable TableBinding tables, @Nullable String effect, @Nullable JsonElement predicate,
                                    @Nullable CodecPath predicateFromCodec, @Nullable String assumption, boolean completesTrigger) {}
    private record Branch(String id, TableBinding tables, BranchOperation operation, @Nullable ItemBinding items, @Nullable StructureBinding structures,
                          @Nullable CodecPath upperBound, @Nullable CodecPath seedThreshold, boolean counts, List<Text> world) {}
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
    private record BoundEffect(double chance, List<ItemStack> items, Trigger trigger, PathNotes notes) {}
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
