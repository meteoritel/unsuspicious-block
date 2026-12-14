package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.Constants;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntries;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 按资源代冻结节点契约。只解析 Codec 公开字段，不调用第三方抽取或栈变换。 */
public final class LootNodeContracts {
    public static final LootNodeContracts EMPTY = new LootNodeContracts(Map.of());
    private final Map<Target, Contract> contracts;
    private final Set<String> warnings = ConcurrentHashMap.newKeySet();

    private record Target(String kind, ResourceLocation type) {}

    private sealed interface Contract permits Candidates, Invocation, Count, Flag {}
    private record Candidates(CodecPath items) implements Contract {}
    private record Invocation(CodecPath table) implements Contract {}
    private record Count(CodecPath minimum, CodecPath maximum) implements Contract {}
    private enum Flag implements Contract { PRESERVE, OPAQUE }

    /** 解析后的效果，未知节点沿用原有保守路径。 */
    public sealed interface Effect permits Open, Call, SetCount, Identity {}
    /** 开放候选不提供票数和完备性。 */
    public record Open(List<ResourceLocation> items) implements Effect {}
    /** 继承调用方上下文的原始子表，函数位置只消费第一栈。 */
    public record Call(ResourceLocation target) implements Effect {}
    /** 闭区间内均匀整数数量，常量使用相同端点。 */
    public record SetCount(int minimum, int maximum) implements Effect {}
    /** 身份声明和解析缺口互相独立。 */
    public enum Identity implements Effect { PRESERVE, OPAQUE, UNKNOWN }

    private LootNodeContracts(Map<Target, Contract> contracts) {
        this.contracts = contracts;
    }

    /** 以节点种类和注册类型为联合目标，在同一资源代完成整份覆盖。 */
    public static LootNodeContracts load(ResourceManager manager) {
        var declarations = RuleDataPacks.ranked(manager, "loot_node_contracts", Set.of(1),
                json -> new Target(text(json, "kind"), RuleDataPacks.target(json, "type")),
                (file, json) -> parse(json), new RuleDataPacks.Sources<>());
        return new LootNodeContracts(declarations);
    }

    private static Contract parse(JsonObject json) {
        String kind = text(json, "kind");
        boolean entry = kind.equals("entry");
        if (!entry && !kind.equals("function")) throw new IllegalArgumentException("Unknown node kind");
        if (RuleDataPacks.target(json, "type").getNamespace().equals("minecraft")) {
            throw new IllegalArgumentException("Native nodes have their own semantics");
        }
        return switch (text(json, "operator")) {
            case "candidate_items" -> {
                require(json, entry, "items_from_codec");
                yield new Candidates(new CodecPath(text(json, "items_from_codec")));
            }
            case "invoke_table" -> {
                require(json, true, "table_from_codec", "call_kind", "context");
                String call = entry ? "native_raw" : "replace_first_stack";
                if (!text(json, "call_kind").equals(call) || !text(json, "context").equals("inherit")) {
                    throw new IllegalArgumentException("Invalid call semantics");
                }
                yield new Invocation(new CodecPath(text(json, "table_from_codec")));
            }
            case "preserve_identity", "opaque_identity" -> {
                require(json, !entry);
                yield text(json, "operator").equals("preserve_identity") ? Flag.PRESERVE : Flag.OPAQUE;
            }
            case "set_count" -> {
                if (json.has("count_from_codec")) {
                    require(json, !entry, "count_from_codec");
                    var path = new CodecPath(text(json, "count_from_codec"));
                    yield new Count(path, path);
                }
                require(json, !entry, "min_from_codec", "max_from_codec");
                yield new Count(new CodecPath(text(json, "min_from_codec")), new CodecPath(text(json, "max_from_codec")));
            }
            default -> throw new IllegalArgumentException("Unknown node operator");
        };
    }

    private static void require(JsonObject json, boolean supported, String... fields) {
        var allowed = new LinkedHashSet<>(List.of("schema_version", "kind", "type", "operator", "priority"));
        allowed.addAll(List.of(fields));
        if (!supported || !allowed.containsAll(json.keySet())) throw new IllegalArgumentException("Invalid operator fields");
    }

    private static String text(JsonObject object, String key) {
        if (object.get(key) instanceof JsonPrimitive primitive && primitive.isString()) return primitive.getAsString();
        throw new IllegalArgumentException("Expected string field " + key);
    }

    /** 只对已声明且需要字段的条目执行编码。 */
    public Effect entry(LootPoolEntryContainer entry, DynamicOps<JsonElement> ops) {
        var target = new Target("entry", BuiltInRegistries.LOOT_POOL_ENTRY_TYPE.getKey(entry.getType()));
        if (contracts.get(target) instanceof Invocation && !(entry instanceof LootPoolSingletonContainer)) {
            return failed(target, "missing_singleton_weight");
        }
        return bind(target, () -> LootPoolEntries.CODEC.encodeStart(ops, entry).getOrThrow());
    }

    /** 使用原版函数 Codec 归一化数量，使展示、数量范围和执行共用同一套规则。 */
    public Effect function(LootItemFunction function, DynamicOps<JsonElement> ops) {
        var target = new Target("function", BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(function.getType()));
        return bind(target, () -> LootItemFunctions.ROOT_CODEC.encodeStart(ops, function).getOrThrow());
    }

    /** 缓存同时依赖算子和字段路径，避免同算子改绑后复用旧数量或调用目标。 */
    public String fingerprint(String kind, ResourceLocation type) {
        var contract = contracts.get(new Target(kind, type));
        return contract == null ? "unknown" : contract.toString();
    }

    /** 诊断只返回已解析算子，隐藏字段实值。 */
    public String status(String kind, ResourceLocation type, JsonObject node) {
        var target = new Target(kind, type);
        if (!contracts.containsKey(target)) return "unknown";
        return switch (bind(target, () -> node)) {
            case Open ignored -> "candidate_items";
            case Call ignored -> "invoke_table";
            case SetCount ignored -> "set_count";
            case Identity identity -> switch (identity) {
                case PRESERVE -> "preserve_identity";
                case OPAQUE -> "opaque_identity";
                case UNKNOWN -> "binding_failed";
            };
        };
    }

    /** 声明显式身份改写时，原物品只保留为参考。 */
    public boolean changesIdentity(ResourceLocation type) {
        return contracts.get(new Target("function", type)) == Flag.OPAQUE;
    }

    private Effect bind(Target target, Supplier<JsonElement> encode) {
        var contract = contracts.get(target);
        if (contract == null) return Identity.UNKNOWN;
        try {
            return switch (contract) {
                case Flag flag -> flag == Flag.PRESERVE ? Identity.PRESERVE : Identity.OPAQUE;
                case Invocation(var table) -> new Call(identifier(table.single(encode.get())));
                case Candidates(var items) -> {
                    var ids = new LinkedHashSet<ResourceLocation>();
                    for (var candidate : items.read(encode.get())) {
                        var id = identifier(candidate);
                        if (!BuiltInRegistries.ITEM.containsKey(id) || BuiltInRegistries.ITEM.get(id) == Items.AIR) {
                            yield failed(target, "unknown_item");
                        }
                        ids.add(id);
                    }
                    yield new Open(List.copyOf(ids));
                }
                case Count(var min, var max) -> {
                    var encoded = encode.get();
                    int low = count(min.single(encoded));
                    int high = count(max.single(encoded));
                    if (low < 0 || low > high || high > 1 << 24) yield failed(target, "invalid_count_range");
                    yield new SetCount(low, high);
                }
            };
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            return failed(target, failure.getClass().getSimpleName());
        }
    }

    private static ResourceLocation identifier(JsonElement field) {
        if (!(field instanceof JsonPrimitive id) || !id.isString()) throw new IllegalArgumentException("Expected identifier");
        return ResourceLocation.parse(id.getAsString());
    }

    private static int count(JsonElement field) {
        if (!(field instanceof JsonPrimitive number) || !number.isNumber()) throw new IllegalArgumentException("Expected count");
        return number.getAsBigDecimal().intValueExact();
    }

    private Identity failed(Target target, String reason) {
        if (warnings.add(target + "/" + reason)) {
            Constants.LOG.warn("{}Loot node contract {} {}: {}", Constants.LOG_TAG, target.kind(), target.type(), reason);
        }
        return Identity.UNKNOWN;
    }
}
