package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement.EntityRole;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement.PlayerRole;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.platform.loot.LootDeclaredEffects.EffectDeclaration;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AnnotationSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.AssumptionSpec;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.BranchOrdering;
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
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 加载时将实例声明及字面量谓词解析为当前资源代的类型化规则。 */
record LootRuleParser(AnalysisContext analysis) {
    private static final int MAX_CANDIDATES = 256;
    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");

    private static final Set<String> STANDALONE_ALLOWED_KEYS = Set.of(
            "schema_version", "mode", "priority",
            "target_modifier", "target_modifier_type",
            "mod_version", "mod_version_range",
            "tables", "branch_model", "no_op_mass",
            "context_requirements",
            "branches", "candidates"
    );

    private static final Set<String> OVERLAY_ALLOWED_KEYS = Set.of(
            "schema_version", "mode", "priority",
            "target_modifier", "target_modifier_type",
            "mod_version", "mod_version_range",
            "condition_bindings", "candidates",
            "assumption", "necessary_equipped_item", "world_conditions"
    );

    private static final Set<String> CONTEXT_REQUIREMENT_KEYS = Set.of(
            "requires_origin", "requires_entity", "entity_role", "requires_player", "player_role", "requires_block_state", "requires_tool"
    );

    private static final Set<String> BRANCH_ALLOWED_KEYS = Set.of(
            "id", "tables", "conditions", "location_structures",
            "context_requirements",
            "assumption", "necessary_equipped_item", "completes_trigger", "world_conditions",
            "probability", "counts_for_completion",
            "effect"
    );

    private static final Set<String> CANDIDATE_ALLOWED_KEYS = Set.of(
            "id", "tables", "conditions", "items", "counts_for_completion",
            "assumption", "necessary_equipped_item", "world_conditions"
    );

    private static final Set<String> OUTER_BINDING_ALLOWED_KEYS = Set.of(
            "id", "condition_type", "matches", "match_index", "predicate", "predicate_from_codec"
    );

    private static final Set<String> PROBABILITY_ALLOWED_KEYS = Set.of(
            "mode", "chance", "upper_bound", "upper_bound_from_codec"
    );

    private static final Set<String> EQUIPMENT_ALLOWED_KEYS = Set.of("provider", "item", "player");
    private static final Set<String> WORLD_NOTE_ALLOWED_KEYS = Set.of("key", "assumption", "threshold_from_codec");
    private static final Set<String> STRUCTURE_ALLOWED_KEYS = Set.of("ids", "from_codec_id_list", "when_absent");

    LootRuleDocument parse(ResourceLocation sourceFile, JsonObject rootJson) {
        ParseContext fileContext = new ParseContext(sourceFile, null, null);
        ResourceLocation targetModifier = parseResourceId(rootJson, "target_modifier", fileContext);
        ParseContext documentContext = fileContext.withModifier(targetModifier);

        ResourceLocation targetModifierType = rootJson.has("target_modifier_type")
                ? parseResourceId(rootJson, "target_modifier_type", documentContext)
                : null;
        String modVersionRange = optionalString(rootJson, "mod_version_range", documentContext);
        String exactModVersion = optionalString(rootJson, "mod_version", documentContext);
        String mode = requiredString(rootJson, "mode", documentContext);
        if (modVersionRange != null && exactModVersion != null) {
            throw documentContext.fail("Choose mod_version or mod_version_range");
        }

        return switch (mode) {
            case "standalone" -> parseStandalone(rootJson, sourceFile, targetModifier, targetModifierType,
                    modVersionRange, exactModVersion, documentContext);
            case "overlay" -> parseOverlay(rootJson, sourceFile, targetModifier, targetModifierType,
                    modVersionRange, exactModVersion, documentContext);
            default -> throw documentContext.fail("Unknown declaration mode: " + mode);
        };
    }

    private StandaloneDocument parseStandalone(JsonObject rootJson,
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
            throw documentContext.fail("Grouped candidates require a sequential branch_model");
        }

        return new StandaloneDocument(sourceFile, RuleDataPacks.MODIFIER_SCHEMA, targetModifier, targetModifierType,
                modVersionRange, exactModVersion, tables, sharedRequirements, branchOrdering, noOpMass,
                branches, candidates);
    }

    private OverlayDocument parseOverlay(JsonObject rootJson,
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

        return new OverlayDocument(sourceFile, RuleDataPacks.MODIFIER_SCHEMA, targetModifier, targetModifierType,
                modVersionRange, exactModVersion, conditionBindings, annotations, candidates);
    }

    private static BranchOrdering parseBranchOrdering(JsonObject rootJson, ParseContext context) {
        if (!rootJson.has("branch_model")) {
            return BranchOrdering.SEQUENTIAL;
        }
        String rawModel = requiredString(rootJson, "branch_model", context);
        return switch (rawModel) {
            case "sequential" -> BranchOrdering.SEQUENTIAL;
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

    private List<BranchSpec> parseBranches(JsonObject rootJson, ParseContext documentContext) {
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
            var predicates = parsePredicates(branchJson, branchContext);
            StructureSelector locationStructures = branchJson.has("location_structures")
                    ? parseStructureSelector(requireObject(branchJson.get("location_structures"), branchContext), branchContext)
                    : null;
            AnnotationSpec annotations = parseAnnotations(branchJson, branchContext);
            TriggerDeclaration trigger = parseTrigger(branchJson, annotations, branchContext);
            EffectDeclaration effect = LootDeclaredEffects.parse(branchJson, analysis.ops(), branchContext);
            boolean countsForCompletion = optionalBoolean(branchJson, "counts_for_completion", true, branchContext);

            parsedBranches.add(new BranchSpec(branchId, tables, requirements, predicates,
                    locationStructures, annotations, trigger, effect, countsForCompletion));
        }
        return List.copyOf(parsedBranches);
    }

    private List<CandidateGroupSpec> parseCandidates(JsonObject rootJson, ParseContext documentContext) {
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
            var predicates = parsePredicates(candidateJson, groupContext);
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

            parsedGroups.add(new CandidateGroupSpec(groupId, tables, predicates, resolveCandidateItemIds(itemEntries, groupContext),
                    annotations, countsForCompletion));
        }
        return List.copyOf(parsedGroups);
    }

    private List<OuterConditionBindingSpec> parseOuterConditionBindings(JsonObject rootJson,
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
            LootItemCondition expected = bindingJson.has("matches")
                    ? parsePredicate(bindingJson.get("matches"), bindingContext.withSection(bindingContext.section() + ".matches"))
                    : null;
            if (expected != null && !conditionType.equals(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(expected.getType()))) {
                throw bindingContext.fail("matches must describe condition_type " + conditionType);
            }
            Integer matchIndex = bindingJson.has("match_index")
                    ? parseMatchIndex(bindingJson.get("match_index"), bindingContext)
                    : null;

            boolean hasLiteralPredicate = bindingJson.has("predicate");
            boolean hasCodecPredicate = bindingJson.has("predicate_from_codec");
            if (hasLiteralPredicate == hasCodecPredicate) {
                throw bindingContext.fail("Outer condition binding requires exactly one of predicate or predicate_from_codec");
            }

            PredicateSource predicateSource = hasLiteralPredicate
                    ? new LiteralPredicate(parsePredicate(bindingJson.get("predicate"), bindingContext))
                    : new CodecPredicate(parseCodecPath(bindingJson, "predicate_from_codec", bindingContext));

            parsedBindings.add(new OuterConditionBindingSpec(bindingId, conditionType, expected,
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
            try {
                return new PrefixTable(TableScope.Prefix.parse(requiredString(selectorJson, "prefix", context)));
            } catch (IllegalArgumentException failure) {
                throw context.fail(failure.getMessage(), failure);
            }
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

    private StructureSelector parseStructureSelector(JsonObject structureJson, ParseContext context) {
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
            return new ExplicitStructures(structures(parseStringList(structureJson.get("ids"), context), context));
        }

        CodecPath codecPath = parseCodecPath(structureJson, "from_codec_id_list", context);
        var fallbackWhenAbsent = structureJson.has("when_absent")
                ? structures(parseStringList(structureJson.get("when_absent"), context), context)
                : null;
        return new CodecStructureList(codecPath, fallbackWhenAbsent);
    }

    @SuppressWarnings("resource") // 注册表借用当前服务端资源代。
    LootItemCondition structures(List<String> rawEntries, ParseContext branchContext) {
        var structureRegistry = analysis.server().registryAccess().registryOrThrow(Registries.STRUCTURE);
        Set<Holder<Structure>> structures = new LinkedHashSet<>();

        for (String rawEntry : rawEntries) {
            if (rawEntry.startsWith("#")) {
                ResourceLocation tagId = LootRuleJson.tagId(rawEntry, branchContext);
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

    private static List<ResourceLocation> resolveCandidateItemIds(List<String> rawEntries, ParseContext groupContext) {
        Set<ResourceLocation> itemIds = new LinkedHashSet<>();

        for (String rawEntry : rawEntries) {
            if (rawEntry.startsWith("#")) {
                ResourceLocation tagId = LootRuleJson.tagId(rawEntry, groupContext);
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
                try {
                    var item = LootRuleJson.item(new JsonPrimitive(rawEntry));
                    itemIds.add(BuiltInRegistries.ITEM.getKey(item));
                } catch (IllegalArgumentException failure) {
                    throw groupContext.fail(failure.getMessage(), failure);
                }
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

    private static List<ContextRequirement> parseContextRequirements(JsonObject containerJson, ParseContext context) {
        if (!containerJson.has("context_requirements")) {
            return List.of();
        }
        var requirementJson = requireObject(containerJson.get("context_requirements"), context);
        requireAllowedKeys(requirementJson, CONTEXT_REQUIREMENT_KEYS, "context_requirements", context);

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
            EquipmentRequirement equipment = containerJson.has("necessary_equipped_item")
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

    private static EquipmentRequirement parseEquipment(JsonObject equipmentJson, ParseContext context) {
        requireAllowedKeys(equipmentJson, EQUIPMENT_ALLOWED_KEYS, "necessary_equipped_item", context);
        String provider = requiredString(equipmentJson, "provider", context);
        var item = requireField(equipmentJson, "item", context);
        String rawRole = requiredString(equipmentJson, "player", context);
        EquipmentRequirement.Role role = parseEnum(EquipmentRequirement.Role.class, rawRole, "player", context);
        try {
            var itemId = BuiltInRegistries.ITEM.getKey(LootRuleJson.item(item));
            return new EquipmentRequirement(provider, itemId, role);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static TriggerDeclaration parseTrigger(JsonObject branchJson,
                                                   AnnotationSpec annotations,
                                                   ParseContext context) {
        boolean completesTrigger = annotations.assumption() != null && annotations.assumption().completesTrigger();
        if (!branchJson.has("probability")) {
            if (annotations.assumption() != null && !completesTrigger) {
                return new WorldFactTrigger(null, null, false);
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
        if (literalUpperBound != null && upperBoundFromCodec != null) {
            throw probabilityContext.fail("Conflicting probability upper bounds: specify only upper_bound or upper_bound_from_codec");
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
                yield new WorldFactTrigger(literalUpperBound, upperBoundFromCodec, completesTrigger);
            }
            default -> throw probabilityContext.fail("Unknown probability mode: " + mode);
        };
    }

    private List<LootItemCondition> parsePredicates(JsonObject owner, ParseContext context) {
        var entries = optionalArray(owner, "conditions", context);
        var predicates = new ArrayList<LootItemCondition>();
        for (int index = 0; index < entries.size(); index++) {
            var location = context.withSection(context.section() + ".conditions[" + index + "]");
            predicates.add(parsePredicate(entries.get(index), location));
        }
        return List.copyOf(predicates);
    }

    private LootItemCondition parsePredicate(JsonElement predicate, ParseContext context) {
        try {
            return LootRuleJson.predicate(predicate, analysis.ops());
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
        }
    }

    private static void requireAllowedKeys(JsonObject object, Set<String> allowedKeys,
                                           String label, ParseContext context) {
        try {
            LootRuleJson.fields(object, allowedKeys, label);
        } catch (IllegalArgumentException failure) {
            throw context.fail(failure.getMessage(), failure);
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

    private static int parseMatchIndex(JsonElement element, ParseContext context) {
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            throw context.fail("Expected a non-negative integer for match_index");
        }
        try {
            int parsed = primitive.getAsBigDecimal().intValueExact();
            if (parsed < 0) {
                throw context.fail("match_index must be >= 0");
            }
            return parsed;
        } catch (ArithmeticException failure) {
            throw context.fail("Expected an integer for match_index", failure);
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
