package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Diagnostic;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootModifierSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 以 NeoForge 当前调度顺序向目录发布五层解析得到的领域规则。 */
@SuppressWarnings("unused") // 由平台捕获入口、配置桥和诊断命令接入。
public final class NeoForgeLootPipeline {
    private static final String SEMANTIC_VERSION = "1";
    private final Generation generation;
    private final LootRuleCapture capture;
    private volatile ActiveRules diagnosticSource;

    private NeoForgeLootPipeline(MinecraftServer server) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        var context = new AnalysisContext(server, ops);
        var spi = LootSemanticsRegistry.snapshot();
        var conditions = NeoForgeLootConditionSemantics.capture(context, spi);
        var active = (ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        var slots = new ArrayList<Slot>();
        active.unsuspiciousblock$rules().forEach((id, modifier) ->
                slots.add(new Slot(slots.size(), id, modifier, new NeoForgeLootCodec(modifier, ops))));
        generation = new Generation(context, spi, List.copyOf(slots),
                new NeoForgeLootTypeTemplates(server.getResourceManager()), new NeoForgeLootRuleSchemaV5(context));
        diagnosticSource = new ActiveRules(conditions);
        capture = new LootRuleCapture(diagnosticSource);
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
        private final long configRevision = NeoForgeLootConditionSemantics.configRevision();
        private final List<PhaseSlot> slots;
        private final Set<ResourceLocation> tracked = new LinkedHashSet<>();
        private volatile List<LootModifierRule> published = List.of();
        private volatile List<SlotSnapshot> inspected = List.of();

        private ActiveRules(NeoForgeLootConditionSemantics conditions) {
            this.conditions = conditions;
            slots = generation.slots().stream().map(slot -> new PhaseSlot(slot, captureOuter(slot, conditions))).toList();
        }

        @Override
        public List<LootModifierRule> rules() {
            return published;
        }

        @Override
        public LootRuleCapture.Activation ensureScope(Set<ResourceLocation> tables) {
            tracked.addAll(tables);
            boolean changed = false;
            for (var slot : slots) {
                if (slot.resolved != null) continue;
                if (tables.stream().anyMatch(slot.phase.potentialScope()::includes)
                        && slot.phase.dependencies().stream().anyMatch(NeoForgeLootConditionSemantics.Resolved::changed)) {
                    slot.phase = captureOuter(slot.slot, conditions.freshSnapshot());
                }
                if (shouldActivate(slot.phase, tables)) {
                    slot.resolved = resolveSlot(slot, conditions);
                    changed = true;
                }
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
            if (configRevision != NeoForgeLootConditionSemantics.configRevision()) return true;
            for (var slot : slots) {
                if (activeTables.stream().noneMatch(slot.phase.potentialScope()::includes)) continue;
                if (slot.resolved == null ? slot.phase.dependencies().stream().anyMatch(NeoForgeLootConditionSemantics.Resolved::changed)
                        : slot.resolved.changed()) return true;
            }
            return false;
        }

        @Override
        public LootRuleCapture refresh(LootRuleCapture previous, Set<ResourceLocation> activeTables) {
            if (!inputsChanged(activeTables)) return previous;
            var next = new ActiveRules(conditions.freshSnapshot());
            for (var previousSlot : slots) {
                if (previousSlot.resolved == null) continue;
                var nextSlot = next.slots.get(previousSlot.slot.index());
                if (previousSlot.phase.scope().equals(nextSlot.phase.scope()) && !previousSlot.resolved.changed()) {
                    nextSlot.resolved = previousSlot.resolved;
                }
            }
            var tables = new LinkedHashSet<>(tracked);
            tables.addAll(activeTables);
            if (!next.ensureScope(tables).changed()) next.publish();
            diagnosticSource = next;
            return new LootRuleCapture(next);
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
        var diagnostics = new ArrayList<Diagnostic>();
        if (type != null && type.failure() != null) diagnostics.add(diagnostic(slot, null, "codec_type", type.failure()));
        var outer = phase.conditions();
        var dependencies = new ArrayList<>(phase.dependencies());
        LootModifierSemanticsProvider provider = null;
        Domain domain;
        boolean overlay = false;
        if (phase.scope().isEmpty()) {
            domain = builtIn("phase-0", NeoForgeLootBuiltins.branch(new RuleEffect.NoOp(), new ExactChance(1)));
        } else {
            var builtIn = NeoForgeLootBuiltins.read(generation.context().server(), slot.modifier());
            if (builtIn != null) {
                domain = builtIn(codecType == null ? slot.id().toString() : codecType.toString(), builtIn);
            } else {
                var spi = spi(slot, codecType, diagnostics);
                provider = spi.provider();
                domain = spi.domain();
                if (domain == null && codecType != null) {
                    try {
                        domain = generation.templates().bind(codecType, slot.codec()::copyJson, generation.context().ops());
                    } catch (RuntimeException | LinkageError | AssertionError failure) {
                        diagnostics.add(diagnostic(slot, codecType, "codec_type_template", failure.toString()));
                    }
                }
                try {
                    var declaration = generation.declarations().bind(slot.id(), codecType, slot.codec()::copyJson,
                            outer, domain, conditions);
                    if (declaration != null) {
                        overlay = domain != null;
                        domain = declaration.domain();
                        outer = declaration.conditions();
                    }
                } catch (RuntimeException | LinkageError | AssertionError failure) {
                    diagnostics.add(diagnostic(slot, codecType, "schema_v5", failure.toString()));
                }
                if (domain == null) {
                    var owner = codecType == null ? slot.id().getNamespace() : codecType.getNamespace();
                    String version = ModVersionRange.installed(owner);
                    String ruleVersion = ModVersionRange.installed(slot.id().getNamespace());
                    domain = new Domain(new RuleProvenance(Tier.OPAQUE_FALLBACK, owner,
                            SEMANTIC_VERSION + "/" + version + "/" + ruleVersion), TableScope.Unrestricted.INSTANCE,
                            new BranchModel.Sequential(List.of(NeoForgeLootBuiltins.branch(
                                    new RuleEffect.OpaqueEffect(RuleEffect.OpaqueMutationKind.ARBITRARY, List.of()), new ExactChance(1)))));
                    diagnostics.add(diagnostic(slot, codecType, "opaque_fallback", "No matching modifier semantics"));
                }
            }
        }
        if (overlay) observe(outer, conditions, dependencies);
        for (var branch : domain.branches().branches()) {
            observe(branch.conditions(), conditions, dependencies);
            if (branch.effect() instanceof RuleEffect.WeightedSelect selection) {
                for (var choice : selection.choices()) observe(choice.conditions(), conditions, dependencies);
            }
        }

        var encoding = domain.provenance().tier() == Tier.OPAQUE_FALLBACK ? slot.codec().encode() : slot.codec().cached();
        if (encoding != null && encoding.failure() != null) {
            diagnostics.add(diagnostic(slot, codecType, "codec_encoding", encoding.failure()));
        }
        var tokens = new ArrayList<>(domain.stateTokens());
        boolean cacheable = domain.cacheable()
                && (domain.provenance().tier() != Tier.OPAQUE_FALLBACK || encoding != null && encoding.digest() != null);
        for (var dependency : dependencies.stream().distinct().toList()) {
            for (String message : dependency.diagnostics()) diagnostics.add(diagnostic(slot, codecType, "condition", message));
            var result = dependency.result();
            if (result == null) continue;
            if (result.stateToken() != null) tokens.add(result.stateToken());
            cacheable &= result.cacheable();
        }
        String digest = encoding == null || encoding.digest() == null ? domain.codecDigest() : encoding.digest();
        var published = new Domain(domain.provenance(), phase.scope().intersect(domain.scope()), domain.branches(),
                digest, tokens, cacheable);
        var rule = new LootModifierRule(slot.id(), outer, published, diagnostics);
        var snapshot = new SlotSnapshot(slot.index(), slot.id(), codecType, published.provenance(), phase.scope(),
                digest, encoding == null ? null : encoding.canonical(), diagnostics);
        return new ResolvedSlot(rule, snapshot, List.copyOf(dependencies), provider, domain.stateTokens());
    }

    private SpiRule spi(Slot slot, @Nullable ResourceLocation type, List<Diagnostic> diagnostics) {
        if (type == null) return SpiRule.EMPTY;
        var entries = generation.spi().modifiers().getOrDefault(type, List.of());
        if (entries.isEmpty()) return SpiRule.EMPTY;
        if (entries.size() > 1) {
            diagnostics.add(diagnostic(slot, type, "spi", "Conflicting modifier SPI providers"));
            return SpiRule.EMPTY;
        }
        var entry = entries.getFirst();
        var provider = entry.provider();
        var target = entry.target();
        try {
            ModVersionRange.require(type.getNamespace(), target.modVersionRange(), null);
            String reason = provider.unsupportedReason(slot.modifier(), generation.context());
            if (reason != null) throw new IllegalArgumentException(reason);
            var resolution = provider.resolve(slot.id(), slot.modifier(), slot.codec()::copyJson, generation.context());
            if (resolution.diagnostic() != null) diagnostics.add(diagnostic(slot, type, "spi", resolution.diagnostic()));
            var domain = resolution.domain();
            if (domain == null) {
                if (resolution.diagnostic() == null) diagnostics.add(diagnostic(slot, type, "spi", "Provider declined"));
                return SpiRule.EMPTY;
            }
            var tokens = new ArrayList<>(domain.stateTokens());
            tokens.addAll(resolution.stateTokens());
            var provenance = new RuleProvenance(Tier.SPI, target.sourceId(), target.semanticVersion());
            return new SpiRule(new Domain(provenance, domain.scope(), domain.branches(), domain.codecDigest(),
                    tokens, domain.cacheable()), provider);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnostics.add(diagnostic(slot, type, "spi", target.sourceId() + ": " + failure));
            return SpiRule.EMPTY;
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
        return new Diagnostic(stage, reason, "ruleId=" + slot.id() + ", modifier_type=" + type, List.of());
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
    }

    private record ResolvedSlot(LootModifierRule rule, SlotSnapshot snapshot,
                                List<NeoForgeLootConditionSemantics.Resolved> dependencies,
                                @Nullable LootModifierSemanticsProvider provider, List<DynamicStateToken> tokens) {
        boolean changed() {
            if (dependencies.stream().anyMatch(NeoForgeLootConditionSemantics.Resolved::changed)) return true;
            if (provider == null) return false;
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
                              List<Slot> slots, NeoForgeLootTypeTemplates templates, NeoForgeLootRuleSchemaV5 declarations) {}

    private record SpiRule(@Nullable Domain domain, @Nullable LootModifierSemanticsProvider provider) {
        private static final SpiRule EMPTY = new SpiRule(null, null);
    }
}
