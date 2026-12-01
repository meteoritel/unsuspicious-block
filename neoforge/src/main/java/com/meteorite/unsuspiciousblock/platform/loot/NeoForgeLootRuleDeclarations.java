package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Path;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.PathNotes;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableIds;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TablePrefix;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Trigger;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** 将数据包语义一次绑定到活跃 GLM 的已验证 Codec 字段。 */
final class NeoForgeLootRuleDeclarations {
    private static final int MAX_BRANCHES = 8;
    private static final int MAX_PATHS = 32;
    private static final int MAX_IDS = 256;
    private static final String ARCHAEOLOGY_PREFIX = "archaeology/";
    private static final Pattern KEY = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    private final MinecraftServer server;
    private final Map<ResourceLocation, Patch> patches;

    NeoForgeLootRuleDeclarations(MinecraftServer server) {
        this.server = server;
        this.patches = RuleDataPacks.load(server.getResourceManager(), "loot_modifier_rules",
                "target_modifier", true, NeoForgeLootRuleDeclarations::parse);
    }

    @Nullable LootModifierRule bind(ResourceLocation id, IGlobalLootModifier modifier) {
        Patch patch = patches.get(id);
        if (patch == null) return null;
        try {
            var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
            var encoded = IGlobalLootModifier.DIRECT_CODEC.encodeStart(ops, modifier).getOrThrow().getAsJsonObject();
            if (!patch.type().equals(ResourceLocation.parse(string(encoded, "type")))) {
                throw new IllegalArgumentException("Codec 类型与声明不符");
            }
            if (!(modifier instanceof LootModifier)
                    || modifier.getClass().getMethod("apply", ObjectArrayList.class, LootContext.class)
                            .getDeclaringClass() != LootModifier.class) {
                throw new IllegalArgumentException("需要沿用 LootModifier 的外层条件");
            }
            var conditions = List.of(((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions());
            return new LootModifierRule(id, conditions, bindPaths(id, patch, encoded), "declarative");
        } catch (ReflectiveOperationException | RuntimeException failure) {
            String reason = id + "|" + failure.getClass().getSimpleName() + "|" + failure.getMessage();
            if (REPORTED.add(reason)) {
                Constants.LOG.warn("{}GLM 声明绑定失败 {}：{}", Constants.LOG_TAG, id, failure.getMessage());
            }
            return null;
        }
    }

    private List<Path> bindPaths(ResourceLocation id, Patch patch, JsonObject encoded) {
        List<Claim> claims = new ArrayList<>();
        List<Path> paths = new ArrayList<>();
        List<ParameterTest> parameters = new ArrayList<>();
        if (patch.requiresOrigin()) parameters.add(new ParameterTest(LootContextParams.ORIGIN, true));
        if (patch.requiresPlayer()) {
            parameters.add(new ParameterTest(LootContextParams.THIS_ENTITY, ServerPlayer.class, true));
            parameters.add(new ParameterTest(LootContextParams.THIS_ENTITY, FakePlayer.class, false));
        }
        for (Branch branch : patch.branches()) {
            TableTarget target = switch (branch.tables()) {
                case CodecTables(var path) -> new TableIds(Set.copyOf(ids(readList(path, encoded))));
                case PrefixTables(var prefix) -> new TablePrefix(prefix);
            };
            var location = branch.structures() == null ? null : location(branch.structures().resolve(encoded));
            List<ItemStack> items = new ArrayList<>();
            for (var itemId : ids(readList(branch.items(), encoded))) {
                var item = BuiltInRegistries.ITEM.getOptional(itemId)
                        .orElseThrow(() -> new IllegalArgumentException("未知物品 " + itemId));
                var stack = new ItemStack(item);
                if (stack.isEmpty()) throw new IllegalArgumentException("产物为空 " + itemId);
                items.add(stack);
            }
            double chance = branch.upperBound() == null ? 1 : fraction(branch.upperBound().single(encoded));
            if (branch.upperBound() != null) chance = Math.ceil((double) (float) chance * 0x1.0p24) / 0x1.0p24;
            if (branch.seedThreshold() != null && fraction(branch.seedThreshold().single(encoded)) == 0) chance = 0;
            List<LootConditionInfo> descriptions = new ArrayList<>();
            for (Text text : branch.world()) {
                String formattedThreshold = text.threshold() == null ? ""
                        : String.format(Locale.ROOT, "%.3g%%", fraction(text.threshold().single(encoded)) * 100);
                Component label = text.threshold() == null ? Component.translatable(text.key())
                        : Component.translatable(text.key(), formattedThreshold);
                descriptions.add(new LootConditionInfo(id, label, null, ConditionTree.Kind.LEAF, List.of(), List.of(),
                        Map.of(), null, new ConditionIdentity(id + "|" + branch.id() + "|" + text.key() + "|" + formattedThreshold, true),
                        text.assumption()
                                ? new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.HYPOTHETICAL)
                                : new ConditionSemantics.Unknown("world_fact")));
            }
            PathNotes notes = new PathNotes(branch.counts(), descriptions);
            Trigger trigger = branch.upperBound() == null ? Trigger.WORLD_FACT : Trigger.UPPER_BOUND;
            var seed = new Scope(List.of(new TableTest(target, true)),
                    location == null ? List.of() : List.of(location));
            List<Scope> regions = List.of(seed);
            for (Claim prior : claims) {
                List<Scope> remaining = new ArrayList<>();
                for (Scope region : regions) {
                    remaining.add(region.with(new TableTest(prior.tables(), false), null));
                    if (prior.location() != null) {
                        remaining.add(region.with(new TableTest(prior.tables(), true),
                                new InvertedLootItemCondition(prior.location())));
                    }
                }
                if (remaining.size() > MAX_PATHS) throw new IllegalArgumentException("分支展开超出容量");
                regions = remaining;
            }
            claims.add(new Claim(target, location));
            if (items.isEmpty() || chance == 0) continue;
            for (Scope region : regions) {
                switch (branch.operation()) {
                    case "append" -> paths.add(path(region, Operation.APPEND_CANDIDATES, chance, items, parameters, trigger, notes));
                    case "replace" -> paths.add(path(region, Operation.REPLACE_CANDIDATES, chance, items, parameters, trigger, notes));
                    case "replace_archaeology" -> {
                        var archaeology = new TablePrefix(ARCHAEOLOGY_PREFIX);
                        paths.add(path(region.with(new TableTest(archaeology, true), null), Operation.REPLACE_CANDIDATES,
                                chance, items, parameters, trigger, notes));
                        paths.add(path(region.with(new TableTest(archaeology, false), null), Operation.APPEND_CANDIDATES,
                                chance, items, parameters, trigger, notes));
                    }
                    default -> throw new IllegalStateException("未验证的分支操作");
                }
                if (paths.size() > MAX_PATHS) throw new IllegalArgumentException("分支展开超出容量");
            }
        }
        return paths;
    }

    private static Path path(Scope scope, Operation operation, double chance, List<ItemStack> items,
                             List<ParameterTest> parameters, Trigger trigger, PathNotes notes) {
        return new Path(List.of(), scope.conditions(), operation, chance, items, null, null, parameters,
                scope.tables(), trigger, notes);
    }

    private LocationCheck location(List<JsonElement> values) {
        var registry = server.registryAccess().registryOrThrow(Registries.STRUCTURE);
        Set<Holder<Structure>> structures = new LinkedHashSet<>();
        for (var value : values) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("结构应使用注册 ID 或标签");
            }
            String raw = value.getAsString();
            if (raw.startsWith("#")) {
                var key = TagKey.create(Registries.STRUCTURE, ResourceLocation.parse(raw.substring(1)));
                registry.getTag(key).orElseThrow(() -> new IllegalArgumentException("未知结构标签 " + raw))
                        .forEach(structures::add);
            } else {
                var key = ResourceKey.create(Registries.STRUCTURE, ResourceLocation.parse(raw));
                structures.add(registry.getHolder(key).orElseThrow(() -> new IllegalArgumentException("未知结构 " + raw)));
            }
        }
        return LoadedLootLocation.structurePieceCondition(HolderSet.direct(List.copyOf(structures)));
    }

    private static Patch parse(JsonObject json) {
        var type = ResourceLocation.parse(string(json, "target_modifier_type"));
        var entries = json.getAsJsonArray("branches");
        if (entries == null || entries.isEmpty() || entries.size() > MAX_BRANCHES) {
            throw new IllegalArgumentException("分支数量越界");
        }
        List<Branch> branches = new ArrayList<>();
        Set<String> branchIds = new LinkedHashSet<>();
        for (var entry : entries) {
            var branch = entry.getAsJsonObject();
            String id = string(branch, "id");
            if (!KEY.matcher(id).matches() || !branchIds.add(id)) throw new IllegalArgumentException("无效或重复分支 ID");
            var tables = branch.getAsJsonObject("tables");
            String prefix = tables.has("prefix") ? string(tables, "prefix") : null;
            CodecPath tableIds = optionalPath(tables, "from_codec_id_list");
            if ((prefix == null) == (tableIds == null) || prefix != null
                    && (prefix.isEmpty() || ResourceLocation.tryBuild("minecraft", prefix) == null)) {
                throw new IllegalArgumentException("表范围必须指定有效前缀或列表路径");
            }
            String operation = string(branch, "operation");
            if (!Set.of("append", "replace", "replace_archaeology").contains(operation)) {
                throw new IllegalArgumentException("未知分支操作");
            }
            var probability = branch.getAsJsonObject("probability");
            if (!string(probability, "mode").equals("world_fact")) throw new IllegalArgumentException("未知概率模式");
            var items = new CodecPath(string(branch.getAsJsonObject("items"), "from_codec_item_list"));
            StructureBinding structures = null;
            if (branch.has("location_structures")) {
                var binding = branch.getAsJsonObject("location_structures");
                var fallback = binding.has("when_absent") ? binding.getAsJsonArray("when_absent").asList() : null;
                if (fallback != null && fallback.size() > MAX_IDS) throw new IllegalArgumentException("结构列表过大");
                structures = new StructureBinding(new CodecPath(string(binding, "from_codec_id_list")),
                        fallback == null ? null : List.copyOf(fallback));
            }
            List<Text> world = new ArrayList<>();
            if (branch.has("world_conditions")) {
                var rows = branch.getAsJsonArray("world_conditions");
                if (rows.size() > MAX_BRANCHES) throw new IllegalArgumentException("世界条件过多");
                for (JsonElement element : rows) {
                    var row = element.getAsJsonObject();
                    String label = string(row, "key");
                    if (!KEY.matcher(label).matches()) throw new IllegalArgumentException("无效的条件本地化键");
                    world.add(new Text(label, optionalPath(row, "threshold_from_codec"), flag(row, "assumption", false)));
                }
            }
            branches.add(new Branch(id, prefix == null ? new CodecTables(tableIds) : new PrefixTables(prefix), operation, items, structures,
                    optionalPath(probability, "upper_bound_from_codec"), optionalPath(probability, "seed_threshold_from_codec"),
                    flag(branch, "counts_for_completion", true),
                    List.copyOf(world)));
        }
        return new Patch(type, flag(json, "requires_origin", false), flag(json, "requires_player", false), List.copyOf(branches));
    }

    private static String string(@Nullable JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("缺少字符串字段 " + key);
        }
        return value.getAsString();
    }

    private static boolean flag(JsonObject object, String key, boolean fallback) {
        var value = object.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("需要布尔字段 " + key);
        }
        return value.getAsBoolean();
    }

    private static @Nullable CodecPath optionalPath(JsonObject object, String key) {
        return object.has(key) ? new CodecPath(string(object, key)) : null;
    }

    private static List<JsonElement> readList(CodecPath path, JsonElement encoded) {
        var values = path.read(encoded);
        if (values.size() == 1 && values.getFirst().isJsonArray()) values = values.getFirst().getAsJsonArray().asList();
        if (values.size() > MAX_IDS) throw new IllegalArgumentException("Codec 数组过大");
        return values;
    }

    private static List<ResourceLocation> ids(List<JsonElement> values) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (var value : values) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Codec 列表元素应为注册 ID");
            }
            ids.add(ResourceLocation.parse(value.getAsString()));
        }
        return ids;
    }

    private static double fraction(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("概率需要数字");
        }
        double fraction = value.getAsDouble();
        if (!Double.isFinite(fraction) || fraction < 0 || fraction > 1) throw new IllegalArgumentException("概率越界");
        return fraction;
    }

    private record Patch(ResourceLocation type, boolean requiresOrigin, boolean requiresPlayer, List<Branch> branches) {}
    private record Branch(String id, TableBinding tables, String operation, CodecPath items, @Nullable StructureBinding structures,
                          @Nullable CodecPath upperBound, @Nullable CodecPath seedThreshold, boolean counts, List<Text> world) {}
    private record StructureBinding(CodecPath path, @Nullable List<JsonElement> fallback) {
        List<JsonElement> resolve(JsonElement encoded) {
            try {
                return readList(path, encoded);
            } catch (CodecPath.MissingField missing) {
                if (fallback == null) throw missing;
                return fallback;
            }
        }
    }

    private sealed interface TableBinding permits CodecTables, PrefixTables {}
    private record CodecTables(CodecPath path) implements TableBinding {}
    private record PrefixTables(String prefix) implements TableBinding {}
    private record Text(String key, @Nullable CodecPath threshold, boolean assumption) {}
    private record Claim(TableTarget tables, @Nullable LocationCheck location) {}

    private record Scope(List<TableTest> tables, List<LootItemCondition> conditions) {
        Scope with(TableTest table, @Nullable LootItemCondition condition) {
            List<TableTest> nextTables = new ArrayList<>(tables);
            nextTables.add(table);
            if (condition == null) return new Scope(nextTables, conditions);
            List<LootItemCondition> nextConditions = new ArrayList<>(conditions);
            nextConditions.add(condition);
            return new Scope(nextTables, nextConditions);
        }
    }
}
