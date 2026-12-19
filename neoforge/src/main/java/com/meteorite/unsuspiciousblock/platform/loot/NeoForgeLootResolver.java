package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks.Candidate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken.Usage;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture.RuleDependencies;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ItemScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Diagnostic;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.PersonalBinding;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.StaticLootConditions.Reduction;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.StaticLootConditions.Resolved;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.LootSpiSelection.Attempt;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootPipeline.SlotSnapshot;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootModifierSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Entry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Layer;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 按资源代的只读契约解析单个槽位，候选裁决与诊断在同一次解析中完成。 */
record NeoForgeLootResolver(AnalysisContext context, LootSemanticsRegistry.Snapshot spi,
                            NeoForgeLootTypeTemplates templates, LootRuleDeclarations declarations) {
    private static final String SEMANTIC_VERSION = "1";

    record Outer(List<LootItemCondition> conditions, Reduction reduction) {}

    Outer captureOuter(Slot slot, NeoForgeLootConditionSemantics conditions) {
        var predicates = slot.modifier() instanceof LootModifier
                ? List.of(((LootModifierConditionsAccess) slot.modifier()).unsuspiciousblock$conditions())
                : List.<LootItemCondition>of();
        return new Outer(predicates, conditions.authority().all(predicates));
    }

    ResolvedSlot resolve(Slot slot, Outer phase, NeoForgeLootConditionSemantics conditions, NeoForgeLootCodec.Reader codec) {
        var type = phase.reduction().activeScope().isEmpty() ? null : slot.codec().type();
        var codecType = type == null ? null : type.id();
        String owner = NeoForgeLootCodec.owner(slot.id(), codecType);
        var diagnostics = new ArrayList<Diagnostic>();
        if (type != null && type.failure() != null) {
            diagnostics.add(diagnostic(slot, null, "codec_type", type.failure()));
        }

        var outer = phase.conditions();
        var authority = conditions.authority();
        var bindings = new ArrayList<>(spi.discoveryFailures());
        var base = chooseBase(slot, codec, phase, codecType, owner, diagnostics, bindings);
        Domain domain = base.domain();
        if (!phase.reduction().activeScope().isEmpty()) {
            boolean applied = false;
            try {
                var overlay = declarations.bindOverlay(slot.id(), codecType, codec::copyJson,
                        outer, domain, conditions);
                if (overlay != null) {
                    domain = overlay.domain();
                    outer = overlay.conditions();
                    applied = true;
                }
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                diagnostics.add(diagnostic(slot, codecType, "overlay", failure.toString()));
            }
            audit(bindings, "overlay", declarations.candidates(slot.id(), "overlay"),
                    applied ? "applied" : "binding_failed");
        }
        var effective = outer == phase.conditions() ? phase : new Outer(outer, authority.all(outer));
        var scope = effective.reduction().activeScope();
        var dependencies = new ArrayList<>(effective.reduction().dependencies());
        for (var branch : domain.branches().branches()) {
            dependencies.addAll(authority.all(branch.conditions()).dependencies());
            for (var choice : branch.effect().choices()) {
                dependencies.addAll(authority.all(choice.conditions()).dependencies());
            }
        }

        var encoding = codec.cached();
        if (encoding != null && encoding.failure() != null) {
            diagnostics.add(diagnostic(slot, codecType, "codec_encoding", encoding.failure()));
        }
        var tokens = new ArrayList<>(domain.stateTokens());
        boolean cacheable = domain.cacheable();
        var uniqueDependencies = dependencies.stream().distinct().toList();
        for (var dependency : uniqueDependencies) {
            bindings.addAll(dependency.bindings());
            for (String message : dependency.diagnostics()) {
                diagnostics.add(diagnostic(slot, codecType, "condition", message));
            }
            var result = dependency.result();
            if (result == null) continue;
            if (result.stateToken() != null) tokens.add(result.stateToken());
            cacheable &= result.cacheable();
        }
        String digest = encoding == null || encoding.digest() == null ? domain.codecDigest() : encoding.digest();
        var published = new Domain(domain.provenance(), scope.intersect(domain.scope()), domain.branches(),
                digest, tokens, cacheable);
        var publicSpi = base.owner();
        var lastLayer = publicSpi == null ? Layer.BUILTIN_FALLBACK : publicSpi.layer();
        var personal = personalRule(slot, codecType, lastLayer, diagnostics, bindings);
        var rule = new LootModifierRule(slot.id(), owner, outer, published, diagnostics, personal);
        var snapshot = new SlotSnapshot(slot.index(), slot.id(), codecType, published.provenance(), scope,
                digest, diagnostics);
        return new ResolvedSlot(rule, effective, snapshot, uniqueDependencies,
                publicSpi == null ? null : publicSpi.provider(), domain.stateTokens(), List.copyOf(bindings),
                dependencies(domain, publicSpi));
    }

    private static RuleDependencies dependencies(Domain domain, @Nullable Entry<LootModifierSemanticsProvider> source) {
        var tokens = domain.stateTokens();
        if (source != null) {
            try {
                tokens = tokens.stream().filter(token -> source.provider().stateUsage(token) != Usage.REFRESH_ONLY).toList();
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                Constants.LOG.debug("{}Cannot classify loot state for {}", Constants.LOG_TAG, source.target(), failure);
                return new RuleDependencies(tokens, false);
            }
        }
        return new RuleDependencies(tokens, domain.cacheable());
    }

    private BaseRule chooseBase(Slot slot, NeoForgeLootCodec.Reader codec, Outer phase, @Nullable ResourceLocation type,
                                String owner, List<Diagnostic> diagnostics, List<Binding> bindings) {
        if (phase.reduction().activeScope().isEmpty()) {
            return new BaseRule(builtIn("phase-0", NeoForgeLootRuleSource.singleEffect(
                    new RuleEffect.NoOp(), new ExactChance(1))), null);
        }
        var direct = NeoForgeLootBuiltins.read(context.server(), slot.modifier());
        String builtinSource = Objects.toString(type, slot.id().toString());
        Domain domain = null;
        Entry<LootModifierSemanticsProvider> publicSpi = null;
        if (direct != null) {
            domain = builtIn(builtinSource, direct);
            bindings.add(new Binding("builtin", builtinSource, "selected"));
        }
        if (type != null) {
            var providers = spi.modifiers().getOrDefault(type, List.of());
            if (direct != null) {
                for (var entry : providers) {
                    bindings.add(entry.binding("higher_tier", "builtin"));
                }
            } else if (!providers.isEmpty()) {
                var selection = LootSpiSelection.select(providers, Layer.BUILTIN_FALLBACK,
                        provider -> provider.unsupportedReason(slot.modifier(), context),
                        entry -> bindModifier(slot, codec, entry));
                publishSelection(slot, type, selection, diagnostics, bindings);
                domain = selection.value();
                publicSpi = selection.owner();
            }

            boolean tryTemplate = domain == null;
            if (tryTemplate) {
                try {
                    domain = templates.bind(type, codec::copyJson);
                } catch (RuntimeException | LinkageError | AssertionError failure) {
                    diagnostics.add(diagnostic(slot, type, "codec_type_template", failure.toString()));
                }
            }
            audit(bindings, "template", templates.candidates(type), decision(tryTemplate, domain));
        }

        boolean tryStandalone = domain == null;
        if (tryStandalone) {
            try {
                var standalone = declarations.bindStandalone(slot.id(), type, codec::copyJson, phase.conditions());
                if (standalone != null) domain = standalone.domain();
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                diagnostics.add(diagnostic(slot, type, "standalone", failure.toString()));
            }
        }
        audit(bindings, "standalone", declarations.candidates(slot.id(), "standalone"),
                decision(tryStandalone, domain));
        if (domain != null) {
            return new BaseRule(domain, publicSpi);
        }

        // 黑箱试抽的持久指纹需要完整的修改器内容。
        codec.encode();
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
        var entries = spi.personal().getOrDefault(type, List.of());
        if (entries.isEmpty()) {
            return null;
        }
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

    private Attempt<Domain> bindModifier(Slot slot, NeoForgeLootCodec.Reader codec, Entry<LootModifierSemanticsProvider> entry) {
        var resolution = entry.provider().resolve(slot.id(), slot.modifier(), codec::copyJson, context);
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

    private static Diagnostic diagnostic(Slot slot, @Nullable ResourceLocation type, String stage, String reason) {
        return new Diagnostic(stage, reason, "ruleId=" + slot.id() + ", modifier_type=" + type,
                TableScope.Unrestricted.INSTANCE);
    }

    private static Domain builtIn(String id, RuleBranch branch) {
        return new Domain(new RuleProvenance(Tier.BUILTIN, id, SEMANTIC_VERSION), TableScope.Unrestricted.INSTANCE,
                new BranchModel.Sequential(List.of(branch)));
    }

    record ResolvedSlot(LootModifierRule rule, Outer outer, SlotSnapshot snapshot,
                                List<Resolved> dependencies,
                                @Nullable LootModifierSemanticsProvider provider, List<DynamicStateToken> tokens,
                                List<Binding> bindings, RuleDependencies semantic) {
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

    record Slot(int index, ResourceLocation id, IGlobalLootModifier modifier, NeoForgeLootCodec codec) {}

    private record BaseRule(Domain domain, @Nullable Entry<LootModifierSemanticsProvider> owner) {}
}
