package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootSmelting;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest.Writer;
import com.meteorite.unsuspiciousblock.core.loottable.cache.MeasurementFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.condition.ToolEnchantmentCondition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.providers.number.NumberProviders;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/** 读取编译器的生效源与外部事实，使 L2 可在编译程序之前决定命中。 */
public final class MeasurementInputs {
    private static final int MAX_NAMED_INPUTS = 256;
    private static final Set<String> WORLD_CONDITIONS = Set.of("location_check", "weather_check", "time_check",
            "entity_properties", "damage_source_properties");
    private static final Comparator<LootEnvironment.Read> WORLD_READ_ORDER = Comparator
            .comparing((LootEnvironment.Read read) -> read.entity().map(Enum::name).orElse(""))
            .thenComparing(LootEnvironment.Read::kind)
            .thenComparing(LootEnvironment.Read::truncate)
            .thenComparing(LootEnvironment.Read::offset);

    private final ServerLevel level;
    private final LootTableSourceSnapshot tables;
    private final LootRuleSet rules;
    private final LootSignaturePolicy identity;
    private final RegistryOps<JsonElement> runtimeOps;
    private final RegistryOps<JsonElement> lootOps;
    private final Set<ResourceLocation> visitedTables = new HashSet<>();
    private final Set<ResourceLocation> predicates = new HashSet<>();
    private final Set<ResourceLocation> functions = new HashSet<>();
    private final Set<ResourceLocation> scannedTags = new HashSet<>();
    private final Set<ResourceLocation> items = new TreeSet<>();
    private boolean readsSmelting;
    private boolean readsWorld;

    private MeasurementInputs(ServerLevel level, SimulationRequest request) {
        this.level = level;
        this.tables = request.rules().tables();
        this.rules = request.rules().modifiers();
        this.identity = request.rules().identity();
        this.runtimeOps = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
        this.lootOps = RegistryOps.create(JsonOps.INSTANCE, level.getServer().reloadableRegistries().get());
    }

    /** 某个依赖缺少稳定语义时返回空，保留 L1 和即时求值通道。 */
    public static @Nullable MeasurementFingerprint capture(ServerLevel level, SimulationRequest request) {
        var inputs = new MeasurementInputs(level, request);
        try {
            return new MeasurementFingerprint(request.tableId(), LootCacheDigest.of(writer -> inputs.write(writer, request)));
        } catch (UncapturedInput ignored) {
            return null;
        }
    }

    private void write(Writer out, SimulationRequest request) {
        out.integer(MeasurementFingerprint.SEMANTIC_VERSION);
        out.integer(LootProbabilitySimulationJob.MEASUREMENT_ALGORITHM_VERSION);
        var plan = request.plan();
        var address = plan.address();
        address(out, address);
        out.text(plan.input().key());
        list(out, plan.input().enabledConditions(), Writer::text);
        list(out, plan.input().disabledMods(), Writer::text);
        out.text(Services.PLATFORM.getPlatformName());
        optional(out, Services.PLATFORM.initialLootQueryId(), MeasurementInputs::id);
        optional(out, plan.queryId(), MeasurementInputs::id);
        out.text(plan.scope().querySource().name());
        optional(out, plan.scope().freshContext(), (writer, context) -> writer.text(context.name()));
        optional(out, plan.scope().randomRoot(), MeasurementInputs::site);
        var host = plan.host();
        json(out, LootCodecCanonicalizer.json(encode(LootContextParamSets.CODEC, lootOps, host.parameters())));
        out.text(host.actor().name());
        bool(out, host.bound());
        var facts = host.facts().entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().getName())).toList();
        list(out, facts, (writer, entry) -> {
            id(writer, entry.getKey().getName());
            writer.text(entry.getValue().name());
        });
        profile(out, plan.input().params().applyTo(plan.scenario().profile(), level.registryAccess()));
        optional(out, tables.invocationContextPrior(address), (writer, prior) -> {
            optional(writer, prior.entity().orElse(null), (target, entity) -> target.text(entity.name()));
            id(writer, prior.dimension());
            ids(writer, prior.biomes());
            bool(writer, prior.truncate());
        });
        ids(out, FeatureFlags.REGISTRY.toNames(level.enabledFeatures()));
        var raw = request.rawTable();
        list(out, raw.items().stream().map(item -> item.signature().toStoredKey()).sorted().toList(), Writer::text);
        raw.items().forEach(item -> items.add(item.id()));
        list(out, raw.sourceGroups().keySet().stream().sorted().toList(), Writer::text);
        ids(out, raw.childTables());
        ids(out, request.catalogView().children());
        ids(out, request.catalogView().folded());
        var children = request.callGroups().entrySet().stream().sorted(Map.Entry.comparingByKey()).toList();
        list(out, children, (writer, entry) -> {
            id(writer, entry.getKey());
            list(writer, entry.getValue(), MeasurementInputs::address);
        });
        table(out, address.rootTable());
        table(out, address.tableId());
        for (var call : address.path()) {
            table(out, call.source());
            table(out, call.target());
            if (call.kind() != LootCallSite.Kind.NATIVE_RAW) {
                var parentRules = rules.forTable(call.source());
                list(out, parentRules, (writer, rule) -> modifier(writer, rule, call.source()));
            }
        }
        var modifiers = plan.modifiers().stream()
                .filter(rule -> !plan.input().disabledMods().contains(rule.id().getNamespace())).toList();
        list(out, modifiers, (writer, rule) -> modifier(writer, rule, address.tableId()));
        world(out, plan);
        if (readsSmelting) smelting(out);
        list(out, List.copyOf(items), (writer, itemId) -> {
            var item = BuiltInRegistries.ITEM.get(itemId);
            id(writer, itemId);
            writer.integer(item.getEnchantmentValue());
            components(writer, new ItemStack(item));
            ids(writer, identity.declarations().getOrDefault(itemId, List.of()));
        });
    }

    private void profile(Writer out, SimulationProfile profile) {
        var origin = profile.origin();
        optional(out, origin, (writer, point) -> {
            number(writer, point.x);
            number(writer, point.y);
            number(writer, point.z);
        });
        optional(out, profile.blockState(), (writer, state) ->
                json(writer, LootCodecCanonicalizer.json(encode(BlockState.CODEC, runtimeOps, state))));
        optional(out, profile.damageSource(), (writer, source) ->
                id(writer, source.typeHolder().unwrapKey().orElseThrow(UncapturedInput::new).location()));
        number(out, profile.explosionRadius());
        number(out, profile.luck());
        bool(out, profile.fishingContext());
        var conditions = profile.conditionOutcomes().entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().key())).toList();
        list(out, conditions, (writer, entry) -> {
            if (!entry.getKey().semantic()) throw new UncapturedInput();
            writer.text(entry.getKey().key());
            bool(writer, entry.getValue());
        });
        var defaults = profile.conditionTypeDefaults().entrySet().stream().sorted(Map.Entry.comparingByKey()).toList();
        list(out, defaults, (writer, entry) -> {
            id(writer, entry.getKey());
            bool(writer, entry.getValue());
        });
        stack(out, profile.tool());
        components(out, profile.tool());
    }

    private void world(Writer out, LootInvocationPlan plan) {
        if (readsWorld) {
            ids(out, tables.environmentDomain(false));
            ids(out, tables.environmentDomain(true));
        }
        var selection = plan.worldSelection();
        bool(out, selection.hasTool());
        bool(out, selection.mayHaveAttacker());
        bool(out, selection.mayHaveExplosionRadius());
        var biomes = selection.biomeDomains().entrySet().stream()
                .sorted(Comparator.comparingInt(entry -> entry.getKey().map(EntityTarget::ordinal).orElse(-1))).toList();
        list(out, biomes, (writer, entry) -> {
            optional(writer, entry.getKey().orElse(null), (target, entity) -> target.text(entity.name()));
            ids(writer, entry.getValue());
        });
        var domains = selection.executionDomains().entrySet().stream()
                .sorted(Map.Entry.comparingByKey(WORLD_READ_ORDER)).toList();
        list(out, domains, (writer, domain) -> {
            var read = domain.getKey();
            optional(writer, read.entity().orElse(null), (target, entity) -> target.text(entity.name()));
            writer.text(read.kind().name());
            bool(writer, read.truncate());
            writer.integer(read.offset().getX());
            writer.integer(read.offset().getY());
            writer.integer(read.offset().getZ());
            ids(writer, domain.getValue());
        });
    }

    private void table(Writer out, ResourceLocation table) {
        id(out, table);
        boolean first = visitedTables.add(table);
        bool(out, first);
        if (!first) return;
        checkNamedInputs();
        bool(out, tables.tableIds().contains(table));
        if (tables.hasPartialEncoding(table) || !tables.shape(table).known()) throw new UncapturedInput();
        inspect(out, tables.effectiveJson(table));
        list(out, tables.shape(table).calls(), (writer, call) -> {
            site(writer, call);
            table(writer, call.target());
        });
    }

    private void modifier(Writer out, LootModifierRule rule, ResourceLocation table) {
        id(out, rule.id());
        conditions(out, rule.conditions());
        var paths = rules.matchingPaths(rule, table);
        list(out, paths, this::path);
        var partition = rule.partition();
        bool(out, partition.covered());
        list(out, partition.terminals().stream().filter(terminal ->
                terminal.tables().stream().allMatch(test -> test.passes(table))).toList(), (writer, terminal) -> {
            if (terminal.incomplete()) throw new UncapturedInput();
            tests(writer, terminal.tests(), terminal.parameters());
            conditions(writer, terminal.conditions());
            spans(writer, terminal.random());
            bool(writer, terminal.unchanged());
        });
        list(out, paths, (writer, path) -> {
            var arm = partition.arms().stream().filter(value -> value.path() == path).findFirst();
            bool(writer, arm.isPresent());
            arm.ifPresent(value -> spans(writer, value.random()));
        });
    }

    private void path(Writer out, LootModifierRule.Path path) {
        if (path.operation().openOutputs()) throw new UncapturedInput();
        out.text(path.operation().name());
        out.text(path.trigger().name());
        number(out, path.chance());
        tests(out, path.tests(), path.parameters());
        conditions(out, path.conditions());
        list(out, path.notes().conditions(), (writer, note) -> {
            if (!note.identity().semantic()) throw new UncapturedInput();
            writer.text(note.identity().key());
            bool(writer, note.semantics() instanceof ConditionSemantics.Controlled);
            if (note.semantics() instanceof ConditionSemantics.Controlled(var mode)) {
                writer.text(mode.name());
                optional(writer, EquipmentRequirement.from(note), (target, equipment) -> {
                    target.text(equipment.provider());
                    id(target, equipment.item());
                    target.text(equipment.role().name());
                });
            }
            optional(writer, note.source(), this::condition);
        });
        list(out, path.items(), this::stack);
        optional(out, path.removedItem(), (writer, item) -> id(writer, BuiltInRegistries.ITEM.getKey(item)));
        outputItems(out, path.identityItems());
        outputItems(out, path.possibleItems());
        list(out, path.draws(), (writer, draw) -> {
            writer.text(draw.kind().name());
            optional(writer, draw.freshContext(), (target, context) -> target.text(context.name()));
            table(writer, draw.table());
        });
        list(out, path.indexedDraws(), (writer, draw) -> {
            writer.integer(draw.randomIndex());
            outputItems(writer, draw.choices());
        });
        list(out, path.weightedDraws(), (writer, draw) -> {
            writer.text(Long.toString(draw.rankCount()));
            list(writer, draw.choices(), (target, choice) -> {
                number(target, choice.weight());
                list(target, choice.items(), this::stack);
                outputItems(target, choice.identityItems());
                conditions(target, choice.conditions());
            });
        });
    }

    private void conditions(Writer out, List<LootItemCondition> conditions) {
        list(out, conditions, this::condition);
    }

    private void condition(Writer out, LootItemCondition condition) {
        inspect(out, encode(LootItemCondition.DIRECT_CODEC, lootOps, condition));
    }

    private static void tests(Writer out, List<LootModifierRule.InputTest> items,
                              List<LootModifierRule.ParameterTest> parameters) {
        list(out, items, (writer, test) -> {
            optional(writer, test.item(), (target, item) -> id(target, BuiltInRegistries.ITEM.getKey(item)));
            bool(writer, test.present());
        });
        list(out, parameters, (writer, test) -> {
            id(writer, test.parameter().getName());
            optional(writer, test.type(), (target, type) -> target.text(type.getName()));
            bool(writer, test.matches());
        });
    }

    private static void spans(Writer out, List<LootModifierRule.RandomSpan> spans) {
        list(out, spans, (writer, span) -> {
            writer.integer(span.draw());
            writer.text(Long.toString(span.size()));
            writer.text(Long.toString(span.start()));
            writer.text(Long.toString(span.end()));
        });
    }

    private void smelting(Writer out) {
        var matches = LootSmelting.capture(level);
        if (!matches.conditional().isEmpty()) throw new UncapturedInput();
        // 抽样预算使用全局最大产量，乘入同一个标量即可保留此依赖。
        out.integer(matches.first().values().stream().mapToInt(match -> LootSmelting.yieldPerInput(match.result()))
                .reduce(1, Math::max));
        var pending = new TreeSet<>(items);
        var outputs = new TreeMap<ResourceLocation, ItemStack>();
        while (!pending.isEmpty()) {
            var input = pending.pollFirst();
            if (outputs.containsKey(input)) continue;
            var result = matches.results(BuiltInRegistries.ITEM.get(input)).getFirst();
            outputs.put(input, result);
            if (!result.isEmpty()) pending.add(BuiltInRegistries.ITEM.getKey(result.getItem()));
        }
        list(out, outputs.entrySet(), (writer, entry) -> {
            id(writer, entry.getKey());
            stack(writer, entry.getValue());
            writer.integer(LootSmelting.yieldPerInput(entry.getValue()));
        });
    }

    private void stack(Writer out, ItemStack stack) {
        bool(out, !stack.isEmpty());
        if (stack.isEmpty()) return;
        items.add(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        inspect(out, encode(ItemStack.CODEC, runtimeOps, stack));
    }

    private void components(Writer out, ItemStack stack) {
        var ops = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
        var values = stack.getComponents().stream().sorted(Comparator.comparing(component ->
                BuiltInRegistries.DATA_COMPONENT_TYPE.getResourceKey(component.type()).orElseThrow(UncapturedInput::new)
                        .location())).toList();
        out.integer(values.size());
        for (var component : values) {
            var id = BuiltInRegistries.DATA_COMPONENT_TYPE.getResourceKey(component.type())
                    .orElseThrow(UncapturedInput::new).location();
            id(out, id);
            var encoded = component.encodeValue(ops).result().orElseThrow(UncapturedInput::new);
            out.tag(LootCodecCanonicalizer.component(NbtOps.INSTANCE, id.toString(), encoded));
        }
    }

    private void outputItems(Writer out, List<ResourceLocation> values) {
        list(out, values, MeasurementInputs::id);
        items.addAll(values);
    }

    private void inspect(Writer out, JsonElement value) {
        var canonical = LootCodecCanonicalizer.json(value);
        json(out, canonical);
        discover(out, canonical);
    }

    private void discover(Writer out, JsonElement value) {
        if (value.isJsonArray()) {
            value.getAsJsonArray().forEach(element -> discover(out, element));
        } else if (value instanceof JsonObject object) {
            var function = resource(object, "function");
            var condition = resource(object, "condition");
            if (function != null) function(out, function, object);
            if (condition != null) condition(out, condition, object);
            var type = resource(object, "type");
            if (type != null) {
                var provider = BuiltInRegistries.LOOT_NUMBER_PROVIDER_TYPE.get(type);
                if (provider != null && provider != NumberProviders.CONSTANT && provider != NumberProviders.UNIFORM
                        && provider != NumberProviders.BINOMIAL) throw new UncapturedInput();
            }
            if (object.get("predicates") instanceof JsonObject subPredicates && subPredicates.keySet().stream()
                    .map(ResourceLocation::tryParse).anyMatch(key -> key != null && external(key)
                            && BuiltInRegistries.ITEM_SUB_PREDICATE_TYPE.containsKey(key))) throw new UncapturedInput();
            if (ResourceLocation.withDefaultNamespace("item").equals(type)) {
                var item = resource(object, "name");
                if (item != null) items.add(item);
            }
            if (ResourceLocation.withDefaultNamespace("tag").equals(type)) {
                var tag = resource(object, "name");
                if (tag != null) {
                    var members = tables.tagMembers(TagKey.create(Registries.ITEM, tag));
                    list(out, members, (writer, member) -> id(writer, BuiltInRegistries.ITEM.getKey(member.value())));
                    members.forEach(member -> items.add(BuiltInRegistries.ITEM.getKey(member.value())));
                }
            }
            object.keySet().forEach(key -> discover(out, object.get(key)));
        } else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            var name = value.getAsString();
            if (name.startsWith("#")) {
                var tag = ResourceLocation.tryParse(name.substring(1));
                if (tag != null) tags(out, tag);
            } else {
                var id = ResourceLocation.tryParse(name);
                if (id != null && BuiltInRegistries.ITEM.containsKey(id)) items.add(id);
            }
        }
    }

    private void function(Writer out, ResourceLocation function, JsonObject object) {
        if (external(function)) throw new UncapturedInput();
        switch (function.getPath()) {
            case "reference" -> {
                var id = resource(object, "name");
                if (id == null || !functions.add(id)) return;
                checkNamedInputs();
                var value = level.getServer().reloadableRegistries().get().lookupOrThrow(Registries.ITEM_MODIFIER)
                        .get(ResourceKey.create(Registries.ITEM_MODIFIER, id)).orElseThrow(UncapturedInput::new).value();
                inspect(out, encode(LootItemFunctions.ROOT_CODEC, lootOps, value));
            }
            case "copy_custom_data" -> throw new UncapturedInput();
            case "furnace_smelt" -> readsSmelting = true;
            case "exploration_map" -> {
                items.add(ResourceLocation.withDefaultNamespace("filled_map"));
                var structure = object.has("destination") ? requiredResource(object, "destination")
                        : ExplorationMapFunction.DEFAULT_DESTINATION.location();
                tag(out, level.registryAccess().registryOrThrow(Registries.STRUCTURE), structure);
            }
            case "set_instrument" -> tag(out, BuiltInRegistries.INSTRUMENT,
                    requiredResource(object, "options"));
            case "set_enchantments" -> items.add(ResourceLocation.withDefaultNamespace("enchanted_book"));
            case "enchant_randomly", "enchant_with_levels" -> {
                items.add(ResourceLocation.withDefaultNamespace("enchanted_book"));
                boolean levels = function.getPath().equals("enchant_with_levels");
                boolean compatible = levels || !object.has("only_compatible") || object.get("only_compatible").getAsBoolean();
                var candidates = LootNativeFunctions.enchantmentOptions(level, object, lootOps)
                        .result().orElseThrow(UncapturedInput::new);
                if (candidates.stream().anyMatch(holder -> holder.unwrapKey().isEmpty())) throw new UncapturedInput();
                out.tag(LootNativeFunctions.enchantmentInput(candidates, compatible, levels ? Map.of() : null));
            }
            default -> { }
        }
    }

    private void condition(Writer out, ResourceLocation id, JsonObject object) {
        if (external(id)) {
            var decoded = LootItemCondition.DIRECT_CODEC.parse(lootOps, object).result().orElseThrow(UncapturedInput::new);
            if (decoded instanceof LootWorldCondition) {
                readsWorld = true;
                return;
            }
            if (decoded instanceof ToolEnchantmentCondition(var enchantment, int minimum, var threshold)) {
                id(out, enchantment.unwrapKey().orElseThrow(UncapturedInput::new).location());
                out.integer(minimum);
                threshold.ifPresent(chance -> {
                    for (int level = minimum; level <= ScenarioParams.MAX_ENCHANTMENT_LEVEL; level++) {
                        number(out, chance.calculate(level));
                    }
                });
                return;
            }
            var config = Services.PLATFORM.lootConfigurationChance(decoded);
            var query = Services.PLATFORM.lootSimulationTableCondition(decoded);
            if (config == null && query == null) throw new UncapturedInput();
            optional(out, config, MeasurementInputs::number);
            optional(out, query, MeasurementInputs::id);
        } else if (id.getPath().equals("reference")) {
            var reference = requiredResource(object, "name");
            if (!predicates.add(reference)) return;
            checkNamedInputs();
            var value = level.getServer().reloadableRegistries().get().lookupOrThrow(Registries.PREDICATE)
                    .get(ResourceKey.create(Registries.PREDICATE, reference)).orElseThrow(UncapturedInput::new).value();
            condition(out, value);
        } else if (WORLD_CONDITIONS.contains(id.getPath())) {
            readsWorld = true;
        }
    }

    private void tags(Writer out, ResourceLocation id) {
        if (!scannedTags.add(id)) return;
        tag(out, BuiltInRegistries.ITEM, id).ifPresent(values -> values.forEach(holder ->
                items.add(BuiltInRegistries.ITEM.getKey(holder.value()))));
        tag(out, BuiltInRegistries.BLOCK, id);
        tag(out, BuiltInRegistries.ENTITY_TYPE, id);
        tag(out, BuiltInRegistries.FLUID, id);
        tag(out, BuiltInRegistries.INSTRUMENT, id);
        var registries = level.registryAccess();
        tag(out, registries.registryOrThrow(Registries.BIOME), id);
        tag(out, registries.registryOrThrow(Registries.STRUCTURE), id);
        tag(out, registries.registryOrThrow(Registries.DAMAGE_TYPE), id);
        tag(out, registries.registryOrThrow(Registries.ENCHANTMENT), id);
    }

    private void checkNamedInputs() {
        if (visitedTables.size() + functions.size() + predicates.size() > MAX_NAMED_INPUTS) throw new UncapturedInput();
    }

    private static <T> Optional<HolderSet.Named<T>> tag(Writer out, Registry<T> registry, ResourceLocation id) {
        var tag = registry.getTag(TagKey.create(registry.key(), id));
        // 标签成员的绑定顺序会参与按索引抽取候选。
        optional(out, tag.orElse(null), (writer, members) ->
                list(writer, members.stream().toList(), (target, holder) ->
                        id(target, holder.unwrapKey().orElseThrow(UncapturedInput::new).location())));
        return tag;
    }

    private static ResourceLocation requiredResource(JsonObject object, String name) {
        var resource = resource(object, name);
        if (resource == null) throw new UncapturedInput();
        return resource;
    }

    private static @Nullable ResourceLocation resource(JsonObject object, String key) {
        var value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
        var name = value.getAsString();
        return ResourceLocation.tryParse(name.startsWith("#") ? name.substring(1) : name);
    }

    private static boolean external(ResourceLocation id) {
        return !id.getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE);
    }

    private static <T> JsonElement encode(Codec<T> codec, RegistryOps<JsonElement> ops, T value) {
        return codec.encodeStart(ops, value).result().orElseThrow(UncapturedInput::new);
    }

    private static void json(Writer out, JsonElement value) {
        if (value instanceof JsonObject object) {
            out.integer(0);
            list(out, object.keySet(), (writer, key) -> {
                writer.text(key);
                json(writer, object.get(key));
            });
        } else if (value.isJsonArray()) {
            out.integer(1);
            list(out, value.getAsJsonArray().asList(), MeasurementInputs::json);
        } else {
            out.integer(2);
            out.text(value.toString());
        }
    }

    private static void address(Writer out, LootInvocationAddress address) {
        out.text(address.kind().name());
        out.text(address.mode().name());
        id(out, address.entryId());
        id(out, address.rootTable());
        list(out, address.path(), MeasurementInputs::site);
    }

    private static void site(Writer out, LootCallSite site) {
        id(out, site.source());
        id(out, site.target());
        out.text(site.position());
        out.text(site.kind().name());
    }

    private static void ids(Writer out, Collection<ResourceLocation> values) {
        list(out, values.stream().sorted().toList(), MeasurementInputs::id);
    }

    private static void id(Writer out, ResourceLocation value) {
        out.text(value.toString());
    }

    private static void number(Writer out, double value) {
        out.text(Double.toHexString(value));
    }

    private static void bool(Writer out, boolean value) {
        out.integer(value ? 1 : 0);
    }

    private static <T> void optional(Writer out, @Nullable T value, BiConsumer<Writer, T> write) {
        bool(out, value != null);
        if (value != null) write.accept(out, value);
    }

    private static <T> void list(Writer out, Collection<T> values, BiConsumer<Writer, T> write) {
        out.integer(values.size());
        for (T value : values) write.accept(out, value);
    }

    private static final class UncapturedInput extends RuntimeException {
        private UncapturedInput() {
            super(null, null, false, false);
        }
    }
}
