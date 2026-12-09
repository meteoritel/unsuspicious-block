package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ItemScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan.FreshContext;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.MergeMode;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.OpaqueMutationKind;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

final class LootDeclaredEffects {
    static final String OUTPUT_NAMESPACES = "output_namespaces";
    private static final List<String> ITEM_SOURCES = List.of("stack_from_codec", "items_from_codec", "from_codec_item_list", "items");
    private static final TableScope ARCHAEOLOGY_TABLES = new TableScope.PrefixTables(Set.of(TableScope.Prefix.parse("archaeology/")));
    private final DynamicOps<JsonElement> ops;
    private final Supplier<JsonObject> codec;

    LootDeclaredEffects(DynamicOps<JsonElement> ops, Supplier<JsonObject> codec) {
        this.ops = ops;
        this.codec = codec;
    }

    /** 绑定效果并按表域拆分复合效果（如 {@code replace_archaeology}），自动过滤空表域项。 */
    List<ScopedEffect> bindScoped(String kind, JsonObject payload, TableScope branchScope,
                                  Set<ResourceLocation> registeredTables) {
        if (branchScope.isEmpty()) {
            return List.of();
        }
        if (!kind.equals("replace_archaeology")) {
            return List.of(new ScopedEffect(branchScope, bind(kind, payload)));
        }

        List<ScopedEffect> splitEffects = new ArrayList<>(2);
        TableScope archaeologyScope = branchScope.intersect(ARCHAEOLOGY_TABLES);
        if (!archaeologyScope.isEmpty()) {
            splitEffects.add(new ScopedEffect(archaeologyScope, bind("replace_all", payload)));
        }

        // 在当前资源代注册表上求考古前缀的补集，普通宿主表保留追加语义。
        Set<ResourceLocation> nonArchaeologyTables = registeredTables.stream()
                .filter(branchScope::includes)
                .filter(tableId -> !ARCHAEOLOGY_TABLES.includes(tableId))
                .collect(Collectors.toSet());
        if (!nonArchaeologyTables.isEmpty()) {
            splitEffects.add(new ScopedEffect(new TableScope.ExactTables(nonArchaeologyTables), bind("append", payload)));
        }
        return List.copyOf(splitEffects);
    }

    /** 绑定后的效果与其有效非空表域。 */
    record ScopedEffect(TableScope scope, RuleEffect effect) {}

    RuleEffect bind(String kind, JsonObject row) {
        if (row.has(OUTPUT_NAMESPACES) && !kind.equals("opaque_append") && !kind.equals("opaque_replace")) {
            throw new IllegalArgumentException("output_namespaces requires opaque_append or opaque_replace");
        }
        return switch (kind) {
            case "no_op" -> new RuleEffect.NoOp();
            case "clear" -> new RuleEffect.ReplaceAll(List.of());
            case "append", "append_items" -> items(row, false);
            case "replace_all" -> items(row, true);
            case "remove_item" -> new RuleEffect.RemoveItem(LootRuleJson.item(field(row, "item", "item_from_codec")));
            case "weighted_select" -> weighted(row);
            case "invoke_table" -> invoke(row);
            case "opaque_append" -> opaque(row, OpaqueMutationKind.APPEND_ONLY);
            case "opaque_replace" -> opaque(row, OpaqueMutationKind.REPLACE_OR_CLEAR);
            default -> throw new IllegalArgumentException("Unknown effect: " + kind);
        };
    }

    private RuleEffect items(JsonObject row, boolean replace) {
        if (ITEM_SOURCES.stream().noneMatch(row::has)) {
            throw new IllegalArgumentException("An item effect requires an item source");
        }
        var stacks = stacks(row);
        if (LootRuleJson.flag(row, "open_candidates", false)) {
            if (stacks.isEmpty()) return new RuleEffect.NoOp();
            return new RuleEffect.OpaqueEffect(replace ? OpaqueMutationKind.REPLACE_OR_CLEAR : OpaqueMutationKind.APPEND_ONLY,
                    new ItemScope.Unrestricted(),
                    stacks.stream().map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem())).toList());
        }
        return replace ? new RuleEffect.ReplaceAll(stacks) : new RuleEffect.AppendItems(stacks);
    }

    private RuleEffect opaque(JsonObject row, OpaqueMutationKind mutation) {
        var items = stacks(row).stream().map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem())).toList();
        return new RuleEffect.OpaqueEffect(mutation, outputScope(row), items);
    }

    private static ItemScope outputScope(JsonObject row) {
        if (!row.has(OUTPUT_NAMESPACES)) {
            return new ItemScope.Unrestricted();
        }
        var namespaces = new LinkedHashSet<String>();
        for (var entry : LootRuleJson.array(row.get(OUTPUT_NAMESPACES))) {
            namespaces.add(LootRuleJson.string(entry));
        }
        return new ItemScope.Namespaces(namespaces);
    }

    private RuleEffect weighted(JsonObject row) {
        var choices = new ArrayList<RuleEffect.Choice>();
        double total = 0;
        for (var element : LootRuleJson.array(LootRuleJson.required(row, "choices"))) {
            var choice = LootRuleJson.object(element);
            double weight = LootRuleJson.number(LootRuleJson.required(choice, "weight")).doubleValue();
            var outputs = choice.has("item") ? List.of(LootRuleJson.stack(choice.get("item"), ops)) : stacks(choice);
            choices.add(new RuleEffect.Choice(weight, outputs, LootRuleJson.predicates(choice, ops)));
            total += weight;
        }
        if (choices.isEmpty() || !Double.isFinite(total)) {
            throw new IllegalArgumentException("Weighted selection requires choices with a finite total weight");
        }
        return new RuleEffect.WeightedSelect(choices, merge(row));
    }

    private RuleEffect invoke(JsonObject row) {
        var table = LootRuleJson.id(field(row, "table", "table_from_codec"));
        var kind = switch (LootRuleJson.string(row, "call_kind")) {
            case "modifier_raw" -> LootCallSite.Kind.MODIFIER_RAW;
            case "modifier_split_raw" -> LootCallSite.Kind.MODIFIER_SPLIT_RAW;
            case "modifier_fresh_raw" -> LootCallSite.Kind.MODIFIER_FRESH_RAW;
            case "modifier_full" -> LootCallSite.Kind.MODIFIER_FULL;
            default -> throw new IllegalArgumentException("Unknown modifier call_kind");
        };
        FreshContext fresh = null;
        if (row.has("fresh_context")) {
            if (kind != LootCallSite.Kind.MODIFIER_FRESH_RAW) {
                throw new IllegalArgumentException("fresh_context requires modifier_fresh_raw");
            }
            fresh = FreshContext.valueOf(LootRuleJson.string(row, "fresh_context").toUpperCase(Locale.ROOT));
        }
        return new RuleEffect.InvokeTable(table, merge(row), kind, fresh);
    }

    private static MergeMode merge(JsonObject row) {
        return row.has("merge_mode")
                ? MergeMode.valueOf(LootRuleJson.string(row, "merge_mode").toUpperCase(Locale.ROOT)) : MergeMode.APPEND;
    }

    private JsonElement field(JsonObject row, String literal, String fromCodec) {
        if (row.has(literal) && row.has(fromCodec)) throw new IllegalArgumentException("Conflicting sources for " + literal);
        return row.has(fromCodec) ? new CodecPath(LootRuleJson.string(row, fromCodec)).single(codec.get())
                : LootRuleJson.required(row, literal);
    }

    private List<ItemStack> stacks(JsonObject row) {
        var input = stackValues(row);
        boolean split = LootRuleJson.flag(row, "split_stacks", false);
        var result = new ArrayList<ItemStack>();
        for (var value : input) {
            var stack = LootRuleJson.stack(value, ops);
            if (!split || stack.getCount() <= stack.getMaxStackSize()) {
                result.add(stack);
                continue;
            }
            // 与原版 StackSplitter 一样保留组件，并拆到组件声明的最大栈数。
            for (int remaining = stack.getCount(); remaining > 0; remaining -= stack.getMaxStackSize()) {
                result.add(stack.copyWithCount(Math.min(remaining, stack.getMaxStackSize())));
            }
        }
        return List.copyOf(result);
    }

    private List<JsonElement> stackValues(JsonObject row) {
        if (ITEM_SOURCES.stream().filter(row::has).count() > 1) {
            throw new IllegalArgumentException("Conflicting item sources");
        }
        if (row.has("stack_from_codec")) {
            return List.of(new CodecPath(LootRuleJson.string(row, "stack_from_codec")).single(codec.get()));
        }
        if (row.has("items_from_codec")) return LootRuleJson.codecList(LootRuleJson.string(row, "items_from_codec"), codec.get());
        if (row.has("from_codec_item_list")) return LootRuleJson.codecList(LootRuleJson.string(row, "from_codec_item_list"), codec.get());
        if (row.get("items") instanceof JsonObject binding) {
            if (binding.size() != 1) throw new IllegalArgumentException("Expected one item list binding");
            if (binding.has("ids")) return LootRuleJson.array(binding.get("ids"));
            return LootRuleJson.codecList(LootRuleJson.string(binding, "from_codec_item_list"), codec.get());
        }
        return LootRuleJson.entries(row, "items");
    }
}
