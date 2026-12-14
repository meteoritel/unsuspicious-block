package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootPredicateReferences;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryKind;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.FunctionSequence;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.PoolShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;
import org.jetbrains.annotations.Nullable;

/** 将单张表编译为带权重、条件及函数链的物品路径与具名引用。 */
public final class LootTableCompiler {
    private static final ResourceLocation PREDICATE_REFERENCE = ResourceLocation.withDefaultNamespace("reference");

    private static final String CONDITION_KEY = "screen.unsuspiciousblock.archaeology_journal.condition.";
    private static final LootConditionInfo ALWAYS = conjunction(List.of());
    private static final LootConditionInfo NEVER = controlFlow(ConditionTree.Kind.ANY, ConditionTree.ANY,
            Component.translatable(CONDITION_KEY + "any_of"), List.of());

    private final DynamicOps<JsonElement> lootOps;
    private final LootTableSourceSnapshot sources;
    private final LootConditionDescriptions conditionDescriptions;
    private final LootRuleSet rules;
    private final Map<ResourceLocation, Compilation> compiledById = new HashMap<>();
    private final Map<LootItemFunction, JsonElement> encodedFunctions = new IdentityHashMap<>();

    private sealed interface Compilation permits Product, Failure {}
    private record Product(CompiledLootTable table) implements Compilation {}
    private record Failure(RuntimeException cause) implements Compilation {}

    /** 成功的静态产物及本次范围内的单表编译失败。 */
    public record Batch(Map<ResourceLocation, CompiledLootTable> tables, Map<ResourceLocation, RuntimeException> failures) {
        public Batch {
            tables = Map.copyOf(tables);
            failures = Map.copyOf(failures);
        }
    }

    /** 同一资源代的静态目录与概率分析共享冻结的条件结果。 */
    public LootTableCompiler(HolderLookup.Provider registries, LootTableSourceSnapshot sources,
                             LootConditionDescriptions conditionDescriptions, LootRuleSet rules) {
        this.lootOps = RegistryOps.create(JsonOps.INSTANCE, registries);
        this.sources = sources;
        this.conditionDescriptions = conditionDescriptions;
        this.rules = rules;
    }

    /**
     * 编译引用图选出的生效表。单表语义分析失败时记录并跳过该表。
     */
    public Batch compile(Set<ResourceLocation> tableIds) {
        Map<ResourceLocation, CompiledLootTable> compiled = new LinkedHashMap<>();
        Map<ResourceLocation, RuntimeException> failures = new LinkedHashMap<>();
        for (ResourceLocation tableId : tableIds) {
            switch (this.compiledById.computeIfAbsent(tableId, this::compileSource)) {
                case Product(var table) -> compiled.put(tableId, table);
                case Failure(var cause) -> failures.put(tableId, cause);
            }
        }
        return new Batch(compiled, failures);
    }

    private Compilation compileSource(ResourceLocation tableId) {
        try {
            return new Product(compileTable(tableId));
        } catch (RuntimeException exception) {
            Constants.LOG.warn(Constants.LOG_TAG + "Skipping loot table {} after compilation failed", tableId, exception);
            return new Failure(exception);
        }
    }

    private CompiledLootTable compileTable(ResourceLocation tableId) {
        JsonElement element = this.sources.effectiveJson(tableId);
        MetadataScan metadata = new MetadataScan();
        collectMetadata(element, metadata, sources.predicateReferences());
        CompileState state = new CompileState(tableId);
        state.referencedEnchantments.addAll(metadata.enchantments);
        walkTable(this.sources.shape(tableId), state, "");
        if (!metadata.unknownConditions.isEmpty()) {
            metadata.unknownConditions.removeIf(type -> conditionDescriptions.contains(type)
                    || state.resolvedConditions.contains(type));
        }
        return new CompiledLootTable(tableId, declaredType(element), state.events,
                state.referencedEnchantments, metadata.tools, metadata.hasMatchTool, state.opaqueEntries,
                metadata.unknownConditions);
    }

    private static void collectResolvedFromList(List<LootConditionInfo> conditions, Set<ResourceLocation> out) {
        for (LootConditionInfo condition : conditions) {
            ConditionTree.walkLogic(condition, node -> {
                if (!LootConditionHandlers.FIDELITY_UNREADABLE.equals(
                        node.metadata().get(LootConditionHandlers.FIDELITY_METADATA_KEY))) {
                    out.add(node.conditionType());
                }
            });
        }
    }

    /** 旁路扫描覆盖全部 JSON 子树，与持有继承条件/函数链的语义 walkNode 分开。 */
    private static final class MetadataScan {
        private final Set<ResourceLocation> enchantments = new LinkedHashSet<>();
        private final Map<ResourceLocation, String> tools = new LinkedHashMap<>();
        private final Set<ResourceLocation> unknownConditions = new LinkedHashSet<>();
        private boolean hasMatchTool;
    }

    private void collectMetadata(JsonElement element, MetadataScan metadata, LootPredicateReferences predicates) {
        if (element == null || element.isJsonNull()) return;
        if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(child -> collectMetadata(child, metadata, predicates));
            return;
        }
        if (!element.isJsonObject()) return;
        JsonObject object = element.getAsJsonObject();
        ResourceLocation condition = typeId(object.get("condition"));
        if (PREDICATE_REFERENCE.equals(condition)) {
            var id = typeId(object.get("name"));
            if (id != null) {
                predicates.visit(id, target -> LootItemCondition.DIRECT_CODEC.encodeStart(lootOps, target).result()
                        .ifPresent(encoded -> collectMetadata(encoded, metadata, predicates)));
            }
        }
        if (condition != null && LootConditionHandlers.descriptor(condition) == null) {
            metadata.unknownConditions.add(condition);
        }
        ResourceLocation enchantment = typeId(object.get("enchantment"));
        if (enchantment != null) metadata.enchantments.add(enchantment);
        if (isMatchTool(object)) {
            metadata.hasMatchTool = true;
            JsonElement predicate = object.get("predicate");
            if (predicate != null && !predicate.isJsonNull()) {
                collectPredicateItems(predicate, predicate.toString(), metadata.tools);
            }
        }
        object.entrySet().forEach(entry -> collectMetadata(entry.getValue(), metadata, predicates));
    }

    private static ResourceLocation typeId(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? ResourceLocation.tryParse(value.getAsString()) : null;
    }

    // 条件实体的类型字段在条件数组里叫 "condition"，在独立条件对象里也可能是 "type"
    private static boolean isMatchTool(JsonObject object) {
        for (String key : List.of("condition", "type")) {
            JsonElement value = object.get(key);
            if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                    && "match_tool".equals(LootParseUtil.normalizeType(value.getAsString()))) {
                return true;
            }
        }
        return false;
    }

    private static void collectPredicateItems(JsonElement predicate, String rawText,
                                              Map<ResourceLocation, String> output) {
        if (predicate == null || !predicate.isJsonObject()) {
            return;
        }
        JsonObject object = predicate.getAsJsonObject();
        collectItemSlot(object.get("items"), rawText, output);
        JsonElement nested = object.get("predicates");
        if (nested != null && nested.isJsonArray()) {
            for (JsonElement child : nested.getAsJsonArray()) {
                collectPredicateItems(child, rawText, output);
            }
        }
    }

    private static void collectItemSlot(JsonElement items, String rawText,
                                        Map<ResourceLocation, String> output) {
        if (items == null || items.isJsonNull()) {
            return;
        }
        if (items.isJsonArray()) {
            for (JsonElement child : items.getAsJsonArray()) {
                collectItemSlot(child, rawText, output);
            }
            return;
        }
        if (!items.isJsonPrimitive() || !items.getAsJsonPrimitive().isString()) {
            return;
        }
        String value = items.getAsString();
        if (value.startsWith("#")) {
            ResourceLocation tagId = ResourceLocation.tryParse(value.substring(1));
            if (tagId == null) {
                return;
            }
            // 决策 45：只取标签首个成员；下拉不是全集，因此 ToolOption 必须同时携带谓词原文
            for (Holder<Item> holder : BuiltInRegistries.ITEM.getTagOrEmpty(
                    TagKey.create(Registries.ITEM, tagId))) {
                Item item = holder.value();
                if (item == Items.AIR) {
                    continue;
                }
                output.putIfAbsent(BuiltInRegistries.ITEM.getKey(item), rawText);
                break;
            }
            return;
        }
        ResourceLocation itemId = ResourceLocation.tryParse(value);
        if (itemId == null || BuiltInRegistries.ITEM.get(itemId) == Items.AIR) {
            return;
        }
        output.putIfAbsent(itemId, rawText);
    }

    // 读取表顶层声明的 type；缺失或非法时为空串
    private static String declaredType(JsonElement element) {
        if (!element.isJsonObject()) {
            return "";
        }
        JsonObject object = element.getAsJsonObject();
        if (object.has("type") && object.get("type").isJsonPrimitive()) {
            return object.get("type").getAsString();
        }
        return "";
    }

    // ==================== 编译遍历 ====================

    /** 遍历当前表时临时持有的继承上下文，各池处理后恢复。 */
    private static final class CompileState {
        final ResourceLocation tableId;
        final List<CompiledLootTable.Event> events = new ArrayList<>();
        /** 本表 JSON 引用到的附魔（id 去重、保持出现顺序）。 */
        final Set<ResourceLocation> referencedEnchantments = new LinkedHashSet<>();
        /** 编译过程中实际被描述器或 SPI 成功解析的条件类型（含短路裁剪掉的分支）。 */
        final Set<ResourceLocation> resolvedConditions = new LinkedHashSet<>();
        List<LootConditionInfo> inheritedConditions = List.of();
        List<JsonElement> inheritedFunctions = List.of();
        boolean luckAffected;
        boolean opaqueEntries;
        List<LuckSpec> inheritedLuckSpecs = List.of();
        /** 当前池的 {@code rolls} 常量；{@code null} 表示动态（"未知"而不是零）。 */
        Double poolRolls = null;
        /** 当前池的 {@code bonus_rolls} 常量；{@code null} 表示动态。 */
        Double poolBonusRolls = null;

        CompileState(ResourceLocation tableId) {
            this.tableId = tableId;
        }
    }

    private void walkTable(TableShape shape, CompileState state, String position) {
        if (shape.table().getClass() != LootTable.class) state.opaqueEntries = true;
        List<JsonElement> previousFunctions = state.inheritedFunctions;
        try {
            state.inheritedFunctions = prependFunctions(encodeFunctions(shape.sequence().ordinaryFunctions(0)), previousFunctions);
            recordReplacements(shape.sequence(), state, List.of(), previousFunctions);
            for (int index = 0; index < shape.pools().size(); index++) {
                walkPool(shape.pools().get(index), state, position + "/pools/" + index);
            }
        } finally {
            state.inheritedFunctions = previousFunctions;
        }
    }

    private void walkPool(PoolShape shape, CompileState state, String position) {
        LootPool pool = shape.pool();
        if (pool.getClass() != LootPool.class) state.opaqueEntries = true;
        List<LootConditionInfo> previousConditions = state.inheritedConditions;
        List<JsonElement> previousFunctions = state.inheritedFunctions;
        boolean previousLuckAffected = state.luckAffected;
        Double previousRolls = state.poolRolls;
        Double previousBonusRolls = state.poolBonusRolls;
        try {
            state.luckAffected = previousLuckAffected || mayBeNonZero(pool.bonusRolls) || hasQuality(shape.entries());
            state.poolRolls = knownNumber(pool.rolls);
            state.poolBonusRolls = knownNumber(pool.bonusRolls);
            state.inheritedConditions = LootParseUtil.appendConditions(previousConditions,
                    conditions(pool.conditions, state.tableId + position + "/conditions", state));
            state.inheritedFunctions = prependFunctions(encodeFunctions(shape.sequence().ordinaryFunctions(0)), previousFunctions);
            int firstEntry = state.events.size();
            for (EntryShape entry : shape.entries()) {
                walkEntry(entry, state);
            }
            if (state.events.size() > firstEntry || pool.getClass() != LootPool.class || state.opaqueEntries) {
                recordReplacements(shape.sequence(), state, List.of(), previousFunctions);
            }
        } finally {
            state.inheritedConditions = previousConditions;
            state.inheritedFunctions = previousFunctions;
            state.luckAffected = previousLuckAffected;
            state.poolRolls = previousRolls;
            state.poolBonusRolls = previousBonusRolls;
        }
    }

    // 一张候选票的有效权重会影响同池其他候选，内联表则使用独立的池。
    private void recordReplacements(FunctionSequence sequence, CompileState state, List<LootConditionInfo> conditions,
                                    List<JsonElement> inherited) {
        for (var replacement : sequence.replacements().entrySet()) {
            var call = replacement.getValue().call();
            var gate = conditions(replacement.getValue().conditions(), state.tableId + call.position() + "/conditions", state);
            if (allOf(gate) == NEVER) continue;
            var tail = encodeFunctions(sequence.ordinaryFunctions(replacement.getKey() + 1));
            var context = new CompiledLootTable.EventContext(LootParseUtil.appendConditions(conditions, gate), tail,
                    state.inheritedConditions, inherited, state.luckAffected,
                    state.inheritedLuckSpecs, new LuckSpec(1, 0, state.poolRolls, state.poolBonusRolls));
            state.events.add(new CompiledLootTable.ReferenceSite(call, context));
        }
    }

    private static boolean hasQuality(List<EntryShape> entries) {
        for (EntryShape shape : entries) {
            if (shape.entry() instanceof LootPoolSingletonContainer leaf && leaf.quality != 0
                    || hasQuality(shape.children())) return true;
        }
        return false;
    }

    private static boolean mayBeNonZero(NumberProvider value) {
        return switch (value) {
            case ConstantValue(float amount) -> amount != 0;
            case UniformGenerator(var min, var max) -> mayBeNonZero(min) || mayBeNonZero(max);
            default -> true;
        };
    }

    private static @Nullable Double knownNumber(NumberProvider value) {
        return switch (value) {
            case ConstantValue(float amount) -> (double) amount;
            case UniformGenerator(var min, var max) -> {
                Double low = knownNumber(min);
                yield low != null && low.equals(knownNumber(max)) ? low : null;
            }
            default -> null;
        };
    }

    private List<LootConditionInfo> conditions(List<LootItemCondition> conditions, String position, CompileState state) {
        List<LootConditionInfo> analyzed = LootConditionHandlers.analyzeAll(
                conditions, this.lootOps, this.conditionDescriptions, position, sources.predicateReferences(), rules::resolvedCondition);
        collectResolvedFromList(analyzed, state.resolvedConditions);
        return analyzed;
    }

    // 组合短路使用展开结果。有效权重只决定池能否选中已发出的候选。
    private LootConditionInfo walkEntry(EntryShape shape, CompileState state) {
        List<LootConditionInfo> conditions = conditions(shape.entry().conditions,
                state.tableId + shape.position() + "/conditions", state);
        LootConditionInfo canRun = allOf(conditions);
        if (canRun == NEVER) return NEVER;
        recordReplacements(shape.sequence(), state, conditions, state.inheritedFunctions);
        switch (shape.kind()) {
            case ITEM -> {
                Item item = ((LootItem) shape.entry()).item.value();
                if (item != Items.AIR && mayBeSelected(shape)) {
                    state.events.add(new CompiledLootTable.ItemPath(BuiltInRegistries.ITEM.getKey(item),
                            eventContext(shape, state, conditions)));
                }
            }
            case TAG_MEMBERS, TAG_CONTENTS -> {
                if (mayBeSelected(shape)) {
                    state.events.add(new CompiledLootTable.TagPath(shape.tag(), eventContext(shape, state, conditions)));
                }
            }
            case NAMED_TABLE -> {
                if (mayBeSelected(shape)) {
                    state.events.add(new CompiledLootTable.ReferenceSite(shape.call(),
                            eventContext(shape, state, conditions)));
                }
            }
            case INLINE_TABLE -> {
                if (mayBeSelected(shape)) recordInlineTable(shape, state, conditions);
            }
            case EMPTY -> { }
            case DYNAMIC -> state.opaqueEntries = true;
            case GROUP, ALTERNATIVES, SEQUENCE -> {
                return and(canRun, walkChildren(shape, state, conditions, shape.expansion()));
            }
            case OPAQUE, DEPTH_LIMIT -> {
                if (shape.kind() == EntryKind.OPAQUE) {
                    state.opaqueEntries = true;
                    for (var candidate : shape.candidates()) {
                        var context = new CompiledLootTable.EventContext(conditions, List.of(), state.inheritedConditions,
                                state.inheritedFunctions, state.luckAffected, state.inheritedLuckSpecs, LuckSpec.DEFAULT);
                        state.events.add(new CompiledLootTable.OpenCandidate(candidate, context));
                    }
                }
                walkChildren(shape, state, conditions, LootExpansion.GROUP);
                ResourceLocation type = BuiltInRegistries.LOOT_POOL_ENTRY_TYPE.getKey(shape.entry().getType());
                ResourceLocation conditionId = type != null ? type
                        : ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unreadable_entry");
                var unknown = new LootConditionInfo(conditionId,
                        Component.translatable(CONDITION_KEY + "unreadable_entry", conditionId.toString()), null)
                        .withIdentity(ConditionIdentity.controlFlow(state.tableId + shape.position()));
                return and(canRun, LootConditionHandlers.unreadable(unknown));
            }
        }
        return canRun;
    }

    private LootConditionInfo walkChildren(EntryShape shape, CompileState state,
            List<LootConditionInfo> conditions, LootExpansion mode) {
        List<LootConditionInfo> outer = state.inheritedConditions;
        List<LootConditionInfo> inherited = LootParseUtil.appendConditions(outer, conditions);
        LootConditionInfo next = ALWAYS;
        try {
            for (EntryShape child : shape.children()) {
                if (next == NEVER) break;
                state.inheritedConditions = next == ALWAYS ? inherited
                        : LootParseUtil.appendConditions(inherited, List.of(next));
                LootConditionInfo succeeded = walkEntry(child, state);
                next = switch (mode) {
                    case ALTERNATIVES -> and(next, negate(succeeded));
                    case SEQUENCE -> and(next, succeeded);
                    case GROUP -> next;
                    default -> throw new IllegalStateException("Expected a composite entry");
                };
            }
        } finally {
            state.inheritedConditions = outer;
        }
        return mode == LootExpansion.ALTERNATIVES ? negate(next) : next;
    }

    private static LootConditionInfo allOf(List<LootConditionInfo> conditions) {
        LootConditionInfo gate = switch (conditions.size()) {
            case 0 -> ALWAYS;
            case 1 -> conditions.getFirst();
            default -> conjunction(conditions);
        };
        if (gate == ALWAYS) return ALWAYS;
        return switch (ConditionTree.fold(gate, false, LootTableCompiler::constantChance)) {
            case TRUE -> ALWAYS;
            case FALSE -> NEVER;
            case UNKNOWN -> gate;
        };
    }

    private static ConditionTree.Truth constantChance(LootConditionInfo condition, boolean negated) {
        if (!(condition.semantics() instanceof ConditionSemantics.Chance(float probability))
                || !Float.isFinite(probability) || (probability > 0 && probability < 1)) {
            return ConditionTree.Truth.UNKNOWN;
        }
        return ConditionTree.Truth.of((probability >= 1) != negated);
    }

    private static LootConditionInfo conjunction(List<LootConditionInfo> terms) {
        return controlFlow(ConditionTree.Kind.ALL, ConditionTree.ALL,
                Component.translatable(CONDITION_KEY + "all_of"), terms);
    }

    private static LootConditionInfo and(LootConditionInfo first, LootConditionInfo second) {
        if (first == NEVER || second == NEVER) {
            return NEVER;
        }
        if (first == ALWAYS) {
            return second;
        }
        return second == ALWAYS ? first : conjunction(List.of(first, second));
    }

    private static LootConditionInfo negate(LootConditionInfo term) {
        if (term == ALWAYS || term == NEVER) {
            return term == ALWAYS ? NEVER : ALWAYS;
        }
        if (term.kind() == ConditionTree.Kind.NOT) {
            return term.logicChildren().getFirst();
        }
        return controlFlow(ConditionTree.Kind.NOT, ConditionTree.NOT,
                Component.translatable(CONDITION_KEY + "inverted", term.description()), List.of(term));
    }

    private static LootConditionInfo controlFlow(ConditionTree.Kind kind, ResourceLocation type,
                                                  Component text, List<LootConditionInfo> terms) {
        var identity = ConditionIdentity.controlFlow(kind.name() + terms.stream()
                .map(LootConditionInfo::identity).toList());
        return LootConditionInfo.branch(kind, type, text, terms).withIdentity(identity);
    }

    private static boolean mayBeSelected(EntryShape shape) {
        var leaf = (LootPoolSingletonContainer) shape.entry();
        return leaf.weight > 0 || leaf.quality != 0;
    }

    private CompiledLootTable.EventContext eventContext(EntryShape shape, CompileState state,
                                                        List<LootConditionInfo> conditions) {
        return new CompiledLootTable.EventContext(conditions, encodeFunctions(shape.sequence().ordinaryFunctions(0)), state.inheritedConditions,
                state.inheritedFunctions, state.luckAffected, state.inheritedLuckSpecs, luckSpec(shape, state));
    }

    private void recordInlineTable(EntryShape shape, CompileState state, List<LootConditionInfo> conditions) {
        TableShape inline = shape.inline();
        assert inline != null;
        List<LootConditionInfo> outerConditions = state.inheritedConditions;
        List<JsonElement> outerFunctions = state.inheritedFunctions;
        List<LuckSpec> outerLuck = state.inheritedLuckSpecs;
        try {
            state.inheritedConditions = LootParseUtil.appendConditions(outerConditions, conditions);
            state.inheritedFunctions = prependFunctions(encodeFunctions(shape.sequence().ordinaryFunctions(0)), outerFunctions);
            List<LuckSpec> luck = new ArrayList<>(outerLuck);
            luck.add(luckSpec(shape, state));
            state.inheritedLuckSpecs = List.copyOf(luck);
            walkTable(inline, state, shape.position() + "/value");
        } finally {
            state.inheritedConditions = outerConditions;
            state.inheritedFunctions = outerFunctions;
            state.inheritedLuckSpecs = outerLuck;
        }
    }

    private static LuckSpec luckSpec(EntryShape shape, CompileState state) {
        var leaf = (LootPoolSingletonContainer) shape.entry();
        return new LuckSpec(leaf.weight, leaf.quality, state.poolRolls, state.poolBonusRolls);
    }

    private List<JsonElement> encodeFunctions(List<LootItemFunction> functions) {
        return functions.stream().map(function -> this.encodedFunctions.computeIfAbsent(function,
                key -> LootItemFunctions.ROOT_CODEC.encodeStart(this.lootOps, key).result().orElse(JsonNull.INSTANCE)))
                .toList();
    }

    private static List<JsonElement> prependFunctions(List<JsonElement> local, List<JsonElement> inherited) {
        if (local.isEmpty()) return inherited;
        List<JsonElement> functions = new ArrayList<>(local.size() + inherited.size());
        functions.addAll(local);
        functions.addAll(inherited);
        return List.copyOf(functions);
    }
}
