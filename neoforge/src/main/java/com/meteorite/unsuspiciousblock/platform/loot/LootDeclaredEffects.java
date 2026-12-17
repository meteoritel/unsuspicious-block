package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ItemScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan.FreshContext;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.MergeMode;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.OpaqueMutationKind;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ParseContext;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/** 模板与实例共享的效果语法。仅 Codec 字段读取保留到槽位绑定期。 */
record LootDeclaredEffects(DynamicOps<JsonElement> ops) {
    private static final List<String> ITEM_SOURCES = List.of("stack_from_codec", "items_from_codec", "items");

    @FunctionalInterface
    interface EffectDeclaration {
        RuleEffect bind(Fields fields);
    }

    @FunctionalInterface
    private interface Stacks {
        List<ItemStack> read(Fields fields);
    }

    private record Choice(double weight, Stacks stacks, List<LootItemCondition> conditions) {
        RuleEffect.Choice bind(Fields fields) {
            return new RuleEffect.Choice(weight, stacks.read(fields), conditions);
        }
    }

    /** 已校验路径的动态输入，字面量效果不会访问修改器 Codec。 */
    record Fields(Supplier<JsonObject> codec, DynamicOps<JsonElement> ops) {
        List<ItemStack> stacks(CodecPath path) {
            var values = LootRuleJson.codecList(path, codec.get());
            return values.stream().map(entry -> LootRuleJson.stack(entry, ops)).toList();
        }

        ItemStack stack(CodecPath path) {
            return LootRuleJson.stack(path.single(codec.get()), ops);
        }

        Item item(CodecPath path) {
            return LootRuleJson.item(path.single(codec.get()));
        }

        ResourceLocation table(CodecPath path) {
            return LootRuleJson.id(path.single(codec.get()));
        }
    }

    static EffectDeclaration parse(JsonObject owner, DynamicOps<JsonElement> ops, ParseContext context) {
        var location = context.withSection(context.section() + ".effect");
        try {
            var effect = LootRuleJson.object(LootRuleJson.required(owner, "effect"));
            return new LootDeclaredEffects(ops).parseEffect(effect);
        } catch (IllegalArgumentException failure) {
            throw location.fail(failure.getMessage(), failure);
        }
    }

    private EffectDeclaration parseEffect(JsonObject effect) {
        String kind = LootRuleJson.string(effect, "kind");
        return switch (kind) {
            case "no_op", "clear" -> {
                LootRuleJson.fields(effect, kind, "kind");
                RuleEffect fixed = kind.equals("clear") ? new RuleEffect.ReplaceAll(List.of()) : new RuleEffect.NoOp();
                yield fields -> fixed;
            }
            case "append_items", "replace_all" -> {
                LootRuleJson.fields(effect, kind, "kind", "items", "stack_from_codec", "items_from_codec", "split_stacks");
                var stacks = parseStacks(effect);
                if (kind.equals("append_items")) {
                    yield fields -> new RuleEffect.AppendItems(stacks.read(fields));
                }
                yield fields -> new RuleEffect.ReplaceAll(stacks.read(fields));
            }
            case "opaque_append", "opaque_replace" -> {
                LootRuleJson.fields(effect, kind, "kind", "items", "stack_from_codec", "items_from_codec", "output_namespaces");
                var mutation = kind.equals("opaque_append") ? OpaqueMutationKind.APPEND_ONLY : OpaqueMutationKind.REPLACE_OR_CLEAR;
                var scope = outputScope(effect);
                Stacks stacks = ITEM_SOURCES.stream().anyMatch(effect::has) ? parseStacks(effect) : fields -> List.of();
                yield fields -> {
                    var candidates = stacks.read(fields).stream()
                            .map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem())).toList();
                    return new RuleEffect.OpaqueEffect(mutation, scope, candidates);
                };
            }
            case "remove_item" -> {
                LootRuleJson.fields(effect, kind, "kind", "item", "item_from_codec");
                if (effect.has("item") == effect.has("item_from_codec")) {
                    throw new IllegalArgumentException("Expected exactly one of item or item_from_codec");
                }
                if (effect.has("item")) {
                    var removal = new RuleEffect.RemoveItem(LootRuleJson.item(effect.get("item")));
                    yield fields -> removal;
                }
                var path = new CodecPath(LootRuleJson.string(effect, "item_from_codec"));
                yield fields -> new RuleEffect.RemoveItem(fields.item(path));
            }
            case "weighted_select" -> weighted(effect);
            case "invoke_table" -> invoke(effect);
            default -> throw new IllegalArgumentException("Unknown effect: " + kind);
        };
    }

    private static ItemScope outputScope(JsonObject effect) {
        if (!effect.has("output_namespaces")) {
            return new ItemScope.Unrestricted();
        }
        var namespaces = new LinkedHashSet<String>();
        for (var entry : LootRuleJson.array(effect.get("output_namespaces"))) {
            namespaces.add(LootRuleJson.string(entry));
        }
        return new ItemScope.Namespaces(namespaces);
    }

    private EffectDeclaration weighted(JsonObject effect) {
        LootRuleJson.fields(effect, "weighted_select", "kind", "choices", "merge_mode");
        var merge = merge(effect);
        if (merge == MergeMode.REPLACE_IF_NONEMPTY) {
            throw new IllegalArgumentException("replace_if_nonempty requires invoke_table");
        }
        var choices = new ArrayList<Choice>();
        double total = 0;
        for (var entry : LootRuleJson.array(LootRuleJson.required(effect, "choices"))) {
            try {
                var choice = LootRuleJson.object(entry);
                LootRuleJson.fields(choice, "choice", "weight", "items", "stack_from_codec", "items_from_codec",
                        "split_stacks", "conditions");
                double weight = LootRuleJson.number(LootRuleJson.required(choice, "weight")).doubleValue();
                if (!(weight > 0) || !Double.isFinite(total + weight)) {
                    throw new IllegalArgumentException("Expected positive weight and finite total");
                }
                total += weight;
                choices.add(new Choice(weight, parseStacks(choice), LootRuleJson.predicates(choice, ops)));
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("choices[" + choices.size() + "]: " + failure.getMessage(), failure);
            }
        }
        if (choices.isEmpty()) {
            throw new IllegalArgumentException("Weighted selection requires choices");
        }
        var alternatives = List.copyOf(choices);
        return fields -> {
            var bound = alternatives.stream().map(choice -> choice.bind(fields)).toList();
            return new RuleEffect.WeightedSelect(bound, merge);
        };
    }

    private static EffectDeclaration invoke(JsonObject effect) {
        LootRuleJson.fields(effect, "invoke_table", "kind", "table", "table_from_codec", "call_kind", "merge_mode", "fresh_context");
        if (effect.has("table") == effect.has("table_from_codec")) {
            throw new IllegalArgumentException("Expected exactly one of table or table_from_codec");
        }
        var kind = switch (LootRuleJson.string(effect, "call_kind")) {
            case "modifier_raw" -> LootCallSite.Kind.MODIFIER_RAW;
            case "modifier_split_raw" -> LootCallSite.Kind.MODIFIER_SPLIT_RAW;
            case "modifier_fresh_raw" -> LootCallSite.Kind.MODIFIER_FRESH_RAW;
            case "modifier_full" -> LootCallSite.Kind.MODIFIER_FULL;
            default -> throw new IllegalArgumentException("Unknown modifier call_kind");
        };
        if (effect.has("fresh_context") && kind != LootCallSite.Kind.MODIFIER_FRESH_RAW) {
            throw new IllegalArgumentException("fresh_context requires modifier_fresh_raw");
        }
        var fresh = effect.has("fresh_context")
                ? FreshContext.valueOf(LootRuleJson.string(effect, "fresh_context").toUpperCase(Locale.ROOT)) : null;
        var merge = merge(effect);
        if (effect.has("table")) {
            var call = new RuleEffect.InvokeTable(LootRuleJson.id(effect.get("table")), merge, kind, fresh);
            return fields -> call;
        }
        var path = new CodecPath(LootRuleJson.string(effect, "table_from_codec"));
        return fields -> new RuleEffect.InvokeTable(fields.table(path), merge, kind, fresh);
    }

    private static MergeMode merge(JsonObject effect) {
        return effect.has("merge_mode")
                ? MergeMode.valueOf(LootRuleJson.string(effect, "merge_mode").toUpperCase(Locale.ROOT)) : MergeMode.APPEND;
    }

    private Stacks parseStacks(JsonObject source) {
        if (ITEM_SOURCES.stream().filter(source::has).count() != 1) {
            throw new IllegalArgumentException("Expected exactly one of " + ITEM_SOURCES);
        }
        Stacks stacks;
        if (source.has("items")) {
            var fixed = LootRuleJson.array(source.get("items")).stream()
                    .map(entry -> LootRuleJson.stack(entry, ops)).toList();
            stacks = fields -> fixed;
        } else if (source.has("stack_from_codec")) {
            var path = new CodecPath(LootRuleJson.string(source, "stack_from_codec"));
            stacks = fields -> List.of(fields.stack(path));
        } else {
            var path = new CodecPath(LootRuleJson.string(source, "items_from_codec"));
            stacks = fields -> fields.stacks(path);
        }
        if (source.has("split_stacks") && LootRuleJson.bool(source.get("split_stacks"))) {
            return fields -> split(stacks.read(fields));
        }
        return stacks;
    }

    private static List<ItemStack> split(List<ItemStack> stacks) {
        var result = new ArrayList<ItemStack>();
        for (var stack : stacks) {
            for (int remaining = stack.getCount(); remaining > 0; remaining -= stack.getMaxStackSize()) {
                result.add(stack.copyWithCount(Math.min(remaining, stack.getMaxStackSize())));
            }
        }
        return List.copyOf(result);
    }
}
