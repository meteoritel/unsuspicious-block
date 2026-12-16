package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import java.util.Optional;
import net.minecraft.world.item.ItemStack;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.PersonalBinding;
import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierRuntimeProfiler;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks.Candidate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionAdmission;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ItemScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Diagnostic;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootModifierSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Entry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Layer;
import com.meteorite.unsuspiciousblock.platform.loot.LootSpiSelection.Attempt;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

/** 以 NeoForge 当前调度顺序向目录发布五层解析得到的领域规则。 */
public final class NeoForgeLootPipeline {
    private static final String SEMANTIC_VERSION = "1";
    private final Generation generation;
    private final Map<ResourceLocation, IGlobalLootModifier> modifiers;
    private final LootRuleCapture capture;
    private volatile ActiveRules diagnosticSource;

    private NeoForgeLootPipeline(MinecraftServer server) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        var context = new AnalysisContext(server, ops);
        var spi = LootSemanticsRegistry.snapshot();
        var conditions = NeoForgeLootConditionSemantics.capture(context, spi);
        var active = (ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        modifiers = Map.copyOf(active.unsuspiciousblock$rules());
        var slots = new ArrayList<Slot>();
        active.unsuspiciousblock$rules().forEach((id, modifier) ->
                slots.add(new Slot(slots.size(), id, modifier, new NeoForgeLootCodec(modifier, ops))));
        generation = new Generation(context, spi, List.copyOf(slots),
                new NeoForgeLootTypeTemplates(server.getResourceManager()), new LootRuleDeclarations(context));
        long revision = NeoForgeLootConditionSemantics.configRevision();
        var phases = generation.slots().stream().map(slot -> new PhaseSlot(slot, captureOuter(slot, conditions))).toList();
        diagnosticSource = new ActiveRules(conditions, phases, revision);
        capture = new LootRuleCapture(diagnosticSource);
    }

    Optional<List<ItemStack>> probe(BlackboxLootTrial trial) {
        var modifier = modifiers.get(trial.modifier());
        return modifier == null ? Optional.empty() : NeoForgeBlackboxLootProbe.apply(modifier, trial);
    }

    /** 在服务端线程登记生效槽位。由公共目录通过引用闭包逐次激活。 */
    public static NeoForgeLootPipeline capture(MinecraftServer server) {
        return new NeoForgeLootPipeline(server);
    }

    /** 将当前资源代接入公共目录构建，后续更新使用 LootRuleCapture.refresh 的返回值。 */
    public LootRuleCapture lootRules() {
        return capture;
    }

    /** 与捕获器共享本资源代的条件声明和 SPI 注册快照。 */
    public NeoForgeLootConditionSemantics conditions() {
        return diagnosticSource.conditions;
    }

    /** 调试命令可在任意线程读取已解析槽位。读取快照本身不会解析槽位或调用 Codec。 */
    public List<SlotSnapshot> snapshots() {
        return diagnosticSource.inspected;
    }

    /** 查询指定表或修改器的有序槽位，编码只在显式命令调用时执行。 */
    public List<LootModifierDiagnostics.Slot> inspect(ResourceLocation target) {
        boolean modifierTarget = generation.slots().stream().anyMatch(slot -> slot.id().equals(target));
        var source = diagnosticSource;
        if (modifierTarget) source.activateForDiagnostics(target);
        else source.ensureScope(Set.of(target));
        return source.inspect(target, modifierTarget);
    }

    /** 提供当前资源代的稳定修改器到 Codec 类型映射，不触发规则求解或修改器执行。 */
    public Map<ResourceLocation, ResourceLocation> modifierTypes() {
        var result = new LinkedHashMap<ResourceLocation, ResourceLocation>();
        for (var slot : generation.slots()) {
            var type = slot.codec().type().id();
            if (type != null) result.put(slot.id(), type);
        }
        return Map.copyOf(result);
    }

    /** 对已加载的修改器或类型按需编码，第三方 apply 不会被调用。 */
    public @Nullable LootModifierDiagnostics.DraftSource draft(ResourceLocation identifier) {
        var source = diagnosticSource;
        boolean modifierTarget = generation.slots().stream().anyMatch(slot -> slot.id().equals(identifier));
        var matches = generation.slots().stream().filter(slot -> modifierTarget
                ? slot.id().equals(identifier) : identifier.equals(slot.codec().type().id())).toList();
        if (matches.isEmpty()) return null;
        var selected = matches.getFirst();
        source.activateForDiagnostics(selected.id());
        var encoding = selected.codec().encode();
        if (encoding.canonical() == null) return null;
        var profiles = LootModifierRuntimeProfiler.profiles(identifier);
        return new LootModifierDiagnostics.DraftSource(selected.id(), selected.codec().type().id(),
                encoding.canonical(), !modifierTarget, profiles);
    }

    /** 以零起始调度序位定位规则，Codec 字段在对应输入已解析时可用。 */
    public record SlotSnapshot(int index, ResourceLocation id, @Nullable ResourceLocation codecType,
                               RuleProvenance provenance, TableScope outerScope, @Nullable String codecDigest,
                               @Nullable String canonicalCodecJson, List<Diagnostic> diagnostics) {
        public SlotSnapshot {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    private final class ActiveRules implements LootRuleCapture.Provider {
        private final NeoForgeLootConditionSemantics conditions;
        private final List<PhaseSlot> slots;
        private final Set<PhaseSlot> configurationSlots = new LinkedHashSet<>();
        private final Set<PhaseSlot> dynamicSlots = new LinkedHashSet<>();
        private final Set<ResourceLocation> tracked = new LinkedHashSet<>();
        private long checkedConfigRevision;
        private volatile List<LootModifierRule> published = List.of();
        private volatile List<SlotSnapshot> inspected = List.of();

        private ActiveRules(NeoForgeLootConditionSemantics conditions, List<PhaseSlot> slots, long revision) {
            this.conditions = conditions;
            this.slots = slots;
            checkedConfigRevision = revision;
            slots.forEach(this::watch);
        }

        @Override
        public List<LootModifierRule> rules() {
            return published;
        }

        @Override
        public @Nullable LootConditionSemanticResult resolveCondition(LootItemCondition condition, DynamicOps<JsonElement> ops) {
            return conditions.resolveCondition(condition, ops);
        }

        @Override
        public LootConditionDescriptions descriptions(ResourceManager manager) {
            return conditions.descriptions();
        }

        @Override
        public ConditionAdmission admission(LootItemCondition condition, DynamicOps<JsonElement> ops) {
            return conditions.sampling(condition, ops);
        }

        @Override
        public List<Binding> conditionBindings(LootItemCondition condition) {
            return conditions.bindings(condition);
        }

        @Override
        public LootRuleCapture.Activation ensureScope(Set<ResourceLocation> tables) {
            tracked.addAll(tables);
            boolean changed = false;
            for (var slot : slots) {
                if (slot.resolved != null) continue;
                if (!shouldActivate(slot.phase, tables)) continue;
                activate(slot);
                changed = true;
            }
            if (changed) publish();
            return new LootRuleCapture.Activation(published, changed);
        }

        private boolean shouldActivate(NeoForgeLootOuterConditions phase, Set<ResourceLocation> tables) {
            if (phase.scope().isEmpty()) {
                return !tables.isEmpty() && (phase.potentialScope().isEmpty()
                        || tables.stream().anyMatch(phase.potentialScope()::includes));
            }
            return tables.stream().anyMatch(phase.scope()::includes);
        }

        @Override
        public boolean inputsChanged(Set<ResourceLocation> activeTables) {
            boolean checkConfig = checkedConfigRevision != NeoForgeLootConditionSemantics.configRevision();
            return conditions.publishedInputsChanged(checkConfig)
                    || watchedSlots(checkConfig).stream().anyMatch(slot -> needsRefresh(slot, activeTables, checkConfig));
        }

        @Override
        public LootRuleCapture refresh(LootRuleCapture previous, Set<ResourceLocation> activeTables) {
            long revision = NeoForgeLootConditionSemantics.configRevision();
            boolean checkConfig = checkedConfigRevision != revision;
            var changed = new LinkedHashSet<Slot>();
            watchedSlots(checkConfig).stream().filter(slot -> needsRefresh(slot, activeTables, checkConfig))
                    .map(slot -> slot.slot).forEach(changed::add);
            boolean configChanged = conditions.publishedInputsChanged(checkConfig)
                    || checkConfig && slots.stream().filter(slot -> slot.resolved == null)
                    .filter(slot -> activeTables.stream().anyMatch(slot.phase.potentialScope()::includes))
                    .anyMatch(slot -> slot.phase.dependencies().stream()
                            .anyMatch(dependency -> dependency.changed(true)));
            if (configChanged) {
                slots.stream().filter(slot -> slot.resolved == null)
                        .filter(slot -> activeTables.stream().anyMatch(slot.phase.potentialScope()::includes))
                        .filter(slot -> slot.phase.dependencies().stream().anyMatch(dependency -> dependency.changed(true)))
                        .map(slot -> slot.slot).forEach(changed::add);
            }
            if (changed.isEmpty() && !configChanged) {
                checkedConfigRevision = revision;
                return previous;
            }
            var fresh = conditions.freshSnapshot();
            var nextSlots = slots.stream().map(PhaseSlot::copy).toList();
            var next = new ActiveRules(fresh, List.copyOf(nextSlots), revision);
            next.tracked.addAll(tracked);
            next.tracked.addAll(activeTables);
            for (var slot : changed) {
                var replacement = nextSlots.get(slot.index());
                boolean wasResolved = replacement.resolved != null;
                replacement.phase = captureOuter(replacement.slot, fresh);
                replacement.resolved = null;
                next.watch(replacement);
                if (wasResolved || shouldActivate(replacement.phase, next.tracked)) next.activate(replacement);
            }
            next.publish();
            diagnosticSource = next;
            return new LootRuleCapture(next);
        }

        private Set<PhaseSlot> watchedSlots(boolean checkConfig) {
            if (!checkConfig || configurationSlots.isEmpty()) return dynamicSlots;
            var all = new LinkedHashSet<>(configurationSlots);
            all.addAll(dynamicSlots);
            return all;
        }

        private boolean needsRefresh(PhaseSlot slot, Set<ResourceLocation> activeTables, boolean checkConfig) {
            if (activeTables.stream().noneMatch(slot.phase.potentialScope()::includes)) return false;
            if (slot.resolved != null) return slot.resolved.changed(checkConfig);
            return slot.phase.dependencies().stream().anyMatch(dependency -> dependency.changed(checkConfig));
        }

        private void activate(PhaseSlot slot) {
            slot.resolved = resolveSlot(slot, conditions);
            watch(slot);
        }

        private void watch(PhaseSlot slot) {
            configurationSlots.remove(slot);
            dynamicSlots.remove(slot);
            if (slot.phase.potentialScope().isEmpty()) return;
            var dependencies = slot.resolved == null ? slot.phase.dependencies() : slot.resolved.dependencies();
            for (var dependency : dependencies) {
                if (dependency.currentState() == null) continue;
                if (dependency.config() == null) dynamicSlots.add(slot);
                else configurationSlots.add(slot);
            }
            if (slot.resolved != null && !slot.resolved.tokens().isEmpty()) dynamicSlots.add(slot);
        }

        @Override
        public LootRuleCapture.Stats stats() {
            int compiled = published.size();
            return new LootRuleCapture.Stats(slots.size(), compiled, slots.size() - compiled);
        }

        private void publish() {
            var rules = new ArrayList<LootModifierRule>();
            var snapshots = new ArrayList<SlotSnapshot>();
            for (var slot : slots) {
                if (slot.resolved == null) continue;
                rules.add(slot.resolved.rule());
                snapshots.add(slot.resolved.snapshot());
            }
            published = List.copyOf(rules);
            inspected = List.copyOf(snapshots);
        }

        private void activateForDiagnostics(ResourceLocation identifier) {
            boolean changed = false;
            for (var slot : slots) {
                if (!identifier.equals(slot.slot.id()) || slot.resolved != null) continue;
                activate(slot);
                changed = true;
            }
            if (changed) publish();
        }

        private List<LootModifierDiagnostics.Slot> inspect(ResourceLocation target, boolean modifierTarget) {
            var result = new ArrayList<LootModifierDiagnostics.Slot>();
            for (var phase : slots) {
                var rule = phase.resolved;
                boolean matches = modifierTarget ? phase.slot.id().equals(target)
                        : rule == null ? phase.phase.potentialScope().includes(target)
                        : rule.rule().domain().scope().includes(target);
                if (!matches) continue;
                var encoding = phase.slot.codec().encode();
                var diagnostics = new ArrayList<String>();
                if (rule != null) rule.rule().diagnostics().stream().map(Diagnostic::message).forEach(diagnostics::add);
                if (encoding.failure() != null) diagnostics.add("codec_encoding: " + encoding.failure());
                var provenance = rule == null ? null : rule.rule().domain().provenance();
                var conditions = phase.phase.conditions().stream().map(NeoForgeLootPipeline::conditionSummary).toList();
                result.add(new LootModifierDiagnostics.Slot(phase.slot.index(), phase.slot.id(),
                        phase.slot.codec().type().id(), provenance, phase.phase.scope(), conditions,
                        outerChanceUpperBound(phase.phase.conditions(), this.conditions),
                        rule == null ? null : rule.snapshot().codecDigest(),
                        rule != null && rule.rule().domain().cacheable(), rule != null,
                        encoding.canonical(), diagnostics, rule == null ? List.of() : rule.bindings()));
            }
            return List.copyOf(result);
        }
    }

    private static String conditionSummary(LootItemCondition condition) {
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        return (id == null ? "unknown" : id.toString()) + " " + condition;
    }

    private double outerChanceUpperBound(List<LootItemCondition> conditions,
                                         NeoForgeLootConditionSemantics semantics) {
        double bound = 1;
        for (var condition : conditions) bound = Math.min(bound, chanceBound(condition, semantics));
        return bound;
    }

    private double chanceBound(LootItemCondition condition, NeoForgeLootConditionSemantics semantics) {
        return switch (condition) {
            case LootItemRandomChanceCondition(var value) when value instanceof ConstantValue(float chance) -> chance;
            case AllOfCondition all -> {
                double bound = 1;
                for (var term : all.terms) bound = Math.min(bound, chanceBound(term, semantics));
                yield bound;
            }
            case AnyOfCondition any -> {
                double bound = 0;
                for (var term : any.terms) bound += chanceBound(term, semantics);
                yield Math.min(1, bound);
            }
            case InvertedLootItemCondition ignored -> 1;
            default -> {
                var resolved = semantics.resolve(condition, generation.context().ops()).result();
                yield resolved == null || resolved.trigger() == null ? 1 : resolved.trigger().maximum();
            }
        };
    }

    private NeoForgeLootOuterConditions captureOuter(Slot slot, NeoForgeLootConditionSemantics conditions) {
        return NeoForgeLootOuterConditions.capture(slot.modifier(),
                condition -> conditions.resolve(condition, generation.context().ops()));
    }

    private ResolvedSlot resolveSlot(PhaseSlot active, NeoForgeLootConditionSemantics conditions) {
        var slot = active.slot;
        var phase = active.phase;
        var type = phase.scope().isEmpty() ? null : slot.codec().type();
        var codecType = type == null ? null : type.id();
        String owner = NeoForgeLootCodec.owner(slot.id(), codecType);
        var diagnostics = new ArrayList<Diagnostic>();
        if (type != null && type.failure() != null) diagnostics.add(diagnostic(slot, null, "codec_type", type.failure()));
        var outer = phase.conditions();
        var dependencies = new ArrayList<>(phase.dependencies());
        var bindings = new ArrayList<>(generation.spi().discoveryFailures());
        var base = chooseBase(slot, phase, codecType, owner, diagnostics, bindings);
        Domain domain = base.domain();
        if (!phase.scope().isEmpty()) {
            boolean applied = false;
            try {
                var overlay = generation.declarations().bindOverlay(slot.id(), codecType, slot.codec()::copyJson,
                        outer, domain, conditions);
                if (overlay != null) {
                    domain = overlay.domain();
                    outer = overlay.conditions();
                    observe(outer, conditions, dependencies);
                    applied = true;
                }
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                diagnostics.add(diagnostic(slot, codecType, "overlay", failure.toString()));
            }
            audit(bindings, "overlay", generation.declarations().candidates(slot.id(), "overlay"),
                    applied ? "applied" : "binding_failed");
        }
        for (var branch : domain.branches().branches()) {
            observe(branch.conditions(), conditions, dependencies);
            if (branch.effect() instanceof RuleEffect.WeightedSelect selection) {
                for (var choice : selection.choices()) observe(choice.conditions(), conditions, dependencies);
            }
        }

        var encoding = phase.scope().isEmpty() ? slot.codec().cached() : slot.codec().encode();
        if (encoding != null && encoding.failure() != null) {
            diagnostics.add(diagnostic(slot, codecType, "codec_encoding", encoding.failure()));
        }
        var tokens = new ArrayList<>(domain.stateTokens());
        boolean cacheable = domain.cacheable();
        for (var dependency : dependencies.stream().distinct().toList()) {
            bindings.addAll(dependency.bindings());
            for (String message : dependency.diagnostics()) diagnostics.add(diagnostic(slot, codecType, "condition", message));
            var result = dependency.result();
            if (result == null) continue;
            if (result.stateToken() != null) tokens.add(result.stateToken());
            cacheable &= result.cacheable();
        }
        String digest = encoding == null || encoding.digest() == null ? domain.codecDigest() : encoding.digest();
        var published = new Domain(domain.provenance(), phase.scope().intersect(domain.scope()), domain.branches(),
                digest, tokens, cacheable);
        var publicSpi = base.owner();
        var lastLayer = publicSpi == null ? Layer.BUILTIN_FALLBACK : publicSpi.layer();
        var personal = personalRule(slot, codecType, lastLayer, diagnostics, bindings);
        var rule = new LootModifierRule(slot.id(), owner, outer, published, diagnostics, personal);
        var snapshot = new SlotSnapshot(slot.index(), slot.id(), codecType, published.provenance(), phase.scope(),
                digest, encoding == null ? null : encoding.canonical(), diagnostics);
        return new ResolvedSlot(rule, snapshot, List.copyOf(dependencies),
                publicSpi == null ? null : publicSpi.provider(), domain.stateTokens(), List.copyOf(bindings));
    }

    private BaseRule chooseBase(Slot slot, NeoForgeLootOuterConditions phase, @Nullable ResourceLocation type,
                                String owner, List<Diagnostic> diagnostics, List<Binding> bindings) {
        if (phase.scope().isEmpty()) {
            return new BaseRule(builtIn("phase-0", NeoForgeLootRuleSource.singleEffect(
                    new RuleEffect.NoOp(), new ExactChance(1))), null);
        }
        var direct = NeoForgeLootBuiltins.read(generation.context().server(), slot.modifier());
        String builtinSource = Objects.toString(type, slot.id().toString());
        Domain domain = null;
        Entry<LootModifierSemanticsProvider> publicSpi = null;
        if (direct != null) {
            domain = builtIn(builtinSource, direct);
            bindings.add(new Binding("builtin", builtinSource, "selected"));
        }
        if (type != null) {
            var providers = generation.spi().modifiers().getOrDefault(type, List.of());
            if (direct != null) {
                for (var entry : providers) {
                    bindings.add(entry.binding("higher_tier", "builtin"));
                }
            } else if (!providers.isEmpty()) {
                var selection = LootSpiSelection.select(providers, Layer.BUILTIN_FALLBACK,
                        provider -> provider.unsupportedReason(slot.modifier(), generation.context()),
                        entry -> bindModifier(slot, entry));
                publishSelection(slot, type, selection, diagnostics, bindings);
                domain = selection.value();
                publicSpi = selection.owner();
            }

            boolean tryTemplate = domain == null;
            if (tryTemplate) {
                try {
                    domain = generation.templates().bind(type, slot.codec()::copyJson, generation.context().ops());
                } catch (RuntimeException | LinkageError | AssertionError failure) {
                    diagnostics.add(diagnostic(slot, type, "codec_type_template", failure.toString()));
                }
            }
            audit(bindings, "template", generation.templates().candidates(type), decision(tryTemplate, domain));
        }

        boolean tryStandalone = domain == null;
        if (tryStandalone) {
            try {
                var standalone = generation.declarations().bindStandalone(slot.id(), type, slot.codec()::copyJson, phase.conditions());
                if (standalone != null) domain = standalone.domain();
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                diagnostics.add(diagnostic(slot, type, "standalone", failure.toString()));
            }
        }
        audit(bindings, "standalone", generation.declarations().candidates(slot.id(), "standalone"),
                decision(tryStandalone, domain));
        if (domain != null) {
            return new BaseRule(domain, publicSpi);
        }

        String version = ModVersionRange.installed(owner);
        String ruleVersion = ModVersionRange.installed(slot.id().getNamespace());
        var provenance = new RuleProvenance(Tier.OPAQUE_FALLBACK, owner,
                SEMANTIC_VERSION + "/" + version + "/" + ruleVersion);
        var effect = new RuleEffect.OpaqueEffect(RuleEffect.OpaqueMutationKind.ARBITRARY,
                new ItemScope.Unrestricted(), List.of());
        var fallback = new BranchModel.Sequential(List.of(NeoForgeLootRuleSource.singleEffect(effect, new ExactChance(1))));
        diagnostics.add(diagnostic(slot, type, "opaque_fallback", "No matching modifier semantics"));
        bindings.add(new Binding("opaque_fallback", owner, "selected"));
        return new BaseRule(new Domain(provenance, TableScope.Unrestricted.INSTANCE, fallback), null);
    }

    private static String decision(boolean attempted, @Nullable Domain domain) {
        if (!attempted) return "higher_tier";
        return domain == null ? "binding_failed" : "selected";
    }

    private static void audit(List<Binding> bindings, String kind, List<Candidate> candidates, String decision) {
        for (var candidate : candidates) {
            String source = candidate.file() + "@" + candidate.pack() + "#" + candidate.priority();
            String reason = candidate.reason().equals("selected") ? decision : candidate.reason();
            bindings.add(new Binding(kind, source, reason));
        }
    }

    private @Nullable PersonalBinding personalRule(Slot slot, @Nullable ResourceLocation type, Layer lastLayer,
                                                    List<Diagnostic> diagnostics, List<Binding> bindings) {
        if (type == null) {
            return null;
        }
        var entries = generation.spi().personal().getOrDefault(type, List.of());
        if (entries.isEmpty()) {
            return null;
        }
        var context = generation.context();
        var selection = LootSpiSelection.select(entries, lastLayer,
                provider -> provider.personalUnsupportedReason(slot.modifier(), context),
                entry -> new Attempt<>(entry.provider().bindPersonal(slot.id(), slot.modifier(), context), null));
        publishSelection(slot, type, selection, diagnostics, bindings);
        if (selection.owner() == null) {
            return null;
        }
        var target = selection.owner().target();
        var provenance = new RuleProvenance(Tier.SPI, target.sourceId(), target.semanticVersion());
        return new PersonalBinding(provenance, Objects.requireNonNull(selection.value()));
    }

    private Attempt<Domain> bindModifier(Slot slot, Entry<LootModifierSemanticsProvider> entry) {
        var resolution = entry.provider().resolve(slot.id(), slot.modifier(), slot.codec()::copyJson, generation.context());
        var domain = resolution.domain();
        if (domain == null) {
            return new Attempt<>(null, resolution.diagnostic());
        }
        var tokens = new ArrayList<>(domain.stateTokens());
        tokens.addAll(resolution.stateTokens());
        var target = entry.target();
        var provenance = new RuleProvenance(Tier.SPI, target.sourceId(), target.semanticVersion());
        var bound = new Domain(provenance, domain.scope(), domain.branches(), domain.codecDigest(), tokens, domain.cacheable());
        return new Attempt<>(bound, resolution.diagnostic());
    }

    private static void publishSelection(Slot slot, ResourceLocation type, LootSpiSelection<?, ?> selection,
                                         List<Diagnostic> diagnostics, List<Binding> bindings) {
        bindings.addAll(selection.bindings());
        for (var binding : selection.bindings()) {
            switch (binding.decision()) {
                case "failed", "conflict", "declined", "selected" -> {
                    if (binding.reason() != null) {
                        diagnostics.add(diagnostic(slot, type, binding.kind(), binding.source() + ": " + binding.reason()));
                    }
                }
            }
        }
    }

    private void observe(List<LootItemCondition> input, NeoForgeLootConditionSemantics conditions,
                         List<NeoForgeLootConditionSemantics.Resolved> dependencies) {
        for (var condition : input) {
            switch (condition) {
                case AllOfCondition all -> observe(all.terms, conditions, dependencies);
                case AnyOfCondition any -> observe(any.terms, conditions, dependencies);
                case InvertedLootItemCondition inverted -> observe(List.of(inverted.term()), conditions, dependencies);
                default -> dependencies.add(conditions.resolve(condition, generation.context().ops()));
            }
        }
    }

    private static Diagnostic diagnostic(Slot slot, @Nullable ResourceLocation type, String stage, String reason) {
        return new Diagnostic(stage, reason, "ruleId=" + slot.id() + ", modifier_type=" + type,
                TableScope.Unrestricted.INSTANCE);
    }

    private static Domain builtIn(String id, RuleBranch branch) {
        return new Domain(new RuleProvenance(Tier.BUILTIN, id, SEMANTIC_VERSION), TableScope.Unrestricted.INSTANCE,
                new BranchModel.Sequential(List.of(branch)));
    }

    private static final class PhaseSlot {
        private final Slot slot;
        private NeoForgeLootOuterConditions phase;
        private @Nullable ResolvedSlot resolved;

        private PhaseSlot(Slot slot, NeoForgeLootOuterConditions phase) {
            this.slot = slot;
            this.phase = phase;
        }

        private PhaseSlot copy() {
            var copy = new PhaseSlot(slot, phase);
            copy.resolved = resolved;
            return copy;
        }
    }

    private record ResolvedSlot(LootModifierRule rule, SlotSnapshot snapshot,
                                List<NeoForgeLootConditionSemantics.Resolved> dependencies,
                                @Nullable LootModifierSemanticsProvider provider, List<DynamicStateToken> tokens,
                                List<Binding> bindings) {
        boolean changed(boolean checkConfig) {
            if (dependencies.stream().anyMatch(dependency -> dependency.changed(checkConfig))) return true;
            if (provider == null || tokens.isEmpty()) return false;
            try {
                return tokens.stream().anyMatch(token -> !Objects.equals(token, provider.currentState(token)));
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                Constants.LOG.debug("{}Cannot refresh loot modifier SPI state for {}: {}", Constants.LOG_TAG,
                        rule.id(), failure.toString());
                return true;
            }
        }
    }

    private record Slot(int index, ResourceLocation id, IGlobalLootModifier modifier, NeoForgeLootCodec codec) {}

    private record Generation(AnalysisContext context, LootSemanticsRegistry.Snapshot spi,
                              List<Slot> slots, NeoForgeLootTypeTemplates templates, LootRuleDeclarations declarations) {}

    private record BaseRule(Domain domain, @Nullable Entry<LootModifierSemanticsProvider> owner) {}
}
