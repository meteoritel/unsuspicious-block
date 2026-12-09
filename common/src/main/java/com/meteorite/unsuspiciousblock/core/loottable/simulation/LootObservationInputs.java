package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** 从原始表已绑定的算子读取本次观测的输入。 */
final class LootObservationInputs {
    private static final String ENCHANT_WITH_LEVELS = "enchant_with_levels";
    private static final String ENCHANT_RANDOMLY = "enchant_randomly";
    private final RegistryOps<Tag> ops;
    private final FeatureFlagSet features;
    private final LootSignaturePolicy signaturePolicy;
    private final Map<Item, List<String>> signatures;
    private final Map<LootProgram.Table, Inputs> tables = new IdentityHashMap<>();
    private final Map<Item, ItemInput> items = new IdentityHashMap<>();

    LootObservationInputs(HolderLookup.Provider registries, FeatureFlagSet features, LootSignaturePolicy signaturePolicy,
                          Map<Item, List<LootResultSignature>> signatures) {
        this.ops = RegistryOps.create(NbtOps.INSTANCE, registries);
        this.features = features;
        this.signaturePolicy = signaturePolicy;
        var candidates = new IdentityHashMap<Item, List<String>>();
        signatures.forEach((item, values) -> candidates.put(item, values.stream().map(LootResultSignature::toStoredKey)
                .distinct().sorted().toList()));
        this.signatures = candidates;
    }

    void capture(LootProgram program) {
        captureTable(program.root());
        for (var modifier : program.modifiers()) {
            for (var effect : modifier.paths()) {
                for (var call : effect.draws()) {
                    if (call.full()) capture(new LootProgram(call.table(), call.modifiers(), true));
                    else captureTable(call.table());
                }
            }
        }
    }

    @Nullable Inputs table(LootProgram.Table table) {
        return tables.get(table);
    }

    private static final ResourceLocation TABLE_READ = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_table");
    private static final ResourceLocation ITEM_READ = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_item");
    private static final ResourceLocation ENCHANTABILITY_READ =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_enchantability");
    private static final ResourceLocation FEATURE_READ = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_feature");

    boolean appendItemReads(Map<ReadKey, LootCacheDigest> values, Reads reads, boolean split) {
        for (var item : reads.items) {
            var itemInput = items.get(item);
            if (itemInput == null) return false;
            Predicate<DataComponentType<?>> selected = type -> reads.everyComponent || reads.components.contains(type)
                    || itemInput.identity().contains(type);
            if (itemInput.unencodable().stream().anyMatch(selected)) return false;
            var components = itemInput.components().stream().filter(component -> selected.test(component.type())).toList();
            var fingerprint = LootCacheDigest.of(writer -> {
                writer.digest(itemInput.signatures());
                writer.integer(components.size());
                for (var component : components) {
                    writer.text(component.name());
                    writer.digest(component.value());
                }
            });
            String id = itemInput.id().toString();
            values.put(new ReadKey(ITEM_READ, id), fingerprint);
            if (reads.enchantableItems.contains(item)) {
                values.put(new ReadKey(ENCHANTABILITY_READ, id), itemInput.enchantability());
            }
            if (split) values.put(new ReadKey(FEATURE_READ, id), itemInput.enabled());
        }
        return true;
    }

    static LootCacheDigest dependencies(Map<ReadKey, LootCacheDigest> values) {
        var ordered = values.entrySet().stream().sorted(Map.Entry.comparingByKey(ReadKey.ORDER)).toList();
        return LootCacheDigest.of(writer -> {
            writer.integer(ordered.size());
            for (var entry : ordered) {
                writer.text(entry.getKey().domain().toString());
                writer.text(entry.getKey().subject());
                writer.digest(entry.getValue());
            }
        });
    }

    static ReadKey tableRead(ResourceLocation table) {
        return new ReadKey(TABLE_READ, table.toString());
    }

    record ReadKey(ResourceLocation domain, String subject) {
        private static final Comparator<ReadKey> ORDER = Comparator.comparing(ReadKey::domain)
                .thenComparing(ReadKey::subject);
    }

    private @Nullable Inputs captureTable(LootProgram.Table table) {
        if (tables.containsKey(table)) return tables.get(table);
        var reads = new Reads();
        var rules = new CompoundTag();
        var pools = new ListTag();
        for (var pool : table.pools()) {
            if (pool.gate().estimated()) reads.complete = false;
            if (pool.gate().chance() == 0) continue;
            var value = new CompoundTag();
            value.put("gate", gate(pool.gate()));
            var rolls = new CompoundTag();
            pool.rolls().forEach((count, chance) -> rolls.putDouble(Integer.toString(count), chance));
            value.put("rolls", rolls);
            var poolReads = new Reads();
            value.put("entries", entries(pool.entries(), poolReads));
            value.put("functions", functions(pool.functions(), poolReads));
            reads.merge(poolReads);
            value.putBoolean("opaque", pool.opaque());
            pools.add(value);
        }
        rules.put("pools", pools);
        rules.put("functions", functions(table.functions(), reads));
        reads.items.forEach(this::captureItem);
        var result = reads.complete ? new Inputs(LootCacheDigest.of(rules), Set.copyOf(reads.items),
                Set.copyOf(reads.enchantableItems), Set.copyOf(reads.components), reads.everyComponent) : null;
        tables.put(table, result);
        return result;
    }

    private ListTag entries(List<LootProgram.Entry> entries, Reads reads) {
        var values = new ListTag();
        for (var entry : entries) {
            if (entry.gate().estimated()) reads.complete = false;
            var value = new CompoundTag();
            value.put("gate", gate(entry.gate()));
            if (entry.gate().chance() == 0) {
                values.add(value);
                continue;
            }
            value.putString("expansion", entry.mode().name());
            value.put("children", entries(entry.children(), reads));
            var tickets = new ListTag();
            for (var ticket : entry.tickets()) {
                var ticketReads = new Reads();
                var bound = new CompoundTag();
                bound.putInt("weight", ticket.weight());
                if (ticket.opaqueOutput() != null) bound.putString("opaque_output", ticket.opaqueOutput().name());
                var stacks = new ListTag();
                for (ItemStack stack : ticket.items()) {
                    Item item = stack.getItem();
                    ticketReads.items.add(item);
                    var changed = stack.getComponentsPatch();
                    var patch = DataComponentPatch.CODEC.encodeStart(ops, changed).result().orElse(null);
                    if (patch == null) {
                        ticketReads.complete = false;
                        continue;
                    }
                    var actual = new CompoundTag();
                    actual.putString("item", BuiltInRegistries.ITEM.getKey(item).toString());
                    actual.putInt("count", stack.getCount());
                    actual.put("components", LootCodecCanonicalizer.componentPatch(NbtOps.INSTANCE, patch));
                    stacks.add(actual);
                }
                bound.put("stacks", stacks);
                if (ticket.child() != null) {
                    var call = ticket.child();
                    var called = captureTable(call.table());
                    if (called == null) ticketReads.complete = false;
                    else {
                        ticketReads.include(called);
                        var address = call.table().address();
                        if (address != null) bound.putString("draw", address.table().toString());
                        // 摘要沿调用边绑定，保留同一表 ID 在不同调用下生效的规则。
                        bound.putString("draw_rules", called.rules().toString());
                    }
                    if (call.site() != null) {
                        bound.put("site", site(call.site()));
                    }
                }
                bound.put("functions", functions(ticket.functions(), ticketReads));
                reads.merge(ticketReads);
                tickets.add(bound);
            }
            value.put("tickets", tickets);
            values.add(value);
        }
        return values;
    }

    static ListTag functions(List<LootProgram.Function> functions, Reads reads) {
        var values = new ListTag();
        for (var function : functions) {
            if (function.gate().estimated()) reads.complete = false;
            if (function.gate().chance() == 0) continue;
            var input = function.input();
            boolean opaque = input == null && function.group() == null && function.stackOutcomes() == null
                    && function.outcomes().isEmpty();
            if (input == null && !opaque) {
                reads.complete = false;
                continue;
            }
            var value = new CompoundTag();
            value.put("gate", gate(function.gate()));
            reads.components.addAll(function.effect().reads());
            if (opaque) {
                // 原生求值对无结果算子走保守分支，行为由组件影响、原因和替换目标决定。
                value.put("opaque_writes", componentNames(function.effect().writes()));
                value.put("opaque_overwrites", componentNames(function.effect().overwrites()));
                value.put("opaque_reads", componentNames(function.effect().reads()));
            } else if (input instanceof CompoundTag smelting
                    && LootNativeFunctions.SMELTING.equals(smelting.getString("kind"))) {
                value.put("effect", smeltingReads(smelting, reads.items));
            } else {
                value.put("effect", restrictEnchantments(input, reads.items));
            }
            var group = function.group();
            if (group != null) {
                var predicate = group.predicate();
                if (predicate != null) {
                    reads.everyComponent |= !predicate.subPredicates().isEmpty();
                    predicate.components().asPatch().entrySet().forEach(entry -> reads.components.add(entry.getKey()));
                    // 已匹配标签展开为当前物品 ID，资源重载改变成员时对应规则会失效。
                    predicate.items().ifPresent(holders -> {
                        var members = new ListTag();
                        holders.stream().map(holder -> BuiltInRegistries.ITEM.getKey(holder.value())).sorted()
                                .forEach(id -> members.add(StringTag.valueOf(id.toString())));
                        value.put("predicate_members", members);
                    });
                }
                value.put("steps", functions(group.steps(), reads));
            }
            if (input instanceof CompoundTag effect && ENCHANT_WITH_LEVELS.equals(effect.getString("kind"))) {
                reads.enchantableItems.addAll(reads.items);
            }
            if (function.uncertainty() != null) value.putString("reason", function.uncertainty().name());
            var replacement = function.uncertainReplacement();
            if (replacement != null) {
                value.putString("replacement", BuiltInRegistries.ITEM.getKey(replacement).toString());
                reads.items.add(replacement);
            }
            if (!Collections.disjoint(function.effect().writes(),
                    Set.of(DataComponents.ENCHANTMENTS, DataComponents.STORED_ENCHANTMENTS))) {
                reads.items.add(Items.ENCHANTED_BOOK);
            }
            var transfer = function.effect().transfer();
            if (transfer != null) {
                reads.items.add(transfer);
                value.putString("transfer", BuiltInRegistries.ITEM.getKey(transfer).toString());
            }
            if (input instanceof StringTag effect && effect.getAsString().equals("exploration_map")) {
                reads.items.add(Items.FILLED_MAP);
            }
            values.add(value);
        }
        return values;
    }

    private static ListTag componentNames(Set<DataComponentType<?>> types) {
        var names = new ListTag();
        types.stream().map(type -> BuiltInRegistries.DATA_COMPONENT_TYPE.getResourceKey(type).orElseThrow().location())
                .sorted()
                .forEach(id -> names.add(StringTag.valueOf(id.toString())));
        return names;
    }

    private static CompoundTag smeltingReads(CompoundTag input, Set<Item> reachable) {
        var results = new CompoundTag();
        var outputs = input.getCompound("outputs");
        var produced = new LinkedHashSet<Item>();
        for (var item : reachable) {
            var id = BuiltInRegistries.ITEM.getKey(item).toString();
            if (!(outputs.get(id) instanceof CompoundTag output) || output.isEmpty()) continue;
            var result = new CompoundTag();
            result.put("stack", output);
            int count = output.contains("count", Tag.TAG_ANY_NUMERIC) ? output.getInt("count") : 1;
            result.putInt("yield", Services.PLATFORM.lootSmeltingYield(count));
            results.put(id, result);
            produced.add(BuiltInRegistries.ITEM.get(ResourceLocation.parse(output.getString("id"))));
        }
        reachable.addAll(produced);
        var effect = new CompoundTag();
        effect.putString("kind", LootNativeFunctions.SMELTING);
        effect.put("outputs", results);
        return effect;
    }

    private static Tag restrictEnchantments(Tag input, Set<Item> reachable) {
        if (!(input instanceof CompoundTag function)) return input;
        String kind = function.getString("kind");
        boolean levels = kind.equals(ENCHANT_WITH_LEVELS);
        if (!levels && !kind.equals(ENCHANT_RANDOMLY)) return input;
        if (!function.getBoolean("compatible")) return input;

        var options = new ListTag();
        var itemNames = new LinkedHashSet<String>();
        boolean book = reachable.contains(Items.BOOK);
        for (var item : reachable) itemNames.add(BuiltInRegistries.ITEM.getKey(item).toString());
        for (var option : function.getList("options", Tag.TAG_COMPOUND)) {
            var candidate = (CompoundTag) option;
            String eligibilityField = levels && candidate.contains("primary") ? "primary" : "supported";
            var matching = new ListTag();
            for (var member : candidate.getList(eligibilityField, Tag.TAG_STRING)) {
                if (itemNames.contains(member.getAsString())) matching.add(member);
            }
            if (matching.isEmpty() && !book) continue;
            var projected = candidate.copy();
            projected.remove("supported");
            projected.remove("primary");
            projected.put("eligible", matching);
            options.add(projected);
        }
        if (levels) {
            var eligible = new LinkedHashSet<String>();
            for (var option : options) eligible.add(((CompoundTag) option).getString("id"));
            for (var option : options) {
                var selected = (CompoundTag) option;
                var exclusive = selected.getList("exclusive", Tag.TAG_STRING);
                exclusive.removeIf(id -> !eligible.contains(id.getAsString()));
            }
        }
        var projected = function.copy();
        projected.put("options", options);
        return projected;
    }

    private void captureItem(Item item) {
        if (items.containsKey(item)) return;
        var stack = new ItemStack(item);
        var id = BuiltInRegistries.ITEM.getKey(item);
        var identity = new LinkedHashSet<>(signaturePolicy.components(id));
        if (item == Items.BOOK) {
            identity.addAll(signaturePolicy.components(BuiltInRegistries.ITEM.getKey(Items.ENCHANTED_BOOK)));
        }
        var defaults = new ArrayList<ComponentInput>();
        var unencodable = new LinkedHashSet<DataComponentType<?>>();
        for (var component : stack.getComponents()) {
            var type = component.type();
            var name = BuiltInRegistries.DATA_COMPONENT_TYPE.getResourceKey(type);
            var encoded = component.encodeValue(ops).result();
            if (name.isEmpty() || encoded.isEmpty()) {
                unencodable.add(type);
                continue;
            }
            var idString = name.get().location().toString();
            var value = LootCodecCanonicalizer.component(NbtOps.INSTANCE, idString, encoded.get());
            defaults.add(new ComponentInput(type, idString, LootCacheDigest.of(value)));
        }
        defaults.sort(Comparator.comparing(ComponentInput::name));
        var declarations = signaturePolicy.declarations().getOrDefault(id, List.of());
        var candidates = signatures.getOrDefault(item, List.of());
        var signatureDigest = LootCacheDigest.of(writer -> {
            writer.integer(declarations.size());
            declarations.forEach(component -> writer.text(component.toString()));
            writer.integer(candidates.size());
            candidates.forEach(writer::text);
        });
        var enchantability = LootCacheDigest.of(writer -> writer.integer(item.getEnchantmentValue()));
        var enabled = LootCacheDigest.of(writer -> writer.integer(stack.isItemEnabled(features) ? 1 : 0));
        items.put(item, new ItemInput(id, signatureDigest, List.copyOf(defaults), Set.copyOf(unencodable),
                Set.copyOf(identity), enchantability, enabled));
    }

    private static CompoundTag gate(LootProgram.Gate gate) {
        var value = new CompoundTag();
        value.putDouble("lower", gate.lower());
        value.putDouble("upper", gate.chance());
        value.putBoolean("condition", gate.conditionRange());
        value.putBoolean("estimated", gate.estimated());
        if (gate.unreadableCondition()) value.putBoolean("unreadable_condition", true);
        if (gate.reason() != null) value.putString("reason", gate.reason().name());
        if (gate.fact() != null) value.put("fact", fact(gate.fact()));
        return value;
    }

    private static Tag fact(LootProgram.FactExpression fact) {
        return switch (fact) {
            case LootProgram.FactValue(var identity, var reason) -> {
                var value = new CompoundTag();
                value.putString("key", identity.key());
                value.putBoolean("semantic", identity.semantic());
                value.putString("reason", reason.name());
                yield value;
            }
            case LootProgram.FactBinary(var before, var after, var all) -> {
                var value = new CompoundTag();
                value.putBoolean("all", all);
                value.put("before", gate(before));
                value.put("after", gate(after));
                yield value;
            }
            case LootProgram.FactNot(var input) -> {
                var value = new CompoundTag();
                value.put("not", gate(input));
                yield value;
            }
        };
    }

    static CompoundTag site(LootCallSite site) {
        var value = new CompoundTag();
        value.putString("source", site.source().toString());
        value.putString("target", site.target().toString());
        value.putString("position", site.position());
        value.putString("kind", site.kind().name());
        return value;
    }

    record Inputs(LootCacheDigest rules, Set<Item> items, Set<Item> enchantableItems,
                  Set<DataComponentType<?>> components, boolean everyComponent) {}

    private record ComponentInput(DataComponentType<?> type, String name, LootCacheDigest value) {}

    private record ItemInput(ResourceLocation id, LootCacheDigest signatures, List<ComponentInput> components,
                             Set<DataComponentType<?>> unencodable, Set<DataComponentType<?>> identity,
                             LootCacheDigest enchantability, LootCacheDigest enabled) {}

    static final class Reads {
        final Set<Item> items = new LinkedHashSet<>();
        final Set<Item> enchantableItems = new LinkedHashSet<>();
        final Set<DataComponentType<?>> components = new LinkedHashSet<>();
        boolean everyComponent;
        boolean complete = true;

        void include(Inputs inputs) {
            items.addAll(inputs.items());
            enchantableItems.addAll(inputs.enchantableItems());
            components.addAll(inputs.components());
            everyComponent |= inputs.everyComponent();
        }

        void merge(Reads other) {
            items.addAll(other.items);
            enchantableItems.addAll(other.enchantableItems);
            components.addAll(other.components);
            everyComponent |= other.everyComponent;
            complete &= other.complete;
        }
    }
}
