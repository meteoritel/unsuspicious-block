package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootSmelting;
import com.meteorite.unsuspiciousblock.core.loottable.cache.BlackboxProbeFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest.Writer;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.cache.MeasurementFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.condition.ToolEnchantmentCondition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootPredicateReferences;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.StackReplacement;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.CompositeLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.providers.number.NumberProviders;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/** 读取编译器的生效源与外部事实，在编译程序之前签发测量指纹。 */
public final class MeasurementInputs {
    static final Comparator<LootInvocationAddress> ADDRESS_ORDER = Comparator
            .comparing((LootInvocationAddress address) -> address.kind().name())
            .thenComparing(LootInvocationAddress::entryId)
            .thenComparing(LootInvocationAddress::rootTable)
            .thenComparing(LootInvocationAddress::path, MeasurementInputs::comparePaths);

    private static final int MAX_NAMED_INPUTS = 256;
    private static final Set<String> WORLD_CONDITIONS = Set.of("location_check", "weather_check", "time_check",
            "entity_properties", "damage_source_properties");
    private static final Comparator<LootEnvironment.Read> WORLD_READ_ORDER = Comparator
            .comparing((LootEnvironment.Read read) -> read.entity().map(Enum::name).orElse(""))
            .thenComparing(LootEnvironment.Read::kind)
            .thenComparing(LootEnvironment.Read::truncate)
            .thenComparing(LootEnvironment.Read::offset);
    private static final Comparator<LootCallSite> CALL_SITE_ORDER = Comparator
            .comparing(LootCallSite::source)
            .thenComparing(LootCallSite::target)
            .thenComparing(LootCallSite::position)
            .thenComparing(site -> site.kind().name());

    private final ServerLevel level;
    private final LootTableSourceSnapshot tables;
    private final LootRuleSet rules;
    private final LootSignaturePolicy identity;
    private final RegistryOps<JsonElement> runtimeOps;
    private final RegistryOps<JsonElement> lootOps;
    private final RegistryOps<Tag> nbtOps;
    private final Set<ResourceLocation> visitedTables = new HashSet<>();
    private final Set<ResourceLocation> fullQueries = new HashSet<>();
    private final Set<ResourceLocation> predicates = new HashSet<>();
    private final LootPredicateReferences predicateReferences;
    private final boolean structureOnly;
    private Set<String> disabledMods;
    private final Set<ResourceLocation> functions = new HashSet<>();
    private final Set<ResourceLocation> scannedTags = new HashSet<>();
    private final Set<ResourceLocation> items = new TreeSet<>();
    private boolean probe;
    private boolean readsTool;
    private boolean readsLuck;
    private boolean readsSmelting;
    private boolean readsWorld;

    private MeasurementInputs(ServerLevel level, SimulationRequest request) {
        this(level, request.rules(), false);
    }

    private MeasurementInputs(ServerLevel level, LootProbabilitySimulationWorker.RuleInputs inputs, boolean structureOnly) {
        this.level = level;
        this.tables = inputs.tables();
        this.predicateReferences = tables.predicateReferences();
        this.rules = inputs.modifiers();
        this.identity = inputs.identity();
        this.structureOnly = structureOnly;
        this.runtimeOps = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
        this.lootOps = RegistryOps.create(JsonOps.INSTANCE, level.getServer().reloadableRegistries().get());
        this.nbtOps = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
    }

    /** 捕获真实掉落规则结构，独立于模拟资格、执行预算与动态试探证据。 */
    public static @Nullable LootCacheDigest observationStructure(ServerLevel level,
                                                                 LootProbabilitySimulationWorker.RuleInputs inputs,
                                                                 LootInvocationAddress address) {
        var structure = new MeasurementInputs(level, inputs, true);
        structure.disabledMods = Set.of();
        try {
            return LootCacheDigest.of(out -> {
                out.text("public-observation-v2");
                address(out, address);
                out.text(Services.PLATFORM.getPlatformName());
                ids(out, FeatureFlags.REGISTRY.toNames(level.enabledFeatures()));
                structure.table(out, address.rootTable());
                structure.fullQueries.add(address.rootTable());
                structure.modifiers(out, address.rootTable(), structure.rules.tableRules(address.rootTable()).ordered());
            });
        } catch (UncapturedInput unavailable) {
            Constants.LOG.debug("{}Runtime loot observation structure unavailable: table={} reason={}",
                    Constants.LOG_TAG, address.tableId(), unavailable.getMessage());
            return null;
        }
    }

    /** 某个依赖缺少稳定语义时返回空，由当前目录代次执行求值。 */
    public static @Nullable MeasurementFingerprint capture(ServerLevel level, SimulationRequest request) {
        // 中间栈的附魔能力只在请求内求值，注册原型无法代表这些输入。
        if (request.enchantments().requestScoped()) {
            return null;
        }
        var inputs = new MeasurementInputs(level, request);
        try {
            return new MeasurementFingerprint(request.tableId(), LootCacheDigest.of(writer -> inputs.write(writer, request)));
        } catch (UncapturedInput unavailable) {
            Constants.LOG.debug("{}Loot measurement cache: table={} input={} status=missing_fingerprint dependency={}",
                    Constants.LOG_TAG, request.tableId(), request.input().key(), unavailable.getMessage());
            return null;
        }
    }

    /** 终表抽样还依赖原表与已建模槽，须先绑定它们真正使用的轴，再按黑箱读集补齐。 */
    public static BlackboxProbeFingerprint.@Nullable Inputs probeInputs(ServerLevel level, SimulationRequest request) {
        var target = Objects.requireNonNull(request.probe());
        if (request.fingerprint() == null || target.livePosition() || request.personalRevision() != 0
                || target.modifiers().stream().anyMatch(rule -> rule.domain().codecDigest() == null)) {
            return null;
        }
        var inputs = new MeasurementInputs(level, request);
        inputs.probe = true;
        try {
            var fixed = LootCacheDigest.of(out -> inputs.write(out, request));
            var tool = LootCacheDigest.of(out -> inputs.writeTool(out, request));
            return new BlackboxProbeFingerprint.Inputs(request.tableId(), fixed, tool, request.input().params().luck(),
                    target, inputs.readsTool, inputs.readsLuck, inputs.readsWorld);
        } catch (UncapturedInput failure) {
            Constants.LOG.debug("{}Blackbox cache unavailable: table={} dependency={}",
                    Constants.LOG_TAG, request.tableId(), failure.getMessage());
            return null;
        }
    }

    private void write(Writer out, SimulationRequest request) {
        out.integer(MeasurementFingerprint.SEMANTIC_VERSION);
        out.integer(LootProbabilitySimulationJob.MEASUREMENT_ALGORITHM_VERSION);
        var plan = request.plan();
        var address = plan.address();
        disabledMods = Set.copyOf(plan.input().disabledMods());
        address(out, address);
        if (!probe) {
            out.text(plan.input().key());
        }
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
        optional(out, host.values().enchantmentActive(), MeasurementInputs::bool);
        optional(out, host.values().enchantmentLevel(), Writer::integer);
        optional(out, host.values().explosionRadius(), (writer, radius) ->
                writer.integer(Float.floatToRawIntBits(radius)));
        profile(out, plan.scenario().profile());
        if (!probe) {
            writeTool(out, request);
        }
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
            var addresses = entry.getValue().stream().sorted(ADDRESS_ORDER).toList();
            list(writer, addresses, MeasurementInputs::address);
        });
        if (probe) {
            for (var entry : children) {
                for (var child : entry.getValue()) {
                    var call = child.path().getLast();
                    if (!call.discovered()) continue;
                    table(out, child.tableId());
                    if (call.kind().runsModifiers()) {
                        var query = call.queriesChild() ? child.tableId() : plan.modifierTable();
                        modifiers(out, query, rules.forTable(query));
                    }
                }
            }
        }
        table(out, address.rootTable());
        table(out, address.tableId());
        var initial = Services.PLATFORM.initialLootQueryId();
        var inherited = initial;
        for (var call : address.path()) {
            table(out, call.source());
            table(out, call.target());
            if (call.kind() != LootCallSite.Kind.NATIVE_RAW) {
                var query = LootInvocationPlan.modifierQuery(call.source(), inherited, initial);
                modifiers(out, query, rules.forTable(query));
                inherited = rules.freshContext(call, query) == null ? query : initial;
            }
        }
        modifiers(out, plan.modifierTable(), plan.modifiers());
        world(out, plan);
        if (readsSmelting) smelting(out);
        list(out, List.copyOf(items), (writer, itemId) -> {
            id(writer, itemId);
            var prototypeComponents = tables.itemPrototypeComponentsDigest(itemId, nbtOps);
            if (prototypeComponents == null) {
                throw new UncapturedInput("item_components:" + itemId);
            }
            writer.digest(prototypeComponents);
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
        if (!probe) {
            number(out, profile.luck());
        }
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
    }

    private void writeTool(Writer out, SimulationRequest request) {
        var profile = request.plan().scenario().profile();
        stack(out, profile.tool());
        components(out, profile.tool());
        var effectiveLevels = new TreeMap<ResourceLocation, Integer>();
        request.enchantments().levels().forEach((enchantment, enchantmentLevel) ->
                effectiveLevels.put(enchantment.unwrapKey().orElseThrow(UncapturedInput::new).location(), enchantmentLevel));
        list(out, effectiveLevels.entrySet(), (writer, entry) -> {
            id(writer, entry.getKey());
            writer.integer(entry.getValue());
        });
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
        if (probe && !readsWorld) {
            return;
        }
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
        var shape = tables.shape(table);
        if (tables.hasPartialEncoding(table) || !structureOnly && !shape.known()) {
            throw new UncapturedInput("table:" + table);
        }
        var canonical = tables.canonicalTable(table);
        out.digest(canonical.digest());
        if (structureOnly || shape.stackReplacements().isEmpty()) {
            discover(out, canonical.json());
        } else {
            // 只有已建模且在生效表编码中出现的函数可进入测量缓存。
            Map<JsonElement, ArrayDeque<StackReplacement>> replacements = new HashMap<>();
            for (var replacement : shape.stackReplacements()) {
                var encoded = encode(LootItemFunctions.ROOT_CODEC, lootOps, replacement.function());
                var canonicalFunction = LootCodecCanonicalizer.json(encoded);
                replacements.computeIfAbsent(canonicalFunction, ignored -> new ArrayDeque<>()).addLast(replacement);
            }
            discover(out, canonical.json(), replacements);
            if (!replacements.isEmpty()) {
                throw new UncapturedInput("unmatched_stack_replacement");
            }
        }
        list(out, shape.calls(), (writer, call) -> {
            site(writer, call);
            table(writer, call.target());
        });
    }

    private void modifiers(Writer out, ResourceLocation table, List<LootModifierRule> applicable) {
        var enabled = applicable.stream().filter(rule -> !disabledMods.contains(rule.owner())).toList();
        list(out, enabled, (writer, rule) -> modifier(writer, rule, table));
    }

    private void modifier(Writer out, LootModifierRule rule, ResourceLocation table) {
        id(out, rule.id());
        out.text(rule.owner());
        if (structureOnly) {
            optional(out, rule.personalBinding(), (writer, binding) -> {
                writer.text(binding.provenance().sourceId());
                writer.text(binding.provenance().semanticVersion());
                equipment(writer, binding.rule().equipment());
                scope(writer, binding.rule().scope());
            });
        }
        conditions(out, rule.conditions());
        domain(out, rule, table, rule.domain());
    }

    private void domain(Writer out, LootModifierRule rule, ResourceLocation table, LootModifierRule.Domain domain) {
        if (!structureOnly && !domain.cacheable()) {
            throw new UncapturedInput("modifier:" + rule.id() + "@" + table);
        }
        var provenance = domain.provenance();
        out.text(provenance.tier().name());
        out.text(provenance.sourceId());
        out.text(provenance.semanticVersion());
        scope(out, domain.scope());
        optional(out, domain.codecDigest(), Writer::text);
        list(out, domain.stateTokens(), MeasurementInputs::stateToken);
        switch (domain.branches()) {
            case BranchModel.Exclusive exclusive -> {
                out.text("exclusive");
                number(out, exclusive.noOpMass());
            }
            case BranchModel.Sequential ignored -> out.text("sequential");
        }
        var branches = rules.effectiveBranches(rule, table);
        if (structureOnly) {
            observationBranches(out, branches, table);
            return;
        }
        list(out, branches, (writer, indexed) -> {
            branchInputs(writer, indexed);
            var branch = indexed.branch();
            notes(writer, branch.prerequisites());
            var effect = branch.effect();
            writer.text(effect.change().name());
            list(writer, effect.items(), this::stack);
            optional(writer, effect.removedItem(), (target, item) -> id(target, BuiltInRegistries.ITEM.getKey(item)));
            bool(writer, effect instanceof RuleEffect.WeightedSelect);
            list(writer, indexed.choices(), (target, ticket) -> {
                target.integer(ticket.index());
                var choice = ticket.choice();
                number(target, choice.weight());
                conditions(target, choice.conditions());
                list(target, choice.items(), this::stack);
            });
            optional(writer, effect.invocation(), (target, call) ->
                    draw(target, call.table(), call.kind(), call.freshContext(), table));
            optional(writer, effect.opaque(), this::opaque);
        });
    }

    private void branchInputs(Writer writer, LootRuleSet.EffectiveBranch indexed) {
        var branch = indexed.branch();
        writer.integer(indexed.index());
        scope(writer, branch.scope());
        list(writer, branch.inputTests(), (target, input) -> {
            optional(target, input.item(), (hash, item) -> id(hash, BuiltInRegistries.ITEM.getKey(item)));
            bool(target, input.present());
        });
        list(writer, branch.requirements(), MeasurementInputs::requirement);
        conditions(writer, branch.conditions());
        trigger(writer, branch.trigger());
    }

    // 见证账本独立绑定真实结构，保留其持久化的分支编码与完整票位。
    private void observationBranches(Writer out, List<LootRuleSet.EffectiveBranch> branches, ResourceLocation table) {
        list(out, branches, (writer, indexed) -> {
            branchInputs(writer, indexed);
            var branch = indexed.branch();
            bool(writer, branch.notes().countsForCompletion());
            var annotations = new ArrayList<>(branch.prerequisites());
            annotations.addAll(branch.notes().conditions());
            notes(writer, annotations);
            observationEffect(writer, branch.effect(), table);
        });
    }

    private void observationEffect(Writer out, RuleEffect effect, ResourceLocation query) {
        switch (effect) {
            case RuleEffect.NoOp ignored -> out.text("no_op");
            case RuleEffect.AppendItems(var stacks) -> {
                out.text("append_items");
                list(out, stacks, this::stack);
            }
            case RuleEffect.ReplaceAll(var stacks) -> {
                out.text("replace_all");
                list(out, stacks, this::stack);
            }
            case RuleEffect.RemoveItem(var item) -> {
                out.text("remove_item");
                id(out, BuiltInRegistries.ITEM.getKey(item));
            }
            case RuleEffect.WeightedSelect(var choices, var mode) -> {
                out.text("weighted_select");
                out.text(mode.name());
                list(out, choices, (writer, choice) -> {
                    number(writer, choice.weight());
                    list(writer, choice.items(), this::stack);
                    conditions(writer, choice.conditions());
                });
            }
            case RuleEffect.InvokeTable(var table, var merge, var kind, var fresh) -> {
                out.text("invoke_table");
                out.text(merge.name());
                draw(out, table, kind, fresh, query);
            }
            case RuleEffect.OpaqueEffect open -> {
                out.text("opaque_effect");
                opaque(out, open);
            }
        }
    }

    private void opaque(Writer out, RuleEffect.OpaqueEffect effect) {
        out.text(effect.mutation().name());
        switch (effect.outputScope()) {
            case ItemScope.Unrestricted ignored -> out.text("unrestricted");
            case ItemScope.Namespaces(var namespaces) -> {
                out.text("namespaces");
                out.integer(namespaces.size());
                namespaces.stream().sorted().forEach(out::text);
            }
            case ItemScope.Items(var scopedItems) -> {
                out.text("items");
                outputItems(out, scopedItems.stream().sorted().toList());
            }
        }
        outputItems(out, effect.openCandidates());
    }

    private void draw(Writer out, ResourceLocation target, LootCallSite.Kind kind,
                      @Nullable LootInvocationPlan.FreshContext fresh, ResourceLocation query) {
        out.text(kind.name());
        optional(out, fresh, (writer, context) -> writer.text(context.name()));
        table(out, target);
        if (!kind.runsModifiers()) return;
        var nestedQuery = fresh == null ? query : target;
        id(out, nestedQuery);
        boolean first = fullQueries.add(nestedQuery);
        bool(out, first);
        if (first) modifiers(out, nestedQuery, rules.forTable(nestedQuery));
    }

    private static void scope(Writer out, TableScope scope) {
        switch (scope) {
            case TableScope.Unrestricted ignored -> out.text("unrestricted");
            case TableScope.ExactTables(var ids) -> {
                out.text("exact_tables");
                ids(out, ids);
            }
            case TableScope.PrefixTables(var prefixes) -> {
                out.text("prefix_tables");
                var ordered = prefixes.stream().sorted(Comparator
                        .comparing(TableScope.Prefix::namespace, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(TableScope.Prefix::path)).toList();
                list(out, ordered, (writer, prefix) -> {
                    optional(writer, prefix.namespace(), Writer::text);
                    writer.text(prefix.path());
                });
            }
            case TableScope.Union(var exact, var prefixes) -> {
                out.text("union");
                scope(out, exact);
                scope(out, prefixes);
            }
        }
    }

    private static void trigger(Writer out, TriggerSpec trigger) {
        switch (trigger) {
            case TriggerSpec.ExactChance(var chance) -> {
                out.text("exact");
                number(out, chance);
            }
            case TriggerSpec.BoundedChance(var upper) -> {
                out.text("bounded");
                number(out, upper);
            }
            case TriggerSpec.WorldFact(var upper) -> {
                out.text("world_fact");
                optional(out, upper, MeasurementInputs::number);
            }
        }
    }

    private static void stateToken(Writer out, DynamicStateToken token) {
        out.text(token.namespace());
        out.text(token.key());
        out.text(token.digest());
    }

    private static void requirement(Writer out, ContextRequirement requirement) {
        switch (requirement) {
            case ContextRequirement.RequiresOrigin ignored -> out.text("origin");
            case ContextRequirement.RequiresEntity(var role) -> {
                out.text("entity");
                out.text(role.name());
            }
            case ContextRequirement.RequiresPlayer(var role) -> {
                out.text("player");
                out.text(role.name());
            }
            case ContextRequirement.RequiresBlockState ignored -> out.text("block_state");
            case ContextRequirement.RequiresTool ignored -> out.text("tool");
            case ContextRequirement.RequiresEquipment(var equipment) -> {
                out.text("equipment");
                equipment(out, equipment);
            }
        }
    }

    private static void equipment(Writer out, EquipmentRequirement equipment) {
        out.text(equipment.provider());
        id(out, equipment.item());
        out.text(equipment.role().name());
    }

    private void notes(Writer out, List<LootConditionInfo> notes) {
        list(out, notes, (writer, note) -> {
            if (!structureOnly && !note.identity().semantic()) throw new UncapturedInput();
            writer.text(note.identity().semantic() ? note.identity().key() : "");
            bool(writer, note.semantics() instanceof ConditionSemantics.Controlled);
            if (note.semantics() instanceof ConditionSemantics.Controlled(var mode)) {
                writer.text(mode.name());
                optional(writer, EquipmentRequirement.from(note), MeasurementInputs::equipment);
            }
            optional(writer, note.source(), this::condition);
        });
    }

    private void conditions(Writer out, List<LootItemCondition> conditions) {
        list(out, conditions, this::condition);
    }

    private void condition(Writer out, LootItemCondition condition) {
        var encoded = tables.canonicalConditionJson(condition);
        if (encoded == null) {
            throw new UncapturedInput("unencodable_condition");
        }
        json(out, encoded);
        if (structureOnly) discover(out, encoded);
        else conditionInputs(out, condition, encoded.getAsJsonObject());
    }

    private void conditionInputs(Writer out, LootItemCondition condition, JsonObject encoded) {
        if (writeConditionBinding(out, condition)) {
            return;
        }
        out.integer(0);
        switch (condition) {
            case CompositeLootItemCondition composite -> conditions(out, composite.terms);
            case InvertedLootItemCondition(var term) -> condition(out, term);
            default -> discover(out, encoded);
        }
    }

    private boolean writeConditionBinding(Writer out, LootItemCondition condition) {
        var semantic = rules.resolvedCondition(condition);
        readsTool |= condition.getReferencedContextParams().contains(LootContextParams.TOOL);
        var admission = rules.admission(condition);
        if (semantic == null && !(admission instanceof ConditionAdmission.Allowed)) {
            return false;
        }
        out.integer(1);
        optional(out, semantic, MeasurementInputs::conditionSemantic);
        bool(out, admission instanceof ConditionAdmission.Allowed);
        if (admission instanceof ConditionAdmission.Allowed(var source, var version, var contract)) {
            out.text(source);
            out.text(version);
            trialCondition(out, condition);
            readsLuck |= contract.readsLuck();
            bool(out, contract.readsLuck());
            bool(out, contract.readsQuery());
            var parameters = contract.additionalParams().stream().map(Object::toString).sorted().toList();
            list(out, parameters, Writer::text);
        }
        return true;
    }

    private static void trialCondition(Writer out, LootItemCondition condition) {
        var typeId = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        if (typeId == null) {
            throw new UncapturedInput("unregistered_condition");
        }
        out.text("condition_trial");
        id(out, typeId);
        out.integer(LootConditionTrials.ALGORITHM_VERSION);
        optional(out, Services.PLATFORM.getModVersion(typeId.getNamespace()), Writer::text);
    }

    private static void conditionSemantic(Writer out, LootConditionSemanticResult semantic) {
        if (!semantic.cacheable()) throw new UncapturedInput();
        out.text(semantic.origin());
        out.text(semantic.residual().name());
        scope(out, semantic.scope());
        out.text(semantic.basis().name());
        optional(out, semantic.trigger(), MeasurementInputs::trigger);
        optional(out, semantic.stateToken(), MeasurementInputs::stateToken);
        var description = semantic.description();
        if (description != null && description.semantics() instanceof ConditionSemantics.Controlled(var control)) {
            if (!description.identity().semantic()) throw new UncapturedInput();
            out.text(control.name());
            out.text(description.identity().key());
            optional(out, EquipmentRequirement.from(description), MeasurementInputs::equipment);
        } else {
            out.text("");
        }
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
        components(out, stack.getComponents());
    }

    private void components(Writer out, DataComponentMap components) {
        var values = components.stream().sorted(Comparator.comparing(component ->
                BuiltInRegistries.DATA_COMPONENT_TYPE.getResourceKey(component.type()).orElseThrow(UncapturedInput::new)
                        .location())).toList();
        out.integer(values.size());
        for (var component : values) {
            var id = BuiltInRegistries.DATA_COMPONENT_TYPE.getResourceKey(component.type())
                    .orElseThrow(UncapturedInput::new).location();
            id(out, id);
            var encoded = component.encodeValue(nbtOps).result().orElseThrow(UncapturedInput::new);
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
        discover(out, value, Map.of());
    }

    private static boolean mayBeNonzero(@Nullable JsonElement value) {
        if (value == null) return false;
        return !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || value.getAsDouble() != 0;
    }

    private void discover(Writer out, JsonElement value, Map<JsonElement, ArrayDeque<StackReplacement>> replacements) {
        if (value.isJsonArray()) {
            for (var element : value.getAsJsonArray()) {
                discover(out, element, replacements);
            }
        } else if (value instanceof JsonObject object) {
            readsLuck |= mayBeNonzero(object.get("quality")) || mayBeNonzero(object.get("bonus_rolls"));
            var function = resource(object, "function");
            var condition = resource(object, "condition");
            if (function != null) {
                readsTool |= external(function) || function.getPath().equals("apply_bonus");
                readsLuck |= external(function);
                if (external(function)) out.text(tables.contracts().fingerprint("function", function));
                var modeled = replacements.get(object);
                if (modeled != null) {
                    var replacement = modeled.removeFirst();
                    if (modeled.isEmpty()) {
                        replacements.remove(object);
                    }
                    out.text("first_raw_stack_v1");
                    optional(out, Services.PLATFORM.getModVersion(function.getNamespace()), Writer::text);
                    conditions(out, replacement.conditions());
                    return;
                }
                function(out, function, object);
            }
            if (condition != null) condition(out, condition, object);
            var type = resource(object, "type");
            if (type != null && external(type) && BuiltInRegistries.LOOT_POOL_ENTRY_TYPE.containsKey(type)) {
                out.text(tables.contracts().fingerprint("entry", type));
                out.text(tables.contracts().status("entry", type, object));
            }
            if (type != null) {
                var provider = BuiltInRegistries.LOOT_NUMBER_PROVIDER_TYPE.get(type);
                if (!structureOnly && provider != null && provider != NumberProviders.CONSTANT && provider != NumberProviders.UNIFORM
                        && provider != NumberProviders.BINOMIAL) throw new UncapturedInput();
            }
            if (!structureOnly && object.get("predicates") instanceof JsonObject subPredicates && subPredicates.keySet().stream()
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
            for (var entry : object.entrySet()) {
                discover(out, entry.getValue(), replacements);
            }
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
        if (external(function)) {
            String status = tables.contracts().status("function", function, object);
            out.text(status);
            if (structureOnly || status.equals("preserve_identity") || status.equals("set_count")) return;
            throw new UncapturedInput();
        }
        if (structureOnly && !function.getPath().equals("reference")) return;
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
        readsTool |= id.getPath().equals("match_tool") || id.getPath().equals("table_bonus");
        if (external(id)) {
            if (structureOnly) return;
            var decoded = LootItemCondition.DIRECT_CODEC.parse(lootOps, object).result().orElseThrow(UncapturedInput::new);
            if (writeConditionBinding(out, decoded)) {
                return;
            }
            if (decoded instanceof LootWorldCondition) {
                readsWorld = true;
                return;
            }
            readsTool |= decoded.getReferencedContextParams().contains(LootContextParams.TOOL);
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
            if (rules.conditionSemantics(decoded) instanceof ConditionSemantics.Controlled) {
                out.text("controlled_external");
                id(out, id);
                return;
            }
            throw new UncapturedInput("external_condition:" + id);
        } else if (id.getPath().equals("reference")) {
            var reference = requiredResource(object, "name");
            if (!predicates.add(reference)) return;
            checkNamedInputs();
            if (!predicateReferences.visit(reference, target -> condition(out, target))) {
                throw new UncapturedInput();
            }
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
        if (visitedTables.size() + functions.size() + predicates.size() > MAX_NAMED_INPUTS) {
            throw new UncapturedInput("named_input_budget");
        }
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
        LootTableSourceSnapshot.writeCanonicalJson(out, value);
    }

    private static void address(Writer out, LootInvocationAddress address) {
        out.text(address.kind().name());
        out.text(address.mode().name());
        id(out, address.entryId());
        id(out, address.rootTable());
        list(out, address.path(), MeasurementInputs::site);
    }

    private static int comparePaths(List<LootCallSite> first, List<LootCallSite> second) {
        int commonLength = Math.min(first.size(), second.size());
        for (int i = 0; i < commonLength; i++) {
            int order = CALL_SITE_ORDER.compare(first.get(i), second.get(i));
            if (order != 0) {
                return order;
            }
        }
        return Integer.compare(first.size(), second.size());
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
            this("unstable_or_unencodable_input");
        }

        private UncapturedInput(String dependency) {
            super(dependency, null, false, false);
        }
    }
}
