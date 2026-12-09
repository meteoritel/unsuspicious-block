package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ItemScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.OpaqueMutationKind;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.platform.loot.LootConditionCombiner.BranchSelector;
import com.meteorite.unsuspiciousblock.platform.loot.LootDeclaredEffects.ScopedEffect;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AnnotationSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AssumptionSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.BranchOrdering;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.BranchSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CandidateGroupSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecPredicate;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecStructureList;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecTableList;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.EquipmentSpec;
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
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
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
 * 负责单次扫描 {@code loot_modifier_rules} 数据包目录并按 {@code schema_version} 分发至对应版本解析器；
 * 随后以语义独立的 {@link #bindStandalone} 与 {@link #bindOverlay} 入口将强类型声明编译为领域模型。
 */
final class LootRuleDeclarations {
    private static final String DIRECTORY = "loot_modifier_rules";
    private static final Set<Integer> SUPPORTED_SCHEMAS = Set.of(LootRuleV5Parser.SCHEMA_VERSION);
    private static final int MAX_CANDIDATES = 256;

    private final AnalysisContext analysisContext;
    private final Map<ResourceLocation, LootRuleDocument> documents;
    private final Map<ResourceLocation, String> packConflicts = new HashMap<>();
    private final Set<ResourceLocation> registeredTables;

    @SuppressWarnings("resource") // 结构与战利品表键集合由当前服务端资源代持有。
    LootRuleDeclarations(AnalysisContext analysisContext) {
        this.analysisContext = analysisContext;

        Set<ResourceLocation> knownTables = new HashSet<>(
                analysisContext.server().reloadableRegistries().getKeys(Registries.LOOT_TABLE));
        knownTables.add(LootTableIdCondition.UNKNOWN_LOOT_TABLE);
        this.registeredTables = Set.copyOf(knownTables);

        this.documents = RuleDataPacks.load(
                analysisContext.server().getResourceManager(),
                DIRECTORY,
                "target_modifier",
                true,
                SUPPORTED_SCHEMAS,
                LootRuleDeclarations::dispatchVersionParser,
                packConflicts::put
        );
    }

    /**
     * 统一版本分发入口：后续演进新 Schema 版本时只在此新增分发分支，避免重复扫盘。
     */
    private static LootRuleDocument dispatchVersionParser(ResourceLocation sourceFile, JsonObject rootJson) {
        int schemaVersion = rootJson.get("schema_version").getAsInt();
        return switch (schemaVersion) {
            case LootRuleV5Parser.SCHEMA_VERSION -> LootRuleV5Parser.parse(sourceFile, rootJson);
            default -> throw new IllegalArgumentException(
                    "[file=" + sourceFile + "] Unsupported loot_modifier_rules schema_version: " + schemaVersion);
        };
    }

    /**
     * 当 Tier 1/2 未产出基础领域规则时，尝试绑定独立声明（{@code mode: "standalone"}）。
     */
    @Nullable Binding bindStandalone(ResourceLocation modifierId,
                                     @Nullable ResourceLocation codecType,
                                     Supplier<JsonObject> codecSupplier,
                                     List<LootItemCondition> outerConditions) {
        LootRuleDocument document = lookupDocument(modifierId);
        if (!(document instanceof StandaloneDocument standalone)) {
            return null;
        }

        ParseContext documentContext = new ParseContext(standalone.sourceFile(), modifierId, "standalone");
        verifyTargetContract(standalone, modifierId, codecType, documentContext);

        Domain compiledDomain = compileStandalone(standalone, codecSupplier, documentContext);
        return new Binding(compiledDomain, outerConditions);
    }

    /**
     * 在 Tier 1/2 已产出的基础领域规则之上，尝试叠加 {@code mode: "overlay"} 声明。
     */
    @Nullable Binding bindOverlay(ResourceLocation modifierId,
                                  @Nullable ResourceLocation codecType,
                                  Supplier<JsonObject> codecSupplier,
                                  List<LootItemCondition> outerConditions,
                                  Domain baseDomain,
                                  NeoForgeLootConditionSemantics conditionSemantics) {
        Objects.requireNonNull(baseDomain, "baseDomain");
        LootRuleDocument document = lookupDocument(modifierId);
        if (!(document instanceof OverlayDocument overlay)) {
            return null;
        }

        ParseContext documentContext = new ParseContext(overlay.sourceFile(), modifierId, "overlay");
        verifyTargetContract(overlay, modifierId, codecType, documentContext);

        return compileOverlay(overlay, codecSupplier, outerConditions, baseDomain, conditionSemantics, documentContext);
    }

    private @Nullable LootRuleDocument lookupDocument(ResourceLocation modifierId) {
        String conflictMessage = packConflicts.get(modifierId);
        if (conflictMessage != null) {
            throw new IllegalArgumentException("[modifier=" + modifierId + "] " + conflictMessage);
        }
        return documents.get(modifierId);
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
        List<BranchSelector> priorSelectors = new ArrayList<>();

        for (BranchSpec branchSpec : standalone.branches()) {
            ParseContext branchContext = documentContext.withSection("branch:" + branchSpec.id());
            List<RuleBranch> expandedBranches = compileBranch(
                    standalone.targetModifier(), branchSpec, ruleScope, standalone.sharedRequirements(),
                    codecSupplier, branchContext);

            if (standalone.branchOrdering() == BranchOrdering.FIRST_MATCHING) {
                expandedBranches = applyFirstMatchingGuards(expandedBranches, standalone.sharedRequirements(),
                        priorSelectors, branchContext);
            }
            compiledBranches.addAll(expandedBranches);
        }

        List<RuleBranch> candidateBranches = compileCandidates(
                standalone.targetModifier(), standalone.candidates(), ruleScope, codecSupplier,
                compiledBranches, documentContext);

        BranchModel branchModel = assembleBranchModel(
                standalone.branchOrdering(), standalone.noOpMass(), compiledBranches, candidateBranches, documentContext);
        RuleProvenance provenance = new RuleProvenance(
                RuleProvenance.Tier.DATAPACK_INSTANCE,
                standalone.sourceFile().toString(),
                Integer.toString(standalone.schemaVersion()));
        return new Domain(provenance, ruleScope, branchModel);
    }

    private List<RuleBranch> applyFirstMatchingGuards(List<RuleBranch> expandedBranches,
                                                      List<ContextRequirement> sharedRequirements,
                                                      List<BranchSelector> priorSelectors,
                                                      ParseContext branchContext) {
        for (RuleBranch branch : expandedBranches) {
            if (!branch.requirements().equals(sharedRequirements)) {
                throw branchContext.fail("first_matching requires all branches to share the same context requirements");
            }
        }

        List<RuleBranch> reachableBranches = new ArrayList<>(expandedBranches.size());
        for (RuleBranch branch : expandedBranches) {
            RuleBranch guarded = LootConditionCombiner.excludePriorSelectors(
                    branch, priorSelectors, registeredTables, branchContext);
            if (guarded != null) {
                reachableBranches.add(guarded);
            }
        }

        for (RuleBranch branch : expandedBranches) {
            priorSelectors.add(new BranchSelector(branch.scope(), branch.conditions()));
        }
        return reachableBranches;
    }

    private static BranchModel assembleBranchModel(BranchOrdering ordering,
                                                   double noOpMass,
                                                   List<RuleBranch> compiledBranches,
                                                   List<RuleBranch> candidateBranches,
                                                   ParseContext documentContext) {
        return switch (ordering) {
            case SEQUENTIAL, FIRST_MATCHING -> new BranchModel.Sequential(concat(compiledBranches, candidateBranches));
            case EXCLUSIVE -> {
                if (!candidateBranches.isEmpty()) {
                    throw documentContext.fail("Grouped candidates require a sequential or first_matching branch_model");
                }
                yield new BranchModel.Exclusive(compiledBranches, noOpMass);
            }
        };
    }

    private Binding compileOverlay(OverlayDocument overlay,
                                   Supplier<JsonObject> codecSupplier,
                                   List<LootItemCondition> outerConditions,
                                   Domain baseDomain,
                                   NeoForgeLootConditionSemantics conditionSemantics,
                                   ParseContext documentContext) {
        List<LootItemCondition> updatedOuterConditions = bindOuterConditions(
                overlay.conditionBindings(), codecSupplier, outerConditions, conditionSemantics, documentContext);

        List<LootConditionInfo> addedAnnotations = buildAnnotations(
                overlay.targetModifier(), "overlay", overlay.annotations(), codecSupplier, documentContext);

        BranchModel baseBranchModel = baseDomain.branches();
        List<RuleBranch> annotatedBranches = new ArrayList<>(baseBranchModel.branches().size());
        for (RuleBranch existingBranch : baseBranchModel.branches()) {
            RuleBranch.BranchNotes mergedNotes = new RuleBranch.BranchNotes(
                    existingBranch.notes().countsForCompletion(),
                    concat(existingBranch.notes().conditions(), addedAnnotations));
            annotatedBranches.add(new RuleBranch(
                    existingBranch.scope(), existingBranch.inputTests(), existingBranch.requirements(),
                    existingBranch.conditions(), existingBranch.trigger(), existingBranch.effect(), mergedNotes));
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

    private List<RuleBranch> compileBranch(ResourceLocation modifierId,
                                           BranchSpec branchSpec,
                                           TableScope parentScope,
                                           List<ContextRequirement> sharedRequirements,
                                           Supplier<JsonObject> codecSupplier,
                                           ParseContext branchContext) {
        TableScope branchScope = parentScope.intersect(
                resolveTableScope(branchSpec.tables(), codecSupplier, branchContext));
        if (branchScope.isEmpty()) {
            return List.of();
        }

        List<ContextRequirement> mergedRequirements = concat(sharedRequirements, branchSpec.requirements());
        List<LootItemCondition> branchConditions = new ArrayList<>(
                parsePredicates(branchSpec.rawPredicates(), branchContext));
        if (branchSpec.locationStructures() != null) {
            branchConditions.add(resolveStructureCondition(
                    branchSpec.locationStructures(), codecSupplier, branchContext));
        }

        List<LootConditionInfo> branchAnnotationList = buildAnnotations(
                modifierId, branchSpec.id(), branchSpec.annotations(), codecSupplier, branchContext);
        RuleBranch.BranchNotes branchNotes = new RuleBranch.BranchNotes(
                branchSpec.countsForCompletion(), branchAnnotationList);
        TriggerSpec compiledTrigger = compileTrigger(branchSpec.trigger(), codecSupplier, branchContext);

        LootDeclaredEffects effectBinder = new LootDeclaredEffects(analysisContext.ops(), codecSupplier);
        List<ScopedEffect> scopedEffects = bindScopedEffects(
                effectBinder, branchSpec.effect(), branchScope, branchContext);

        List<RuleBranch> resultBranches = new ArrayList<>(scopedEffects.size());
        for (ScopedEffect scopedEffect : scopedEffects) {
            resultBranches.add(new RuleBranch(scopedEffect.scope(), List.of(), mergedRequirements,
                    branchConditions, compiledTrigger, scopedEffect.effect(), branchNotes));
        }
        return List.copyOf(resultBranches);
    }

    private List<ScopedEffect> bindScopedEffects(LootDeclaredEffects effectBinder,
                                                 LootRuleDocument.EffectDeclaration effectDeclaration,
                                                 TableScope branchScope,
                                                 ParseContext branchContext) {
        try {
            return effectBinder.bindScoped(
                    effectDeclaration.kind(), effectDeclaration.payload(), branchScope, registeredTables);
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

            JsonElement predicateJson = resolvePredicateJson(binding.predicateSource(), codecSupplier, bindingContext);
            LootItemCondition replacement = parsePredicate(predicateJson, bindingContext);
            updatedConditions.set(targetIndex, replacement);
            boundIndexes.add(targetIndex);
        }
        return List.copyOf(updatedConditions);
    }

    private List<Integer> findMatchingUnresolvedOuterConditions(OuterConditionBindingSpec binding,
                                                                List<LootItemCondition> outerConditions,
                                                                NeoForgeLootConditionSemantics conditionSemantics,
                                                                ParseContext bindingContext) {
        JsonElement expectedCanonical = binding.expectedConditionJson() == null
                ? null
                : LootCodecCanonicalizer.json(binding.expectedConditionJson());

        List<Integer> matchingIndexes = new ArrayList<>();
        for (int index = 0; index < outerConditions.size(); index++) {
            LootItemCondition condition = outerConditions.get(index);
            ResourceLocation registeredType = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
            if (!binding.conditionType().equals(registeredType)) {
                continue;
            }
            if (LootConditionHandlers.get(binding.conditionType()) != null) {
                continue;
            }
            var semanticResult = conditionSemantics.resolveCondition(condition, analysisContext.ops());
            if (semanticResult != null && semanticResult.cacheable()) {
                continue;
            }
            if (expectedCanonical != null && !matchesCanonicalCondition(condition, expectedCanonical, bindingContext)) {
                continue;
            }
            matchingIndexes.add(index);
        }
        return matchingIndexes;
    }

    private boolean matchesCanonicalCondition(LootItemCondition condition,
                                              JsonElement expectedCanonical,
                                              ParseContext bindingContext) {
        try {
            JsonElement encoded = LootItemCondition.DIRECT_CODEC.encodeStart(analysisContext.ops(), condition).getOrThrow();
            return expectedCanonical.equals(LootCodecCanonicalizer.json(encoded));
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

    private static JsonElement resolvePredicateJson(LootRuleDocument.PredicateSource source,
                                                    Supplier<JsonObject> codecSupplier,
                                                    ParseContext bindingContext) {
        return switch (source) {
            case LiteralPredicate(JsonElement predicateJson) -> predicateJson;
            case CodecPredicate(CodecPath codecPath) -> {
                try {
                    yield codecPath.single(codecSupplier.get());
                } catch (IllegalArgumentException failure) {
                    throw bindingContext.fail(failure.getMessage(), failure);
                }
            }
        };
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

            List<LootItemCondition> groupConditions = parsePredicates(group.rawPredicates(), groupContext);
            List<ResourceLocation> itemIds = resolveCandidateItemIds(group.rawItemEntries(), groupContext);
            List<LootConditionInfo> groupAnnotations = buildAnnotations(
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
                        concat(hostBranch.notes().conditions(), groupAnnotations));
                compiledCandidates.add(new RuleBranch(
                        sharedScope,
                        hostBranch.inputTests(),
                        hostBranch.requirements(),
                        concat(hostBranch.conditions(), groupConditions),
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

    private static List<ResourceLocation> resolveCandidateItemIds(List<String> rawEntries, ParseContext groupContext) {
        Set<ResourceLocation> itemIds = new LinkedHashSet<>();

        for (String rawEntry : rawEntries) {
            if (rawEntry.startsWith("#")) {
                ResourceLocation tagId = parseTagId(rawEntry, groupContext);
                TagKey<Item> itemTag = TagKey.create(Registries.ITEM, tagId);
                var tagMembers = BuiltInRegistries.ITEM.getTag(itemTag)
                        .orElseThrow(() -> groupContext.fail("Unknown candidate item tag: " + rawEntry));
                for (Holder<Item> holder : tagMembers) {
                    if (holder.value() == Items.AIR) {
                        continue;
                    }
                    itemIds.add(BuiltInRegistries.ITEM.getKey(holder.value()));
                    if (itemIds.size() > MAX_CANDIDATES) {
                        throw groupContext.fail("Candidate item count exceeds maximum limit " + MAX_CANDIDATES);
                    }
                }
            } else {
                Item item = resolveRegisteredItem(rawEntry, groupContext);
                itemIds.add(BuiltInRegistries.ITEM.getKey(item));
                if (itemIds.size() > MAX_CANDIDATES) {
                    throw groupContext.fail("Candidate item count exceeds maximum limit " + MAX_CANDIDATES);
                }
            }
        }

        if (itemIds.isEmpty()) {
            throw groupContext.fail("Candidate item group resolved to zero valid items");
        }
        return List.copyOf(itemIds);
    }

    private TableScope resolveTableScope(TableSelector selector,
                                         Supplier<JsonObject> codecSupplier,
                                         ParseContext context) {
        return switch (selector) {
            case UnrestrictedTables ignored -> TableScope.Unrestricted.INSTANCE;
            case PrefixTable(String rawPrefix) -> {
                try {
                    yield new TableScope.PrefixTables(Set.of(TableScope.Prefix.parse(rawPrefix)));
                } catch (IllegalArgumentException failure) {
                    throw context.fail(failure.getMessage(), failure);
                }
            }
            case ExplicitTables(Set<ResourceLocation> tableIds) -> new TableScope.ExactTables(tableIds);
            case CodecTableList(CodecPath codecPath) -> {
                try {
                    List<JsonElement> rawValues = LootRuleJson.codecList(codecPath.expression(), codecSupplier.get());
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

    @SuppressWarnings("resource") // 结构注册表生命周期由服务端持有。
    private LootItemCondition resolveStructureCondition(StructureSelector selector,
                                                        Supplier<JsonObject> codecSupplier,
                                                        ParseContext branchContext) {
        List<String> rawEntries = resolveStructureEntries(selector, codecSupplier, branchContext);
        Registry<Structure> structureRegistry = analysisContext.server().registryAccess().registryOrThrow(Registries.STRUCTURE);
        Set<Holder<Structure>> structures = new LinkedHashSet<>();

        for (String rawEntry : rawEntries) {
            if (rawEntry.startsWith("#")) {
                ResourceLocation tagId = parseTagId(rawEntry, branchContext);
                TagKey<Structure> tagKey = TagKey.create(Registries.STRUCTURE, tagId);
                var members = structureRegistry.getTag(tagKey)
                        .orElseThrow(() -> branchContext.fail("Unknown structure tag: " + rawEntry));
                members.forEach(structures::add);
            } else {
                ResourceLocation structureId = ResourceLocation.tryParse(rawEntry);
                if (structureId == null || structureId.getPath().isEmpty()) {
                    throw branchContext.fail("Invalid structure id: " + rawEntry);
                }
                ResourceKey<Structure> structureKey = ResourceKey.create(Registries.STRUCTURE, structureId);
                Holder<Structure> holder = structureRegistry.getHolder(structureKey)
                        .orElseThrow(() -> branchContext.fail("Unknown structure: " + rawEntry));
                structures.add(holder);
            }
        }
        return LoadedLootLocation.structurePieceCondition(List.copyOf(structures));
    }

    private static List<String> resolveStructureEntries(StructureSelector selector,
                                                        Supplier<JsonObject> codecSupplier,
                                                        ParseContext branchContext) {
        return switch (selector) {
            case ExplicitStructures(List<String> rawEntries) -> rawEntries;
            case CodecStructureList(CodecPath codecPath, @Nullable List<String> fallbackWhenAbsent) -> {
                try {
                    List<JsonElement> encodedValues = LootRuleJson.codecList(codecPath.expression(), codecSupplier.get());
                    List<String> resolvedEntries = new ArrayList<>(encodedValues.size());
                    for (JsonElement element : encodedValues) {
                        resolvedEntries.add(LootRuleJson.string(element));
                    }
                    yield List.copyOf(resolvedEntries);
                } catch (CodecPath.MissingField missing) {
                    if (fallbackWhenAbsent != null) {
                        yield fallbackWhenAbsent;
                    }
                    throw branchContext.fail(missing.getMessage(), missing);
                } catch (IllegalArgumentException failure) {
                    throw branchContext.fail(failure.getMessage(), failure);
                }
            }
        };
    }

    private List<LootConditionInfo> buildAnnotations(ResourceLocation modifierId,
                                                     String sectionName,
                                                     AnnotationSpec annotations,
                                                     Supplier<JsonObject> codecSupplier,
                                                     ParseContext context) {
        if (annotations.isEmpty()) {
            return List.of();
        }

        List<LootConditionInfo> infos = new ArrayList<>();
        AssumptionSpec assumption = annotations.assumption();
        if (assumption != null) {
            LootConditionInfo assumptionInfo = createAnnotationInfo(
                    modifierId, sectionName, assumption.translationKey(), true, null);
            EquipmentSpec equipment = assumption.necessaryEquipment();
            if (equipment != null) {
                Item verifiedItem = resolveRegisteredItem(equipment.itemId().toString(), context);
                ResourceLocation itemKey = BuiltInRegistries.ITEM.getKey(verifiedItem);
                assumptionInfo = new EquipmentRequirement(equipment.provider(), itemKey, equipment.role())
                        .attach(assumptionInfo);
            }
            infos.add(assumptionInfo);
        }

        for (WorldConditionNoteSpec worldNote : annotations.worldConditions()) {
            Double threshold = worldNote.thresholdFromCodec() == null
                    ? null
                    : readCodecProbability(worldNote.thresholdFromCodec(), codecSupplier, context);
            infos.add(createAnnotationInfo(
                    modifierId, sectionName, worldNote.translationKey(), worldNote.controlledAssumption(), threshold));
        }
        return List.copyOf(infos);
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
            case WorldFactTrigger(Double literalUpper, CodecPath codecUpperPath,
                                  CodecPath disableWhenZeroSeedThreshold, boolean completesTrigger) -> {
                // 地点种子门槛决定某处结构是否具备触发资格，非零值不折算为单次抽取概率上界；仅 0 值可确定短路禁用。
                if (disableWhenZeroSeedThreshold != null) {
                    double seedThreshold = readCodecProbability(disableWhenZeroSeedThreshold, codecSupplier, branchContext);
                    if (seedThreshold == 0.0) {
                        yield new TriggerSpec.ExactChance(0.0);
                    }
                }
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

    private List<LootItemCondition> parsePredicates(List<JsonElement> rawPredicates, ParseContext context) {
        if (rawPredicates.isEmpty()) {
            return List.of();
        }
        List<LootItemCondition> conditions = new ArrayList<>(rawPredicates.size());
        for (JsonElement rawPredicate : rawPredicates) {
            conditions.add(parsePredicate(rawPredicate, context));
        }
        return List.copyOf(conditions);
    }

    private LootItemCondition parsePredicate(JsonElement rawPredicate, ParseContext context) {
        try {
            return LootRuleJson.predicate(rawPredicate, analysisContext.ops());
        } catch (IllegalArgumentException failure) {
            throw context.fail("Invalid loot condition predicate: " + failure.getMessage(), failure);
        }
    }

    private static Item resolveRegisteredItem(String rawItemId, ParseContext context) {
        ResourceLocation itemId = ResourceLocation.tryParse(rawItemId);
        if (itemId == null || itemId.getPath().isEmpty()) {
            throw context.fail("Invalid item id: " + rawItemId);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(itemId)
                .orElseThrow(() -> context.fail("Unknown item: " + itemId));
        if (new ItemStack(item).isEmpty()) {
            throw context.fail("Empty item: " + itemId);
        }
        return item;
    }

    private static ResourceLocation parseTagId(String rawTag, ParseContext context) {
        ResourceLocation tagId = ResourceLocation.tryParse(rawTag.substring(1));
        if (tagId == null || tagId.getPath().isEmpty()) {
            throw context.fail("Invalid tag id: " + rawTag);
        }
        return tagId;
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
