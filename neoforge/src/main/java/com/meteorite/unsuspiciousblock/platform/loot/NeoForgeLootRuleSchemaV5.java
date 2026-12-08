package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement.PlayerRole;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.OpaqueMutationKind;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.TimeCheck;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class NeoForgeLootRuleSchemaV5 {
    private static final int SCHEMA = 5;
    private static final int MAX_CANDIDATES = 256;
    private static final String DIRECTORY = "loot_modifier_rules";
    private static final TableScope ARCHAEOLOGY = new TableScope.PrefixTables(Set.of(TableScope.Prefix.parse("archaeology/")));
    private static final Pattern KEY = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");
    private final AnalysisContext context;
    private final Map<ResourceLocation, Declaration> declarations;
    private final Map<ResourceLocation, String> conflicts = new HashMap<>();
    private final Set<ResourceLocation> tables;

    @SuppressWarnings("resource") // 结构与战利品表键来自当前服务端资源代。
    NeoForgeLootRuleSchemaV5(AnalysisContext context) {
        this.context = context;
        var server = context.server();
        var registered = new HashSet<>(server.reloadableRegistries().getKeys(Registries.LOOT_TABLE));
        registered.add(LootTableIdCondition.UNKNOWN_LOOT_TABLE);
        tables = Set.copyOf(registered);
        declarations = RuleDataPacks.load(server.getResourceManager(), DIRECTORY, "target_modifier", true, Set.of(1, 2, 3, 4, SCHEMA),
                (file, row) -> row.get("schema_version").getAsInt() == SCHEMA ? new Declaration(file, row) : null,
                conflicts::put);
    }

    @Nullable Binding bind(ResourceLocation id, @Nullable ResourceLocation type, Supplier<JsonObject> codec,
                           List<LootItemCondition> outer, @Nullable Domain base, NeoForgeLootConditionSemantics conditions) {
        var conflict = conflicts.get(id);
        if (conflict != null) throw new IllegalArgumentException(conflict);
        var declaration = declarations.get(id);
        if (declaration == null) return null;
        var row = declaration.json();
        var mode = LootRuleJson.string(row, "mode");
        if (mode.equals("standalone") && base != null || mode.equals("overlay") && base == null) return null;
        if (row.has("target_modifier_type") && !LootRuleJson.id(row.get("target_modifier_type")).equals(type)) {
            throw new IllegalArgumentException("target_modifier_type does not match " + type);
        }
        ModVersionRange.require(type == null ? id.getNamespace() : type.getNamespace(),
                LootRuleJson.optionalString(row, "mod_version_range"),
                LootRuleJson.optionalString(row, "mod_version"));
        return switch (mode) {
            case "standalone" -> new Binding(standalone(id, declaration, codec), outer);
            case "overlay" -> overlay(id, row, codec, outer, base, conditions);
            default -> throw new IllegalArgumentException("Unknown declaration mode: " + mode);
        };
    }

    private Domain standalone(ResourceLocation id, Declaration declaration, Supplier<JsonObject> codec) {
        var row = declaration.json();
        var scope = tableScope(row.get("tables"), codec);
        var requirements = requirements(row);
        String model = row.has("branch_model") ? LootRuleJson.string(row, "branch_model") : "sequential";
        var branches = new ArrayList<RuleBranch>();
        var selectors = new ArrayList<Selector>();
        var ids = new HashSet<String>();
        for (var entry : LootRuleJson.entries(row, "branches")) {
            var branch = LootRuleJson.object(entry);
            String name = identifier(branch, ids);
            var bound = bindBranch(id, name, branch, scope, requirements, codec);
            if (model.equals("first_matching")) {
                if (bound.stream().anyMatch(step -> !step.requirements().equals(requirements))) {
                    throw new IllegalArgumentException("first_matching requires shared context requirements");
                }
                var guarded = new ArrayList<RuleBranch>();
                for (var step : bound) guarded.add(excludeEarlier(step, selectors));
                for (var step : bound) selectors.add(new Selector(step.scope(), step.conditions()));
                bound = guarded;
            }
            branches.addAll(bound);
        }
        if (branches.isEmpty()) throw new IllegalArgumentException("standalone requires branches");
        var candidates = candidates(id, row, scope, codec, branches);
        BranchModel branchModel = switch (model) {
            case "sequential", "first_matching" -> new BranchModel.Sequential(concat(branches, candidates));
            case "exclusive" -> {
                if (!candidates.isEmpty()) throw new IllegalArgumentException("Grouped candidates require a sequential branch model");
                double mass = row.has("no_op_mass") ? LootRuleJson.probability(row.get("no_op_mass")) : 0;
                yield new BranchModel.Exclusive(branches, mass);
            }
            default -> throw new IllegalArgumentException("Unknown branch_model: " + model);
        };
        var provenance = new RuleProvenance(RuleProvenance.Tier.DATAPACK_INSTANCE, declaration.file().toString(), Integer.toString(SCHEMA));
        return new Domain(provenance, scope, branchModel);
    }

    private List<RuleBranch> bindBranch(ResourceLocation id, String name, JsonObject row, TableScope scope,
            List<ContextRequirement> shared, Supplier<JsonObject> codec) {
        scope = scope.intersect(tableScope(row.get("tables"), codec));
        var requirements = concat(shared, requirements(row));
        var conditions = new ArrayList<>(LootRuleJson.predicates(row, context.ops()));
        if (row.has("location_structures")) {
            conditions.add(structureCondition(LootRuleJson.object(row.get("location_structures")), codec));
        }
        var annotations = notes(id, name, row, codec);
        var trigger = trigger(row, codec);
        var notes = new RuleBranch.BranchNotes(LootRuleJson.flag(row, "counts_for_completion", true), annotations);
        var effect = effect(row);
        var effects = new LootDeclaredEffects(context.ops(), codec);
        if (!effect.kind().equals("replace_archaeology")) {
            return List.of(new RuleBranch(scope, List.of(), requirements, conditions, trigger,
                    effects.bind(effect.kind(), effect.data()), notes));
        }

        // 考古前缀在本代注册表内求补集，普通宿主保留追加语义。
        var regular = new TableScope.ExactTables(tables.stream().filter(scope::includes)
                .filter(table -> !ARCHAEOLOGY.includes(table)).collect(Collectors.toSet()));
        return List.of(
                new RuleBranch(scope.intersect(ARCHAEOLOGY), List.of(), requirements, conditions, trigger,
                        effects.bind("replace_all", effect.data()), notes),
                new RuleBranch(regular, List.of(), requirements, conditions, trigger,
                        effects.bind("append", effect.data()), notes));
    }

    private RuleBranch excludeEarlier(RuleBranch step, List<Selector> selectors) {
        var conditions = new ArrayList<>(step.conditions());
        for (var selector : selectors) {
            var overlap = step.scope().intersect(selector.scope());
            if (overlap.isEmpty()) continue;
            if (!selector.conditions().stream().allMatch(NeoForgeLootRuleSchemaV5::deterministicSelector)) {
                throw new IllegalArgumentException("first_matching requires deterministic selection conditions");
            }
            var conjunction = new ArrayList<>(selector.conditions());
            if (!overlap.equals(step.scope())) {
                var matches = tables.stream().filter(overlap::includes).sorted()
                        .map(table -> LootTableIdCondition.builder(table).build()).toList();
                if (matches.isEmpty()) continue;
                conjunction.add(disjunction(matches));
            }
            if (conjunction.isEmpty()) return new RuleBranch(NeoForgeLootOuterConditions.EMPTY, step.inputTests(),
                    step.requirements(), conditions, step.trigger(), step.effect(), step.notes());
            conditions.add(InvertedLootItemCondition.invert(conjunction.size() == 1
                    ? conjunction::getFirst
                    : AllOfCondition.allOf(conjunction.stream().map(condition -> (LootItemCondition.Builder) () -> condition)
                            .toArray(LootItemCondition.Builder[]::new))).build());
        }
        return new RuleBranch(step.scope(), step.inputTests(), step.requirements(), conditions,
                step.trigger(), step.effect(), step.notes());
    }

    private static boolean deterministicSelector(LootItemCondition condition) {
        return switch (condition) {
            case LootTableIdCondition ignored -> true;
            case LocationCheck ignored -> true;
            case LootWorldCondition ignored -> true;
            case WeatherCheck ignored -> true;
            case TimeCheck ignored -> true;
            case AllOfCondition all -> all.terms.stream().allMatch(NeoForgeLootRuleSchemaV5::deterministicSelector);
            case AnyOfCondition any -> any.terms.stream().allMatch(NeoForgeLootRuleSchemaV5::deterministicSelector);
            case InvertedLootItemCondition inverted -> deterministicSelector(inverted.term());
            default -> false;
        };
    }

    private static LootItemCondition disjunction(List<LootItemCondition> terms) {
        return terms.size() == 1 ? terms.getFirst() : AnyOfCondition.anyOf(
                terms.stream().map(term -> (LootItemCondition.Builder) () -> term).toArray(LootItemCondition.Builder[]::new)).build();
    }

    private Binding overlay(ResourceLocation id, JsonObject row, Supplier<JsonObject> codec, List<LootItemCondition> outer,
                            Domain base, NeoForgeLootConditionSemantics semantics) {
        if (row.has("branches") || row.has("tables") || row.has("context_requirements") || row.has("branch_model")
                || !requirements(row).isEmpty()) {
            throw new IllegalArgumentException("overlay accepts annotations, condition_bindings and candidates");
        }
        var boundOuter = bindOuter(row, codec, outer, semantics);
        var original = base.branches();
        var addedNotes = notes(id, "overlay", row, codec);
        var branches = original.branches().stream().map(branch -> new RuleBranch(branch.scope(), branch.inputTests(),
                branch.requirements(), branch.conditions(), branch.trigger(), branch.effect(), new RuleBranch.BranchNotes(
                branch.notes().countsForCompletion(), concat(branch.notes().conditions(), addedNotes)))).toList();
        var candidates = candidates(id, row, base.scope(), codec, branches);
        BranchModel model = switch (original) {
            case BranchModel.Exclusive exclusive -> {
                if (!candidates.isEmpty()) throw new IllegalArgumentException("Grouped candidates require a sequential base");
                yield new BranchModel.Exclusive(branches, exclusive.noOpMass());
            }
            case BranchModel.Sequential ignored -> new BranchModel.Sequential(concat(branches, candidates));
        };
        return new Binding(new Domain(base.provenance(), base.scope(), model, base.codecDigest(),
                base.stateTokens(), base.cacheable()), boundOuter);
    }

    private List<LootItemCondition> bindOuter(JsonObject row, Supplier<JsonObject> codec,
            List<LootItemCondition> outer, NeoForgeLootConditionSemantics semantics) {
        var result = new ArrayList<>(outer);
        var matched = new HashSet<Integer>();
        for (var entry : LootRuleJson.entries(row, "condition_bindings")) {
            var binding = LootRuleJson.object(entry);
            var type = LootRuleJson.id(LootRuleJson.required(binding, "condition_type"));
            if (binding.has("predicate") == binding.has("predicate_from_codec")) {
                throw new IllegalArgumentException("An outer condition requires one predicate source");
            }
            var indexes = new ArrayList<Integer>();
            for (int index = 0; index < outer.size(); index++) {
                var condition = outer.get(index);
                if (!type.equals(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType()))
                        || LootConditionHandlers.get(type) != null) continue;
                var resolved = semantics.resolveCondition(condition, context.ops());
                if (resolved != null && resolved.cacheable()) continue;
                if (binding.has("matches") && !binding.get("matches").equals(
                        LootItemCondition.DIRECT_CODEC.encodeStart(context.ops(), condition).getOrThrow())) continue;
                indexes.add(index);
            }
            if (indexes.size() != 1 || !matched.add(indexes.getFirst())) {
                throw new IllegalArgumentException("Expected one unresolved outer condition for " + type);
            }
            JsonElement predicate = binding.has("predicate") ? binding.get("predicate")
                    : new CodecPath(LootRuleJson.string(binding, "predicate_from_codec")).single(codec.get());
            result.set(indexes.getFirst(), LootRuleJson.predicate(predicate, context.ops()));
        }
        return List.copyOf(result);
    }

    private List<RuleBranch> candidates(ResourceLocation id, JsonObject row, TableScope scope, Supplier<JsonObject> codec,
                                        List<RuleBranch> branches) {
        var result = new ArrayList<RuleBranch>();
        var ids = new HashSet<String>();
        for (var entry : LootRuleJson.entries(row, "candidates")) {
            var candidate = LootRuleJson.object(entry);
            var name = identifier(candidate, ids);
            var candidateScope = scope.intersect(tableScope(candidate.get("tables"), codec));
            var conditions = LootRuleJson.predicates(candidate, context.ops());
            var items = candidateItems(LootRuleJson.array(LootRuleJson.required(candidate, "items")));
            boolean counts = LootRuleJson.flag(candidate, "counts_for_completion", false);
            boolean matched = false;
            // 候选组保留宿主分支的门控。清空能力只由宿主分支表达，封闭分支的产物由其自身效果决定。
            for (var branch : branches) {
                if (!(branch.effect() instanceof RuleEffect.OpaqueEffect)) continue;
                var shared = branch.scope().intersect(candidateScope);
                if (shared.isEmpty()) continue;
                matched = true;
                var notes = new RuleBranch.BranchNotes(counts, concat(branch.notes().conditions(), notes(id, name, candidate, codec)));
                result.add(new RuleBranch(shared, branch.inputTests(), branch.requirements(), concat(branch.conditions(), conditions),
                        branch.trigger(), new RuleEffect.OpaqueEffect(OpaqueMutationKind.APPEND_ONLY, items), notes));
            }
            if (!matched && !candidateScope.isEmpty()) {
                throw new IllegalArgumentException("Candidate group requires an overlapping open effect: " + name);
            }
        }
        return result;
    }

    private static List<ResourceLocation> candidateItems(List<JsonElement> values) {
        var items = new LinkedHashSet<ResourceLocation>();
        for (var entry : values) {
            String raw = LootRuleJson.string(entry);
            if (raw.startsWith("#")) {
                var key = TagKey.create(Registries.ITEM, ResourceLocation.parse(raw.substring(1)));
                var tag = BuiltInRegistries.ITEM.getTag(key)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown candidate item tag: " + raw));
                for (var holder : tag) {
                    if (holder.value() == Items.AIR) continue;
                    items.add(BuiltInRegistries.ITEM.getKey(holder.value()));
                    if (items.size() > MAX_CANDIDATES) throw new IllegalArgumentException("Too many open candidate items");
                }
            } else {
                items.add(BuiltInRegistries.ITEM.getKey(LootRuleJson.item(entry)));
                if (items.size() > MAX_CANDIDATES) throw new IllegalArgumentException("Too many open candidate items");
            }
        }
        if (items.isEmpty()) throw new IllegalArgumentException("Empty candidate item group");
        return List.copyOf(items);
    }

    private static TableScope tableScope(@Nullable JsonElement value, Supplier<JsonObject> codec) {
        if (value instanceof JsonObject row && row.size() == 1 && LootRuleJson.flag(row, "unrestricted", false)) {
            return TableScope.Unrestricted.INSTANCE;
        }
        return LootRuleJson.scope(value, codec);
    }

    private static List<ContextRequirement> requirements(JsonObject row) {
        var spec = row.has("context_requirements") ? LootRuleJson.object(row.get("context_requirements")) : row;
        var requirements = new ArrayList<ContextRequirement>();
        if (LootRuleJson.flag(spec, "requires_origin", false)) requirements.add(new ContextRequirement.RequiresOrigin());
        var role = LootRuleJson.optionalString(spec, "player_role");
        if (LootRuleJson.flag(spec, "requires_player", role != null)) {
            requirements.add(new ContextRequirement.RequiresPlayer(role == null ? PlayerRole.THIS_ENTITY
                    : PlayerRole.valueOf(role.toUpperCase(Locale.ROOT))));
        } else if (role != null) {
            throw new IllegalArgumentException("player_role conflicts with requires_player: false");
        }
        if (LootRuleJson.flag(spec, "requires_block_state", false)) requirements.add(new ContextRequirement.RequiresBlockState());
        if (LootRuleJson.flag(spec, "requires_tool", false)) requirements.add(new ContextRequirement.RequiresTool());
        return List.copyOf(requirements);
    }

    private static List<LootConditionInfo> notes(ResourceLocation id, String name, JsonObject row, Supplier<JsonObject> codec) {
        var notes = new ArrayList<LootConditionInfo>();
        if (row.has("assumption")) {
            String key = LootRuleJson.string(row, "assumption");
            var assumption = note(id, name, key, true, null);
            if (row.has("necessary_equipped_item")) {
                var equipment = LootRuleJson.object(row.get("necessary_equipped_item"));
                String provider = LootRuleJson.string(equipment, "provider");
                var item = BuiltInRegistries.ITEM.getKey(LootRuleJson.item(LootRuleJson.required(equipment, "item")));
                var role = EquipmentRequirement.Role.valueOf(LootRuleJson.string(equipment, "player").toUpperCase(Locale.ROOT));
                assumption = new EquipmentRequirement(provider, item, role).attach(assumption);
            }
            notes.add(assumption);
        } else if (row.has("necessary_equipped_item") || row.has("completes_trigger")) {
            throw new IllegalArgumentException("Equipment and trigger completion require an assumption");
        }
        for (var entry : LootRuleJson.entries(row, "world_conditions")) {
            var fact = LootRuleJson.object(entry);
            var threshold = optionalProbability(fact, "threshold_from_codec", codec);
            notes.add(note(id, name, LootRuleJson.string(fact, "key"), LootRuleJson.flag(fact, "assumption", false), threshold));
        }
        return List.copyOf(notes);
    }

    private static LootConditionInfo note(ResourceLocation id, String name, String key, boolean controlled, @Nullable Double threshold) {
        if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("Invalid translation key: " + key);
        String formatted = threshold == null ? "" : String.format(Locale.ROOT, "%.3g%%", threshold * 100);
        var label = threshold == null ? Component.translatable(key) : Component.translatable(key, formatted);
        var semantics = controlled ? new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.HYPOTHETICAL)
                : new ConditionSemantics.Unknown("world_fact");
        return new LootConditionInfo(id, label, null).withSemantics(semantics)
                .withIdentity(new ConditionIdentity(id + "/" + name + "/" + key + "/" + threshold, true));
    }

    private static TriggerSpec trigger(JsonObject row, Supplier<JsonObject> codec) {
        boolean complete = LootRuleJson.flag(row, "completes_trigger", false);
        if (!row.has("probability")) {
            return row.has("assumption") && !complete ? new TriggerSpec.WorldFact(null) : new TriggerSpec.ExactChance(1);
        }
        var spec = LootRuleJson.object(row.get("probability"));
        var fromCodec = optionalProbability(spec, "upper_bound_from_codec", codec);
        var seed = optionalProbability(spec, "seed_threshold_from_codec", codec);
        String mode = LootRuleJson.string(spec, "mode");
        if (seed != null && !mode.equals("world_fact")) throw new IllegalArgumentException("A seed threshold requires world_fact");
        if (fromCodec != null && spec.has("upper_bound")) throw new IllegalArgumentException("Conflicting probability bounds");
        Double upper = fromCodec;
        if (fromCodec != null) upper = TriggerSpec.ExactChance.fromFloat(fromCodec.floatValue()).probability();
        else if (spec.has("upper_bound")) upper = LootRuleJson.probability(spec.get("upper_bound"));
        return switch (mode) {
            case "exact" -> {
                if (upper != null) throw new IllegalArgumentException("An exact chance does not accept an upper bound");
                yield new TriggerSpec.ExactChance(LootRuleJson.probability(LootRuleJson.required(spec, "chance")));
            }
            case "upper_bound" -> {
                if (upper == null) throw new IllegalArgumentException("upper_bound mode requires an upper bound");
                yield complete ? new TriggerSpec.ExactChance(upper) : new TriggerSpec.BoundedChance(upper);
            }
            case "world_fact" -> {
                if (seed != null && seed == 0) yield new TriggerSpec.ExactChance(0);
                yield complete ? new TriggerSpec.ExactChance(upper == null ? 1 : upper) : new TriggerSpec.WorldFact(upper);
            }
            default -> throw new IllegalArgumentException("Unknown probability mode: " + mode);
        };
    }

    private static @Nullable Double optionalProbability(JsonObject row, String key, Supplier<JsonObject> codec) {
        return row.has(key) ? LootRuleJson.probability(new CodecPath(LootRuleJson.string(row, key)).single(codec.get())) : null;
    }

    @SuppressWarnings("resource") // 结构注册表的生命周期由服务端持有。
    private LootItemCondition structureCondition(JsonObject row, Supplier<JsonObject> codec) {
        List<JsonElement> values;
        var path = LootRuleJson.optionalString(row, "from_codec_id_list");
        if (path == null) {
            values = LootRuleJson.array(LootRuleJson.required(row, "ids"));
        } else {
            try {
                values = LootRuleJson.codecList(path, codec.get());
            } catch (CodecPath.MissingField missing) {
                if (!row.has("when_absent")) throw missing;
                values = LootRuleJson.array(row.get("when_absent"));
            }
        }
        var registry = context.server().registryAccess().registryOrThrow(Registries.STRUCTURE);
        var structures = new LinkedHashSet<Holder<Structure>>();
        for (var entry : values) {
            String raw = LootRuleJson.string(entry);
            if (raw.startsWith("#")) {
                var key = TagKey.create(Registries.STRUCTURE, ResourceLocation.parse(raw.substring(1)));
                registry.getTag(key).orElseThrow(() -> new IllegalArgumentException("Unknown structure tag: " + raw))
                        .forEach(structures::add);
            } else {
                var key = ResourceKey.create(Registries.STRUCTURE, LootRuleJson.id(entry));
                structures.add(registry.getHolder(key).orElseThrow(() -> new IllegalArgumentException("Unknown structure: " + raw)));
            }
        }
        return LoadedLootLocation.structurePieceCondition(List.copyOf(structures));
    }

    private static Effect effect(JsonObject row) {
        if (row.has("effect") == row.has("operation")) throw new IllegalArgumentException("Expected one effect or operation");
        if (row.get("effect") instanceof JsonObject effect) return new Effect(LootRuleJson.string(effect, "kind"), effect);
        return new Effect(LootRuleJson.string(row, row.has("effect") ? "effect" : "operation"), row);
    }

    private static String identifier(JsonObject row, Set<String> ids) {
        var key = LootRuleJson.string(row, "id");
        if (!KEY.matcher(key).matches() || !ids.add(key)) throw new IllegalArgumentException("Invalid or duplicate ID: " + key);
        return key;
    }

    private static <T> List<T> concat(List<T> first, List<T> second) {
        var joined = new ArrayList<>(first);
        joined.addAll(second);
        return List.copyOf(joined);
    }

    record Binding(Domain domain, List<LootItemCondition> conditions) {}
    private record Declaration(ResourceLocation file, JsonObject json) {}
    private record Selector(TableScope scope, List<LootItemCondition> conditions) {}
    private record Effect(String kind, JsonObject data) {}
}
