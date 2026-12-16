package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement.EntityRole;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement.PlayerRole;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AnnotationSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AssumptionSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.BranchOrdering;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.BranchSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CandidateGroupSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecPredicate;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecStructureList;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.CodecTableList;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.EffectDeclaration;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.EquipmentSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ExactTrigger;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ExplicitStructures;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ExplicitTables;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.LiteralPredicate;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.OuterConditionBindingSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.OverlayDocument;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ParseContext;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.PredicateSource;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.PrefixTable;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.StandaloneDocument;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.StructureSelector;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.TableSelector;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.TriggerDeclaration;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.UnrestrictedTables;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.UpperBoundTrigger;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.WorldConditionNoteSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.WorldFactTrigger;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Schema v5 战利品修改器声明的边界 JSON 解析与严格白名单校验器。
 * <p>
 * 仅负责把原始 {@link JsonObject} 校验并转换为不可变的 {@link LootRuleDocument}，
 * 不接触注册表、服务端实例或 Codec 运行期求值。
 */
final class LootRuleV5Parser {
    static final int SCHEMA_VERSION = 5;

    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");

    private static final Set<String> STANDALONE_ALLOWED_KEYS = Set.of(
            "schema_version", "mode", "priority",
            "target_modifier", "target_modifier_type",
            "mod_version", "mod_version_range",
            "tables", "branch_model", "no_op_mass",
            "context_requirements", "requires_origin", "requires_entity", "entity_role", "requires_player", "player_role",
            "requires_block_state", "requires_tool",
            "branches", "candidates"
    );

    private static final Set<String> OVERLAY_ALLOWED_KEYS = Set.of(
            "schema_version", "mode", "priority",
            "target_modifier", "target_modifier_type",
            "mod_version", "mod_version_range",
            "condition_bindings", "candidates",
            "assumption", "necessary_equipped_item", "completes_trigger", "world_conditions"
    );

    private static final Set<String> CONTEXT_REQUIREMENT_KEYS = Set.of(
            "requires_origin", "requires_entity", "entity_role", "requires_player", "player_role", "requires_block_state", "requires_tool"
    );

    private static final Set<String> BRANCH_ALLOWED_KEYS = Set.of(
            "id", "tables", "conditions", "location_structures",
            "context_requirements", "requires_origin", "requires_entity", "entity_role", "requires_player", "player_role",
            "requires_block_state", "requires_tool",
            "assumption", "necessary_equipped_item", "completes_trigger", "world_conditions",
            "probability", "counts_for_completion",
            "effect", "operation",
            "items", "item", "item_from_codec", "stack_from_codec", "items_from_codec",
            "from_codec_item_list", "open_candidates", "split_stacks", LootDeclaredEffects.OUTPUT_NAMESPACES,
            "choices", "table", "table_from_codec", "call_kind", "merge_mode", "fresh_context"
    );

    private static final Set<String> CANDIDATE_ALLOWED_KEYS = Set.of(
            "id", "tables", "conditions", "items", "counts_for_completion",
            "assumption", "necessary_equipped_item", "completes_trigger", "world_conditions"
    );

    private static final Set<String> OUTER_BINDING_ALLOWED_KEYS = Set.of(
            "id", "condition_type", "matches", "match_index", "predicate", "predicate_from_codec"
    );

    private static final Set<String> PROBABILITY_ALLOWED_KEYS = Set.of(
            "mode", "chance", "upper_bound", "upper_bound_from_codec", "seed_threshold_from_codec"
    );

    private static final Set<String> EQUIPMENT_ALLOWED_KEYS = Set.of("provider", "item", "player");
    private static final Set<String> WORLD_NOTE_ALLOWED_KEYS = Set.of("key", "assumption", "threshold_from_codec");
    private static final Set<String> STRUCTURE_ALLOWED_KEYS = Set.of("ids", "from_codec_id_list", "when_absent");

    private LootRuleV5Parser() {}

    /**
     * 解析并校验单份 Schema v5 声明 JSON。
     */
    static LootRuleDocument parse(ResourceLocation sourceFile, JsonObject rootJson) {
        ParseContext fileContext = new ParseContext(sourceFile, null, null);
        ResourceLocation targetModifier = parseResourceId(rootJson, "target_modifier", fileContext);
        ParseContext documentContext = fileContext.withModifier(targetModifier);

        ResourceLocation targetModifierType = rootJson.has("target_modifier_type")
                ? parseResourceId(rootJson, "target_modifier_type", documentContext)
                : null;
        String modVersionRange = optionalString(rootJson, "mod_version_range", documentContext);
        String exactModVersion = optionalString(rootJson, "mod_version", documentContext);
        String mode = requiredString(rootJson, "mode", documentContext);

        return switch (mode) {
            case "standalone" -> parseStandalone(rootJson, sourceFile, targetModifier, targetModifierType,
                    modVersionRange, exactModVersion, documentContext);
            case "overlay" -> parseOverlay(rootJson, sourceFile, targetModifier, targetModifierType,
                    modVersionRange, exactModVersion, documentContext);
            default -> throw documentContext.fail("Unknown declaration mode: " + mode);
        };
    }

    private static StandaloneDocument parseStandalone(JsonObject rootJson,
                                                      ResourceLocation sourceFile,
                                                      ResourceLocation targetModifier,
                                                      @Nullable ResourceLocation targetModifierType,
                                                      @Nullable String modVersionRange,
                                                      @Nullable String exactModVersion,
                                                      ParseContext documentContext) {
        requireAllowedKeys(rootJson, STANDALONE_ALLOWED_KEYS, "standalone declaration", documentContext);

        TableSelector tables = parseTableSelector(rootJson.get("tables"), documentContext.withSection("tables"));
        List<ContextRequirement> sharedRequirements = parseContextRequirements(rootJson, documentContext);
        BranchOrdering branchOrdering = parseBranchOrdering(rootJson, documentContext);
        double noOpMass = parseNoOpMass(rootJson, branchOrdering, documentContext);

        List<BranchSpec> branches = parseBranches(rootJson, documentContext);
        if (branches.isEmpty()) {
            throw documentContext.fail("Standalone declaration requires at least one branch");
        }

        List<CandidateGroupSpec> candidates = parseCandidates(rootJson, documentContext);
        if (branchOrdering == BranchOrdering.EXCLUSIVE && !candidates.isEmpty()) {
            throw documentContext.fail("Grouped candidates require a sequential or first_matching branch_model");
        }

        return new StandaloneDocument(sourceFile, SCHEMA_VERSION, targetModifier, targetModifierType,
                modVersionRange, exactModVersion, tables, sharedRequirements, branchOrdering, noOpMass,
                branches, candidates);
    }

    private static OverlayDocument parseOverlay(JsonObject rootJson,
                                                ResourceLocation sourceFile,
                                                ResourceLocation targetModifier,
                                                @Nullable ResourceLocation targetModifierType,
                                                @Nullable String modVersionRange,
                                                @Nullable String exactModVersion,
                                                ParseContext documentContext) {
        requireAllowedKeys(rootJson, OVERLAY_ALLOWED_KEYS, "overlay declaration", documentContext);

        List<OuterConditionBindingSpec> conditionBindings = parseOuterConditionBindings(rootJson, documentContext);
        AnnotationSpec annotations = parseAnnotations(rootJson, documentContext.withSection("overlay"));
        List<CandidateGroupSpec> candidates = parseCandidates(rootJson, documentContext);

        return new OverlayDocument(sourceFile, SCHEMA_VERSION, targetModifier, targetModifierType,
                modVersionRange, exactModVersion, conditionBindings, annotations, candidates);
    }

    private static BranchOrdering parseBranchOrdering(JsonObject rootJson, ParseContext context) {
        if (!rootJson.has("branch_model")) {
            return BranchOrdering.SEQUENTIAL;
        }
        String rawModel = requiredString(rootJson, "branch_model", context);
        return switch (rawModel) {
            case "sequential" -> BranchOrdering.SEQUENTIAL;
            case "first_matching" -> BranchOrdering.FIRST_MATCHING;
            case "exclusive" -> BranchOrdering.EXCLUSIVE;
            default -> throw context.fail("Unknown branch_model: " + rawModel);
        };
    }

    private static double parseNoOpMass(JsonObject rootJson, BranchOrdering branchOrdering, ParseContext context) {
        if (!rootJson.has("no_op_mass")) {
            return 0.0;
        }
        if (branchOrdering != BranchOrdering.EXCLUSIVE) {
            throw context.fail("no_op_mass is only valid when branch_model is exclusive");
        }
        return parseProbability(rootJson.get("no_op_mass"), context.withSection("no_op_mass"));
    }

    private static List<BranchSpec> parseBranches(JsonObject rootJson, ParseContext documentContext) {
        List<JsonElement> rawBranches = optionalArray(rootJson, "branches", documentContext);
        List<BranchSpec> parsedBranches = new ArrayList<>(rawBranches.size());
        Set<String> seenBranchIds = new HashSet<>();

        for (int index = 0; index < rawBranches.size(); index++) {
            ParseContext entryContext = documentContext.withSection("branches[" + index + "]");
            JsonObject branchJson = requireObject(rawBranches.get(index), entryContext);
            String branchId = parseIdentifier(branchJson, "id", entryContext);
            ParseContext branchContext = documentContext.withSection("branch:" + branchId);

            if (!seenBranchIds.add(branchId)) {
                throw branchContext.fail("Duplicate branch id: " + branchId);
            }
            requireAllowedKeys(branchJson, BRANCH_ALLOWED_KEYS, "branch", branchContext);

            TableSelector tables = parseTableSelector(branchJson.get("tables"), branchContext);
            List<ContextRequirement> requirements = parseContextRequirements(branchJson, branchContext);
            List<JsonElement> rawPredicates = optionalArray(branchJson, "conditions", branchContext);
            StructureSelector locationStructures = branchJson.has("location_structures")
                    ? parseStructureSelector(requireObject(branchJson.get("location_structures"), branchContext), branchContext)
                    : null;
            AnnotationSpec annotations = parseAnnotations(branchJson, branchContext);
            TriggerDeclaration trigger = parseTrigger(branchJson, annotations, branchContext);
            EffectDeclaration effect = parseEffect(branchJson, branchContext);
            boolean countsForCompletion = optionalBoolean(branchJson, "counts_for_completion", true, branchContext);

            parsedBranches.add(new BranchSpec(branchId, tables, requirements, rawPredicates,
                    locationStructures, annotations, trigger, effect, countsForCompletion));
        }
        return List.copyOf(parsedBranches);
    }

    private static List<CandidateGroupSpec> parseCandidates(JsonObject rootJson, ParseContext documentContext) {
        List<JsonElement> rawCandidates = optionalArray(rootJson, "candidates", documentContext);
        List<CandidateGroupSpec> parsedGroups = new ArrayList<>(rawCandidates.size());
        Set<String> seenGroupIds = new HashSet<>();

        for (int index = 0; index < rawCandidates.size(); index++) {
            ParseContext entryContext = documentContext.withSection("candidates[" + index + "]");
            JsonObject candidateJson = requireObject(rawCandidates.get(index), entryContext);
            String groupId = parseIdentifier(candidateJson, "id", entryContext);
            ParseContext groupContext = documentContext.withSection("candidate:" + groupId);

            if (!seenGroupIds.add(groupId)) {
                throw groupContext.fail("Duplicate candidate group id: " + groupId);
            }
            requireAllowedKeys(candidateJson, CANDIDATE_ALLOWED_KEYS, "candidate group", groupContext);

            TableSelector tables = parseTableSelector(candidateJson.get("tables"), groupContext);
            List<JsonElement> rawPredicates = optionalArray(candidateJson, "conditions", groupContext);
            List<JsonElement> rawItems = requireArray(requireField(candidateJson, "items", groupContext), groupContext);
            List<String> itemEntries = new ArrayList<>(rawItems.size());
            for (JsonElement rawItem : rawItems) {
                itemEntries.add(requireString(rawItem, groupContext));
            }
            if (itemEntries.isEmpty()) {
                throw groupContext.fail("Candidate item group must not be empty");
            }

            AnnotationSpec annotations = parseAnnotations(candidateJson, groupContext);
            boolean countsForCompletion = optionalBoolean(candidateJson, "counts_for_completion", false, groupContext);

            parsedGroups.add(new CandidateGroupSpec(groupId, tables, rawPredicates, itemEntries,
                    annotations, countsForCompletion));
        }
        return List.copyOf(parsedGroups);
    }

    private static List<OuterConditionBindingSpec> parseOuterConditionBindings(JsonObject rootJson,
                                                                               ParseContext documentContext) {
        List<JsonElement> rawBindings = optionalArray(rootJson, "condition_bindings", documentContext);
        List<OuterConditionBindingSpec> parsedBindings = new ArrayList<>(rawBindings.size());
        Set<String> seenBindingIds = new HashSet<>();

        for (int index = 0; index < rawBindings.size(); index++) {
            ParseContext entryContext = documentContext.withSection("condition_bindings[" + index + "]");
            JsonObject bindingJson = requireObject(rawBindings.get(index), entryContext);
            String bindingId = bindingJson.has("id") ? parseIdentifier(bindingJson, "id", entryContext) : null;
            ParseContext bindingContext = bindingId == null
                    ? entryContext
                    : documentContext.withSection("condition_binding:" + bindingId);

            if (bindingId != null && !seenBindingIds.add(bindingId)) {
                throw bindingContext.fail("Duplicate condition_binding id: " + bindingId);
            }
            requireAllowedKeys(bindingJson, OUTER_BINDING_ALLOWED_KEYS, "condition_binding", bindingContext);

            ResourceLocation conditionType = parseResourceId(bindingJson, "condition_type", bindingContext);
            JsonElement expectedConditionJson = bindingJson.has("matches") ? bindingJson.get("matches").deepCopy() : null;
            Integer matchIndex = bindingJson.has("match_index")
                    ? parseNonNegativeInt(bindingJson.get("match_index"), "match_index", bindingContext)
                    : null;

            boolean hasLiteralPredicate = bindingJson.has("predicate");
            boolean hasCodecPredicate = bindingJson.has("predicate_from_codec");
            if (hasLiteralPredicate == hasCodecPredicate) {
                throw bindingContext.fail("Outer condition binding requires exactly one of predicate or predicate_from_codec");
            }

            PredicateSource predicateSource = hasLiteralPredicate
                    ? new LiteralPredicate(bindingJson.get("predicate").deepCopy())
                    : new CodecPredicate(parseCodecPath(bindingJson, "predicate_from_codec", bindingContext));

            parsedBindings.add(new OuterConditionBindingSpec(bindingId, conditionType, expectedConditionJson,
                    matchIndex, predicateSource));
        }
        return List.copyOf(parsedBindings);
    }

    private static TableSelector parseTableSelector(@Nullable JsonElement rawTables, ParseContext context) {
        if (rawTables == null) {
            return UnrestrictedTables.INSTANCE;
        }
        JsonObject selectorJson = requireObject(rawTables, context);
        if (selectorJson.size() != 1) {
            throw context.fail("Table selector requires exactly one selector field");
        }

        if (selectorJson.has("unrestricted")) {
            if (!requireBoolean(selectorJson.get("unrestricted"), context)) {
                throw context.fail("tables.unrestricted must be true when present");
            }
            return UnrestrictedTables.INSTANCE;
        }
        if (selectorJson.has("prefix")) {
            return new PrefixTable(requiredString(selectorJson, "prefix", context));
        }
        if (selectorJson.has("ids")) {
            List<JsonElement> rawIds = requireArray(selectorJson.get("ids"), context);
            Set<ResourceLocation> tableIds = new LinkedHashSet<>();
            for (JsonElement element : rawIds) {
                tableIds.add(parseResourceId(element, context));
            }
            return new ExplicitTables(tableIds);
        }
        if (selectorJson.has("from_codec_id_list")) {
            return new CodecTableList(parseCodecPath(selectorJson, "from_codec_id_list", context));
        }
        throw context.fail("Unknown table selector field: " + selectorJson.keySet());
    }

    private static StructureSelector parseStructureSelector(JsonObject structureJson, ParseContext context) {
        requireAllowedKeys(structureJson, STRUCTURE_ALLOWED_KEYS, "location_structures", context);

        boolean hasIds = structureJson.has("ids");
        boolean hasCodecPath = structureJson.has("from_codec_id_list");
        if (hasIds == hasCodecPath) {
            throw context.fail("location_structures requires exactly one of ids or from_codec_id_list");
        }

        if (hasIds) {
            if (structureJson.has("when_absent")) {
                throw context.fail("location_structures.when_absent requires from_codec_id_list");
            }
            return new ExplicitStructures(parseStringList(structureJson.get("ids"), context));
        }

        CodecPath codecPath = parseCodecPath(structureJson, "from_codec_id_list", context);
        List<String> fallbackWhenAbsent = structureJson.has("when_absent")
                ? parseStringList(structureJson.get("when_absent"), context)
                : null;
        return new CodecStructureList(codecPath, fallbackWhenAbsent);
    }

    private static List<ContextRequirement> parseContextRequirements(JsonObject containerJson, ParseContext context) {
        JsonObject requirementJson = containerJson;
        if (containerJson.has("context_requirements")) {
            if (CONTEXT_REQUIREMENT_KEYS.stream().anyMatch(containerJson::has)) {
                throw context.fail("Do not mix context_requirements object with top-level requires_* fields");
            }
            requirementJson = requireObject(containerJson.get("context_requirements"), context);
            requireAllowedKeys(requirementJson, CONTEXT_REQUIREMENT_KEYS, "context_requirements", context);
        }

        List<ContextRequirement> requirements = new ArrayList<>();
        if (optionalBoolean(requirementJson, "requires_origin", false, context)) {
            requirements.add(new ContextRequirement.RequiresOrigin());
        }

        String entity = optionalString(requirementJson, "entity_role", context);
        if (optionalBoolean(requirementJson, "requires_entity", entity != null, context)) {
            var role = entity == null ? EntityRole.THIS_ENTITY : parseEnum(EntityRole.class, entity, "entity_role", context);
            requirements.add(new ContextRequirement.RequiresEntity(role));
        } else if (entity != null) {
            throw context.fail("entity_role conflicts with requires_entity: false");
        }

        String rawRole = optionalString(requirementJson, "player_role", context);
        boolean requiresPlayer = optionalBoolean(requirementJson, "requires_player", rawRole != null, context);
        if (requiresPlayer) {
            PlayerRole role = rawRole == null
                    ? PlayerRole.THIS_ENTITY
                    : parseEnum(PlayerRole.class, rawRole, "player_role", context);
            requirements.add(new ContextRequirement.RequiresPlayer(role));
        } else if (rawRole != null) {
            throw context.fail("player_role conflicts with requires_player: false");
        }

        if (optionalBoolean(requirementJson, "requires_block_state", false, context)) {
            requirements.add(new ContextRequirement.RequiresBlockState());
        }
        if (optionalBoolean(requirementJson, "requires_tool", false, context)) {
            requirements.add(new ContextRequirement.RequiresTool());
        }
        return List.copyOf(requirements);
    }

    private static AnnotationSpec parseAnnotations(JsonObject containerJson, ParseContext context) {
        AssumptionSpec assumption = null;
        if (containerJson.has("assumption")) {
            String key = parseIdentifier(containerJson, "assumption", context);
            boolean completesTrigger = optionalBoolean(containerJson, "completes_trigger", false, context);
            EquipmentSpec equipment = containerJson.has("necessary_equipped_item")
                    ? parseEquipment(requireObject(containerJson.get("necessary_equipped_item"), context), context)
                    : null;
            assumption = new AssumptionSpec(key, completesTrigger, equipment);
        } else if (containerJson.has("necessary_equipped_item") || containerJson.has("completes_trigger")) {
            throw context.fail("necessary_equipped_item and completes_trigger require an assumption");
        }

        List<JsonElement> rawNotes = optionalArray(containerJson, "world_conditions", context);
        List<WorldConditionNoteSpec> worldNotes = new ArrayList<>(rawNotes.size());
        for (int index = 0; index < rawNotes.size(); index++) {
            ParseContext noteContext = context.withSection(context.section() + ".world_conditions[" + index + "]");
            JsonObject noteJson = requireObject(rawNotes.get(index), noteContext);
            requireAllowedKeys(noteJson, WORLD_NOTE_ALLOWED_KEYS, "world_conditions entry", noteContext);

            String key = parseIdentifier(noteJson, "key", noteContext);
            boolean controlledAssumption = optionalBoolean(noteJson, "assumption", false, noteContext);
            CodecPath thresholdPath = noteJson.has("threshold_from_codec")
                    ? parseCodecPath(noteJson, "threshold_from_codec", noteContext)
                    : null;
            worldNotes.add(new WorldConditionNoteSpec(key, controlledAssumption, thresholdPath));
        }

        if (assumption == null && worldNotes.isEmpty()) {
            return AnnotationSpec.EMPTY;
        }
        return new AnnotationSpec(assumption, worldNotes);
    }

    private static EquipmentSpec parseEquipment(JsonObject equipmentJson, ParseContext context) {
        requireAllowedKeys(equipmentJson, EQUIPMENT_ALLOWED_KEYS, "necessary_equipped_item", context);
        String provider = requiredString(equipmentJson, "provider", context);
        ResourceLocation itemId = parseResourceId(equipmentJson, "item", context);
        String rawRole = requiredString(equipmentJson, "player", context);
        EquipmentRequirement.Role role = parseEnum(EquipmentRequirement.Role.class, rawRole, "player", context);
        return new EquipmentSpec(provider, itemId, role);
    }

    private static TriggerDeclaration parseTrigger(JsonObject branchJson,
                                                   AnnotationSpec annotations,
                                                   ParseContext context) {
        boolean completesTrigger = annotations.assumption() != null && annotations.assumption().completesTrigger();
        if (!branchJson.has("probability")) {
            if (annotations.assumption() != null && !completesTrigger) {
                return new WorldFactTrigger(null, null, null, false);
            }
            return new ExactTrigger(1.0);
        }

        ParseContext probabilityContext = context.withSection(context.section() + ".probability");
        JsonObject probabilityJson = requireObject(branchJson.get("probability"), probabilityContext);
        requireAllowedKeys(probabilityJson, PROBABILITY_ALLOWED_KEYS, "probability", probabilityContext);

        String mode = requiredString(probabilityJson, "mode", probabilityContext);
        Double literalUpperBound = probabilityJson.has("upper_bound")
                ? parseProbability(probabilityJson.get("upper_bound"), probabilityContext)
                : null;
        CodecPath upperBoundFromCodec = probabilityJson.has("upper_bound_from_codec")
                ? parseCodecPath(probabilityJson, "upper_bound_from_codec", probabilityContext)
                : null;
        CodecPath seedThresholdFromCodec = probabilityJson.has("seed_threshold_from_codec")
                ? parseCodecPath(probabilityJson, "seed_threshold_from_codec", probabilityContext)
                : null;

        if (literalUpperBound != null && upperBoundFromCodec != null) {
            throw probabilityContext.fail("Conflicting probability upper bounds: specify only upper_bound or upper_bound_from_codec");
        }
        if (seedThresholdFromCodec != null && !mode.equals("world_fact")) {
            throw probabilityContext.fail("seed_threshold_from_codec is only supported in world_fact mode");
        }

        return switch (mode) {
            case "exact" -> {
                if (literalUpperBound != null || upperBoundFromCodec != null) {
                    throw probabilityContext.fail("exact probability mode does not accept an upper bound");
                }
                double chance = parseProbability(requireField(probabilityJson, "chance", probabilityContext), probabilityContext);
                yield new ExactTrigger(chance);
            }
            case "upper_bound" -> {
                if (probabilityJson.has("chance")) {
                    throw probabilityContext.fail("upper_bound probability mode does not accept chance");
                }
                if (literalUpperBound == null && upperBoundFromCodec == null) {
                    throw probabilityContext.fail("upper_bound probability mode requires upper_bound or upper_bound_from_codec");
                }
                yield new UpperBoundTrigger(literalUpperBound, upperBoundFromCodec, completesTrigger);
            }
            case "world_fact" -> {
                if (probabilityJson.has("chance")) {
                    throw probabilityContext.fail("world_fact probability mode does not accept chance");
                }
                yield new WorldFactTrigger(literalUpperBound, upperBoundFromCodec, seedThresholdFromCodec, completesTrigger);
            }
            default -> throw probabilityContext.fail("Unknown probability mode: " + mode);
        };
    }

    private static EffectDeclaration parseEffect(JsonObject branchJson, ParseContext context) {
        boolean hasEffect = branchJson.has("effect");
        boolean hasOperation = branchJson.has("operation");
        if (hasEffect == hasOperation) {
            throw context.fail("Branch requires exactly one of effect or operation");
        }

        if (hasEffect && branchJson.get("effect") instanceof JsonObject effectObject) {
            if (branchJson.has(LootDeclaredEffects.OUTPUT_NAMESPACES)) {
                throw context.fail("output_namespaces must be inside the effect object");
            }
            String kind = requiredString(effectObject, "kind", context);
            return new EffectDeclaration(kind, effectObject.deepCopy());
        }

        String fieldName = hasEffect ? "effect" : "operation";
        String kind = requiredString(branchJson, fieldName, context);
        return new EffectDeclaration(kind, branchJson.deepCopy());
    }

    private static void requireAllowedKeys(JsonObject object, Set<String> allowedKeys,
                                           String label, ParseContext context) {
        for (String key : object.keySet()) {
            if (!allowedKeys.contains(key)) {
                throw context.fail("Unsupported field '" + key + "' in " + label);
            }
        }
    }

    private static JsonElement requireField(JsonObject object, String key, ParseContext context) {
        JsonElement value = object.get(key);
        if (value == null) {
            throw context.fail("Missing required field: " + key);
        }
        return value;
    }

    private static JsonObject requireObject(JsonElement element, ParseContext context) {
        try {
            return LootRuleJson.object(element);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static List<JsonElement> requireArray(JsonElement element, ParseContext context) {
        try {
            return LootRuleJson.array(element);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static List<JsonElement> optionalArray(JsonObject object, String key, ParseContext context) {
        if (!object.has(key)) {
            return List.of();
        }
        return requireArray(object.get(key), context);
    }

    private static List<String> parseStringList(JsonElement element, ParseContext context) {
        List<JsonElement> rawEntries = requireArray(element, context);
        List<String> values = new ArrayList<>(rawEntries.size());
        for (JsonElement entry : rawEntries) {
            values.add(requireString(entry, context));
        }
        return List.copyOf(values);
    }

    private static String requireString(JsonElement element, ParseContext context) {
        try {
            return LootRuleJson.string(element);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static String requiredString(JsonObject object, String key, ParseContext context) {
        return requireString(requireField(object, key, context), context);
    }

    private static @Nullable String optionalString(JsonObject object, String key, ParseContext context) {
        return object.has(key) ? requireString(object.get(key), context) : null;
    }

    private static boolean requireBoolean(JsonElement element, ParseContext context) {
        try {
            return LootRuleJson.bool(element);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static boolean optionalBoolean(JsonObject object, String key, boolean fallback, ParseContext context) {
        return object.has(key) ? requireBoolean(object.get(key), context) : fallback;
    }

    private static int parseNonNegativeInt(JsonElement element, String key, ParseContext context) {
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            throw context.fail("Expected a non-negative integer for " + key);
        }
        try {
            int parsed = primitive.getAsBigDecimal().intValueExact();
            if (parsed < 0) {
                throw context.fail(key + " must be >= 0");
            }
            return parsed;
        } catch (ArithmeticException failure) {
            throw context.fail("Expected an integer for " + key, failure);
        }
    }

    private static double parseProbability(JsonElement element, ParseContext context) {
        try {
            return LootRuleJson.probability(element);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static ResourceLocation parseResourceId(JsonObject object, String key, ParseContext context) {
        return parseResourceId(requireField(object, key, context), context);
    }

    private static ResourceLocation parseResourceId(JsonElement element, ParseContext context) {
        try {
            return LootRuleJson.id(element);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static CodecPath parseCodecPath(JsonObject object, String key, ParseContext context) {
        String expression = requiredString(object, key, context);
        try {
            return new CodecPath(expression);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static String parseIdentifier(JsonObject object, String key, ParseContext context) {
        String identifier = requiredString(object, key, context);
        if (!IDENTIFIER_PATTERN.matcher(identifier).matches()) {
            throw context.fail("Invalid identifier for " + key + ": " + identifier);
        }
        return identifier;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> enumType, String rawValue,
                                                   String fieldName, ParseContext context) {
        try {
            return Enum.valueOf(enumType, rawValue.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw context.fail("Unknown " + fieldName + ": " + rawValue, failure);
        }
    }
}
