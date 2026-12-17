package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ItemScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.OpaqueMutationKind;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AnnotationSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AssumptionSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.BranchSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CandidateGroupSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecPredicate;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecStructureList;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecTableList;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ExactTrigger;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ExplicitStructures;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ExplicitTables;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.LiteralPredicate;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.OuterConditionBindingSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.OverlayDocument;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ParseContext;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.PrefixTable;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.StandaloneDocument;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.StructureSelector;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.TableSelector;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.TriggerDeclaration;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.UnrestrictedTables;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.UpperBoundTrigger;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.WorldConditionNoteSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.WorldFactTrigger;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 战利品修改器实例声明加载与领域编译器。
 * <p>
 * 一次扫描 {@code loot_modifier_rules} 数据包并解析当前版本的声明。
 * 随后以语义独立的 {@link #bindStandalone} 与 {@link #bindOverlay} 入口将强类型声明编译为领域模型。
 */
final class LootRuleDeclarations {
    private final LootRuleParser parser;
    private final Map<Target, LootRuleDocument> documents;
    private final RuleDataPacks.Sources<Target> sources = new RuleDataPacks.Sources<>();
    private record Target(ResourceLocation modifier, String mode) {}

    LootRuleDeclarations(AnalysisContext analysisContext, ResourceManager resources) {
        parser = new LootRuleParser(analysisContext);
        this.documents = RuleDataPacks.ranked(
                resources,
                RuleDataPacks.MODIFIER_DIRECTORY,
                Set.of(RuleDataPacks.MODIFIER_SCHEMA),
                json -> new Target(RuleDataPacks.target(json, "target_modifier"), LootRuleJson.string(json, "mode")),
                parser::parse,
                sources
        );
    }

    /**
     * 当 Tier 1/2 未产出基础领域规则时，尝试绑定独立声明（{@code mode: "standalone"}）。
     */
    @Nullable Binding bindStandalone(ResourceLocation modifierId,
                                     @Nullable ResourceLocation codecType,
                                     Supplier<JsonObject> codecSupplier,
                                     List<LootItemCondition> outerConditions) {
        LootRuleDocument document = documents.get(new Target(modifierId, "standalone"));
        if (!(document instanceof StandaloneDocument standalone)) {
            return null;
        }

        ParseContext documentContext = new ParseContext(standalone.sourceFile(), modifierId, "standalone");
        verifyTargetContract(standalone, modifierId, codecType, documentContext);

        Domain compiledDomain = compileStandalone(standalone, codecSupplier, documentContext);
        return new Binding(compiledDomain, outerConditions);
    }

    /**
     * 在选定的基础领域规则之上，尝试叠加 {@code mode: "overlay"} 声明。
     */
    @Nullable Binding bindOverlay(ResourceLocation modifierId,
                                  @Nullable ResourceLocation codecType,
                                  Supplier<JsonObject> codecSupplier,
                                  List<LootItemCondition> outerConditions,
                                  Domain baseDomain,
                                  NeoForgeLootConditionSemantics conditionSemantics) {
        Objects.requireNonNull(baseDomain, "baseDomain");
        LootRuleDocument document = documents.get(new Target(modifierId, "overlay"));
        if (!(document instanceof OverlayDocument overlay)) {
            return null;
        }

        ParseContext documentContext = new ParseContext(overlay.sourceFile(), modifierId, "overlay");
        verifyTargetContract(overlay, modifierId, codecType, documentContext);

        return compileOverlay(overlay, codecSupplier, outerConditions, baseDomain, conditionSemantics, documentContext);
    }

    List<RuleDataPacks.Candidate> candidates(ResourceLocation modifier, String mode) {
        return sources.candidates(new Target(modifier, mode));
    }

    private static void verifyTargetContract(LootRuleDocument document,
                                             ResourceLocation modifierId,
                                             @Nullable ResourceLocation codecType,
                                             ParseContext context) {
        ResourceLocation declaredType = document.targetModifierType();
        if (declaredType != null && !declaredType.equals(codecType)) {
            throw context.fail("target_modifier_type " + declaredType + " does not match actual Codec type " + codecType);
        }

        String ownerModId = codecType == null ? modifierId.getNamespace() : codecType.getNamespace();
        try {
            ModVersionRange.require(ownerModId, document.modVersionRange(), document.exactModVersion());
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private Domain compileStandalone(StandaloneDocument standalone,
                                     Supplier<JsonObject> codecSupplier,
                                     ParseContext documentContext) {
        TableScope ruleScope = resolveTableScope(standalone.tables(), codecSupplier, documentContext);
        List<RuleBranch> compiledBranches = new ArrayList<>();

        for (BranchSpec branch : standalone.branches()) {
            ParseContext location = documentContext.withSection("branch:" + branch.id());
            var scope = ruleScope.intersect(resolveTableScope(branch.tables(), codecSupplier, location));
            if (!scope.isEmpty()) {
                compiledBranches.add(compileBranch(standalone.targetModifier(), branch, scope,
                        standalone.sharedRequirements(), codecSupplier, location));
            }
        }

        List<RuleBranch> candidateBranches = compileCandidates(
                standalone.targetModifier(), standalone.candidates(), ruleScope, codecSupplier,
                compiledBranches, documentContext);

        BranchModel branchModel = switch (standalone.branchOrdering()) {
            case SEQUENTIAL -> new BranchModel.Sequential(concat(compiledBranches, candidateBranches));
            case EXCLUSIVE -> new BranchModel.Exclusive(compiledBranches, standalone.noOpMass());
        };
        RuleProvenance provenance = new RuleProvenance(
                RuleProvenance.Tier.DATAPACK_INSTANCE,
                standalone.sourceFile().toString(),
                Integer.toString(standalone.schemaVersion()));
        return new Domain(provenance, ruleScope, branchModel);
    }

    private Binding compileOverlay(OverlayDocument overlay,
                                   Supplier<JsonObject> codecSupplier,
                                   List<LootItemCondition> outerConditions,
                                   Domain baseDomain,
                                   NeoForgeLootConditionSemantics conditionSemantics,
                                   ParseContext documentContext) {
        List<LootItemCondition> updatedOuterConditions = bindOuterConditions(
                overlay.conditionBindings(), codecSupplier, outerConditions, conditionSemantics, documentContext);

        var addedAnnotations = buildAnnotations(
                overlay.targetModifier(), "overlay", overlay.annotations(), codecSupplier, documentContext);

        BranchModel baseBranchModel = baseDomain.branches();
        List<RuleBranch> annotatedBranches = new ArrayList<>(baseBranchModel.branches().size());
        for (RuleBranch existingBranch : baseBranchModel.branches()) {
            RuleBranch.BranchNotes mergedNotes = new RuleBranch.BranchNotes(
                    existingBranch.notes().countsForCompletion(),
                    concat(existingBranch.notes().conditions(), addedAnnotations.notes()));
            annotatedBranches.add(new RuleBranch(
                    existingBranch.scope(), existingBranch.inputTests(), existingBranch.requirements(),
                    existingBranch.conditions(), concat(existingBranch.prerequisites(), addedAnnotations.prerequisites()),
                    existingBranch.trigger(), existingBranch.effect(), mergedNotes));
        }

        List<RuleBranch> candidateBranches = compileCandidates(
                overlay.targetModifier(), overlay.candidates(), baseDomain.scope(), codecSupplier,
                annotatedBranches, documentContext);

        BranchModel updatedBranchModel = switch (baseBranchModel) {
            case BranchModel.Exclusive exclusive -> {
                if (!candidateBranches.isEmpty()) {
                    throw documentContext.fail("Grouped candidates require a sequential base rule");
                }
                yield new BranchModel.Exclusive(annotatedBranches, exclusive.noOpMass());
            }
            case BranchModel.Sequential ignored -> new BranchModel.Sequential(concat(annotatedBranches, candidateBranches));
        };

        RuleProvenance mergedProvenance = combineOverlayProvenance(baseDomain.provenance(), overlay);
        Domain mergedDomain = new Domain(mergedProvenance, baseDomain.scope(), updatedBranchModel,
                baseDomain.codecDigest(), baseDomain.stateTokens(), baseDomain.cacheable());
        return new Binding(mergedDomain, updatedOuterConditions);
    }

    /** 保留基础解析层级并附加叠加声明文件与版本，确保诊断与 L2 指纹均感知叠加层变更。 */
    private static RuleProvenance combineOverlayProvenance(RuleProvenance baseProvenance, OverlayDocument overlay) {
        String combinedSource = baseProvenance.sourceId() + "+overlay:" + overlay.sourceFile();
        String combinedVersion = baseProvenance.semanticVersion() + "+v" + overlay.schemaVersion();
        return new RuleProvenance(baseProvenance.tier(), combinedSource, combinedVersion);
    }

    private RuleBranch compileBranch(ResourceLocation modifierId,
                                     BranchSpec branchSpec,
                                     TableScope branchScope,
                                     List<ContextRequirement> sharedRequirements,
                                     Supplier<JsonObject> codecSupplier,
                                     ParseContext branchContext) {
        List<ContextRequirement> mergedRequirements = concat(sharedRequirements, branchSpec.requirements());
        List<LootItemCondition> branchConditions = new ArrayList<>(branchSpec.predicates());
        if (branchSpec.locationStructures() != null) {
            branchConditions.add(resolveStructureCondition(
                    branchSpec.locationStructures(), codecSupplier, branchContext));
        }

        var branchAnnotations = buildAnnotations(
                modifierId, branchSpec.id(), branchSpec.annotations(), codecSupplier, branchContext);
        RuleBranch.BranchNotes branchNotes = new RuleBranch.BranchNotes(
                branchSpec.countsForCompletion(), branchAnnotations.notes());
        TriggerSpec compiledTrigger = compileTrigger(branchSpec.trigger(), codecSupplier, branchContext);

        var fields = new LootDeclaredEffects.Fields(codecSupplier, parser.analysis().ops());
        try {
            RuleEffect effect = branchSpec.effect().bind(fields);
            return new RuleBranch(branchScope, List.of(), mergedRequirements, branchConditions,
                    branchAnnotations.prerequisites(), compiledTrigger, effect, branchNotes);
        } catch (IllegalArgumentException failure) {
            throw branchContext.fail(failure.getMessage(), failure);
        }
    }

    private List<LootItemCondition> bindOuterConditions(List<OuterConditionBindingSpec> bindings,
                                                        Supplier<JsonObject> codecSupplier,
                                                        List<LootItemCondition> outerConditions,
                                                        NeoForgeLootConditionSemantics conditionSemantics,
                                                        ParseContext documentContext) {
        if (bindings.isEmpty()) {
            return outerConditions;
        }

        List<LootItemCondition> updatedConditions = new ArrayList<>(outerConditions);
        Set<Integer> boundIndexes = new HashSet<>();

        for (int bindingPosition = 0; bindingPosition < bindings.size(); bindingPosition++) {
            OuterConditionBindingSpec binding = bindings.get(bindingPosition);
            String label = binding.id() == null ? "condition_bindings[" + bindingPosition + "]" : "condition_binding:" + binding.id();
            ParseContext bindingContext = documentContext.withSection(label);

            List<Integer> matchingIndexes = findMatchingUnresolvedOuterConditions(
                    binding, outerConditions, conditionSemantics, bindingContext);
            int targetIndex = selectTargetOuterConditionIndex(binding, matchingIndexes, boundIndexes, bindingContext);

            var replacement = switch (binding.predicateSource()) {
                case LiteralPredicate(var condition) -> condition;
                case CodecPredicate(var path) -> {
                    try {
                        yield LootRuleJson.predicate(path.single(codecSupplier.get()), parser.analysis().ops());
                    } catch (IllegalArgumentException failure) {
                        throw bindingContext.fail(failure.getMessage(), failure);
                    }
                }
            };
            updatedConditions.set(targetIndex, replacement);
            boundIndexes.add(targetIndex);
        }
        return List.copyOf(updatedConditions);
    }

    private List<Integer> findMatchingUnresolvedOuterConditions(OuterConditionBindingSpec binding,
                                                                List<LootItemCondition> outerConditions,
                                                                NeoForgeLootConditionSemantics conditionSemantics,
                                                                ParseContext bindingContext) {
        var expected = binding.expectedCondition();
        var expectedCanonical = expected == null ? null : canonicalCondition(expected, bindingContext);

        List<Integer> matchingIndexes = new ArrayList<>();
        for (int index = 0; index < outerConditions.size(); index++) {
            LootItemCondition condition = outerConditions.get(index);
            ResourceLocation registeredType = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
            if (!binding.conditionType().equals(registeredType)) {
                continue;
            }
            if (!conditionSemantics.authority().canBindOuter(registeredType, condition)) {
                continue;
            }
            if (expectedCanonical != null && !expectedCanonical.equals(canonicalCondition(condition, bindingContext))) {
                continue;
            }
            matchingIndexes.add(index);
        }
        return matchingIndexes;
    }

    private JsonElement canonicalCondition(LootItemCondition condition, ParseContext bindingContext) {
        try {
            JsonElement encoded = LootItemCondition.DIRECT_CODEC.encodeStart(parser.analysis().ops(), condition).getOrThrow();
            return LootCodecCanonicalizer.json(encoded);
        } catch (RuntimeException failure) {
            throw bindingContext.fail("Failed to encode outer condition for canonical matching: " + failure.getMessage(), failure);
        }
    }

    private static int selectTargetOuterConditionIndex(OuterConditionBindingSpec binding,
                                                       List<Integer> matchingIndexes,
                                                       Set<Integer> boundIndexes,
                                                       ParseContext bindingContext) {
        if (matchingIndexes.isEmpty()) {
            throw bindingContext.fail("No unresolved outer condition matched type " + binding.conditionType());
        }

        int selectedIndex;
        if (binding.matchIndex() != null) {
            int requestedOccurrence = binding.matchIndex();
            if (requestedOccurrence >= matchingIndexes.size()) {
                throw bindingContext.fail("match_index " + requestedOccurrence + " exceeds matched count " + matchingIndexes.size());
            }
            selectedIndex = matchingIndexes.get(requestedOccurrence);
        } else {
            if (matchingIndexes.size() != 1) {
                throw bindingContext.fail("Expected exactly 1 unresolved outer condition for "
                        + binding.conditionType() + " but matched " + matchingIndexes.size()
                        + "; specify matches or match_index to disambiguate");
            }
            selectedIndex = matchingIndexes.getFirst();
        }

        if (boundIndexes.contains(selectedIndex)) {
            throw bindingContext.fail("Outer condition at index " + selectedIndex + " was already bound by another condition_binding");
        }
        return selectedIndex;
    }

    private List<RuleBranch> compileCandidates(ResourceLocation modifierId,
                                               List<CandidateGroupSpec> candidateGroups,
                                               TableScope ruleScope,
                                               Supplier<JsonObject> codecSupplier,
                                               List<RuleBranch> hostBranches,
                                               ParseContext documentContext) {
        List<RuleBranch> compiledCandidates = new ArrayList<>();

        for (CandidateGroupSpec group : candidateGroups) {
            ParseContext groupContext = documentContext.withSection("candidate:" + group.id());
            TableScope groupScope = ruleScope.intersect(resolveTableScope(group.tables(), codecSupplier, groupContext));
            if (groupScope.isEmpty()) {
                continue;
            }

            List<LootItemCondition> groupConditions = group.predicates();
            List<ResourceLocation> itemIds = group.items();
            var groupAnnotations = buildAnnotations(
                    modifierId, group.id(), group.annotations(), codecSupplier, groupContext);

            boolean matchedHost = false;
            // 候选组继承宿主开放分支的门控；清空能力仍由宿主分支表达，封闭分支产物由其自身决定。
            for (RuleBranch hostBranch : hostBranches) {
                if (!(hostBranch.effect() instanceof RuleEffect.OpaqueEffect hostEffect)) {
                    continue;
                }
                TableScope sharedScope = hostBranch.scope().intersect(groupScope);
                if (sharedScope.isEmpty()) {
                    continue;
                }

                for (var candidate : itemIds) {
                    if (!hostEffect.outputScope().includes(candidate)) {
                        throw groupContext.fail("Candidate outside output scope: " + candidate);
                    }
                }
                matchedHost = true;
                RuleBranch.BranchNotes mergedNotes = new RuleBranch.BranchNotes(
                        group.countsForCompletion(),
                        concat(hostBranch.notes().conditions(), groupAnnotations.notes()));
                compiledCandidates.add(new RuleBranch(
                        sharedScope,
                        hostBranch.inputTests(),
                        hostBranch.requirements(),
                        concat(hostBranch.conditions(), groupConditions),
                        concat(hostBranch.prerequisites(), groupAnnotations.prerequisites()),
                        hostBranch.trigger(),
                        new RuleEffect.OpaqueEffect(OpaqueMutationKind.APPEND_ONLY,
                                new ItemScope.Items(Set.copyOf(itemIds)), itemIds),
                        mergedNotes));
            }

            if (!matchedHost) {
                throw groupContext.fail("Candidate group requires an overlapping open effect branch");
            }
        }
        return List.copyOf(compiledCandidates);
    }

    private TableScope resolveTableScope(TableSelector selector,
                                         Supplier<JsonObject> codecSupplier,
                                         ParseContext context) {
        return switch (selector) {
            case UnrestrictedTables ignored -> TableScope.Unrestricted.INSTANCE;
            case PrefixTable(var prefix) -> new TableScope.PrefixTables(Set.of(prefix));
            case ExplicitTables(Set<ResourceLocation> tableIds) -> new TableScope.ExactTables(tableIds);
            case CodecTableList(CodecPath codecPath) -> {
                try {
                    List<JsonElement> rawValues = LootRuleJson.codecList(codecPath, codecSupplier.get());
                    Set<ResourceLocation> tableIds = new LinkedHashSet<>();
                    for (JsonElement value : rawValues) {
                        tableIds.add(LootRuleJson.id(value));
                    }
                    yield new TableScope.ExactTables(tableIds);
                } catch (IllegalArgumentException failure) {
                    throw context.fail(failure.getMessage(), failure);
                }
            }
        };
    }

    private LootItemCondition resolveStructureCondition(StructureSelector selector,
                                                        Supplier<JsonObject> codecSupplier,
                                                        ParseContext context) {
        return switch (selector) {
            case ExplicitStructures(var predicate) -> predicate;
            case CodecStructureList(var path, var fallback) -> {
                try {
                    var values = LootRuleJson.codecList(path, codecSupplier.get());
                    var entries = values.stream().map(LootRuleJson::string).toList();
                    yield parser.structures(entries, context);
                } catch (CodecPath.MissingField missing) {
                    if (fallback != null) {
                        yield fallback;
                    }
                    throw context.fail(missing.getMessage(), missing);
                } catch (IllegalArgumentException failure) {
                    throw context.fail(failure.getMessage(), failure);
                }
            }
        };
    }

    private record Annotations(List<LootConditionInfo> prerequisites, List<LootConditionInfo> notes) {}

    private static Annotations buildAnnotations(ResourceLocation modifierId, String sectionName,
                                                AnnotationSpec annotations, Supplier<JsonObject> codecSupplier,
                                                ParseContext context) {
        if (annotations.isEmpty()) {
            return new Annotations(List.of(), List.of());
        }

        var prerequisites = new ArrayList<LootConditionInfo>();
        var notes = new ArrayList<LootConditionInfo>();
        AssumptionSpec assumption = annotations.assumption();
        if (assumption != null) {
            LootConditionInfo assumptionInfo = createAnnotationInfo(
                    modifierId, sectionName, assumption.translationKey(), true, null);
            var equipment = assumption.necessaryEquipment();
            if (equipment != null) {
                assumptionInfo = equipment.attach(assumptionInfo);
            }
            prerequisites.add(assumptionInfo);
        }

        for (WorldConditionNoteSpec worldNote : annotations.worldConditions()) {
            Double threshold = worldNote.thresholdFromCodec() == null
                    ? null
                    : readCodecProbability(worldNote.thresholdFromCodec(), codecSupplier, context);
            var target = worldNote.controlledAssumption() ? prerequisites : notes;
            target.add(createAnnotationInfo(
                    modifierId, sectionName, worldNote.translationKey(), worldNote.controlledAssumption(), threshold));
        }
        return new Annotations(List.copyOf(prerequisites), List.copyOf(notes));
    }

    private static LootConditionInfo createAnnotationInfo(ResourceLocation modifierId,
                                                          String sectionName,
                                                          String translationKey,
                                                          boolean controlledAssumption,
                                                          @Nullable Double threshold) {
        Component label;
        if (threshold == null) {
            label = Component.translatable(translationKey);
        } else {
            String formattedPercent = String.format(Locale.ROOT, "%.3g%%", threshold * 100.0);
            label = Component.translatable(translationKey, formattedPercent);
        }

        ConditionSemantics semantics = controlledAssumption
                ? new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.HYPOTHETICAL)
                : new ConditionSemantics.Unknown("world_fact");
        ConditionIdentity identity = new ConditionIdentity(
                modifierId + "/" + sectionName + "/" + translationKey + "/" + threshold, true);
        return new LootConditionInfo(modifierId, label, null)
                .withSemantics(semantics)
                .withIdentity(identity);
    }

    private static TriggerSpec compileTrigger(TriggerDeclaration declaration,
                                              Supplier<JsonObject> codecSupplier,
                                              ParseContext branchContext) {
        return switch (declaration) {
            case ExactTrigger(double probability) -> new TriggerSpec.ExactChance(probability);
            case UpperBoundTrigger(Double literalUpper, CodecPath codecUpperPath, boolean completesTrigger) -> {
                double resolvedUpper = resolveUpperBound(literalUpper, codecUpperPath, codecSupplier, branchContext);
                yield completesTrigger
                        ? new TriggerSpec.ExactChance(resolvedUpper)
                        : new TriggerSpec.BoundedChance(resolvedUpper);
            }
            case WorldFactTrigger(Double literalUpper, CodecPath codecUpperPath, boolean completesTrigger) -> {
                Double resolvedUpper = literalUpper == null && codecUpperPath == null
                        ? null
                        : resolveUpperBound(literalUpper, codecUpperPath, codecSupplier, branchContext);
                yield completesTrigger
                        ? new TriggerSpec.ExactChance(resolvedUpper == null ? 1.0 : resolvedUpper)
                        : new TriggerSpec.WorldFact(resolvedUpper);
            }
        };
    }

    private static double resolveUpperBound(@Nullable Double literalUpper,
                                            @Nullable CodecPath codecUpperPath,
                                            Supplier<JsonObject> codecSupplier,
                                            ParseContext context) {
        if (codecUpperPath != null) {
            double rawValue = readCodecProbability(codecUpperPath, codecSupplier, context);
            return TriggerSpec.ExactChance.fromFloat((float) rawValue).probability();
        }
        return Objects.requireNonNull(literalUpper, "literalUpper");
    }

    private static double readCodecProbability(CodecPath codecPath,
                                               Supplier<JsonObject> codecSupplier,
                                               ParseContext context) {
        try {
            return LootRuleJson.probability(codecPath.single(codecSupplier.get()));
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static <T> List<T> concat(List<T> first, List<T> second) {
        if (first.isEmpty()) {
            return List.copyOf(second);
        }
        if (second.isEmpty()) {
            return List.copyOf(first);
        }
        List<T> joined = new ArrayList<>(first.size() + second.size());
        joined.addAll(first);
        joined.addAll(second);
        return List.copyOf(joined);
    }

    /** 编译完成后的领域语义与可能更新过的外层条件列表。 */
    record Binding(Domain domain, List<LootItemCondition> conditions) {}
}
