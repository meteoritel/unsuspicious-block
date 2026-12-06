package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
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

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    private final Set<DataComponentType<?>> componentReads = new LinkedHashSet<>();
    private boolean readsEveryComponent;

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
        var visited = Collections.newSetFromMap(new IdentityHashMap<LootProgram.Table, Boolean>());
        int previousReads = componentReads.size();
        boolean previousAll = readsEveryComponent;
        collectReads(program.root(), visited);
        for (var modifier : program.modifiers()) {
            for (var effect : modifier.paths()) {
                for (var call : effect.draws()) collectReads(call.table(), visited);
            }
        }
        if (componentReads.size() != previousReads || readsEveryComponent != previousAll) {
            var captured = List.copyOf(items.keySet());
            items.clear();
            captured.forEach(this::captureItem);
        }
        captureTable(program.root());
        for (var modifier : program.modifiers()) {
            for (var effect : modifier.paths()) {
                for (var call : effect.draws()) captureTable(call.table());
            }
        }
    }

    private void collectReads(LootProgram.Table table, Set<LootProgram.Table> visited) {
        if (readsEveryComponent || !visited.add(table)) return;
        collectFunctionReads(table.functions());
        for (var pool : table.pools()) {
            collectFunctionReads(pool.functions());
            collectEntryReads(pool.entries(), visited);
        }
    }

    private void collectEntryReads(List<LootProgram.Entry> entries, Set<LootProgram.Table> visited) {
        for (var entry : entries) {
            collectEntryReads(entry.children(), visited);
            for (var ticket : entry.tickets()) {
                collectFunctionReads(ticket.functions());
                if (ticket.child() != null) collectReads(ticket.child().table(), visited);
            }
        }
    }

    private void collectFunctionReads(List<LootProgram.Function> functions) {
        for (var function : functions) {
            componentReads.addAll(function.effect().reads());
            if (function.group() == null) continue;
            var predicate = function.group().predicate();
            if (predicate != null) {
                readsEveryComponent |= !predicate.subPredicates().isEmpty();
                predicate.components().asPatch().entrySet().forEach(entry -> componentReads.add(entry.getKey()));
            }
            collectFunctionReads(function.group().steps());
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

    ReadValues readValues(LootProgram.Table table, boolean split) {
        var input = tables.get(table);
        if (input == null || table.address() == null) return ReadValues.EMPTY;
        var values = new LinkedHashMap<ReadKey, Tag>();
        values.put(new ReadKey(TABLE_READ, table.address().table().toString()), input.rules());
        input.children().forEach((name, tag) -> values.put(new ReadKey(TABLE_READ, name), tag));
        if (!appendItemReads(values, input.items(), input.enchantableItems(), split)) return ReadValues.EMPTY;
        return new ReadValues(values);
    }

    boolean appendAdditional(Map<ReadKey, Tag> values, Reads reads, boolean split) {
        return appendItemReads(values, reads.items, reads.enchantableItems, split);
    }

    private boolean appendItemReads(Map<ReadKey, Tag> values, Set<Item> used, Set<Item> enchantable, boolean split) {
        for (var item : used) {
            var itemInput = items.get(item);
            if (itemInput == null) return false;
            String id = BuiltInRegistries.ITEM.getKey(item).toString();
            values.put(new ReadKey(ITEM_READ, id), itemInput.properties());
            if (enchantable.contains(item)) values.put(new ReadKey(ENCHANTABILITY_READ, id), itemInput.enchantability());
            if (split) values.put(new ReadKey(FEATURE_READ, id), ByteTag.valueOf(itemInput.enabled()));
        }
        return true;
    }

    record ReadKey(ResourceLocation domain, String subject) {}

    record ReadValues(Map<ReadKey, Tag> values) {
        static final ReadValues EMPTY = new ReadValues(Map.of());

        ReadValues {
            values = copy(values);
        }

        @Override
        public Map<ReadKey, Tag> values() {
            return copy(values);
        }

        private static Map<ReadKey, Tag> copy(Map<ReadKey, Tag> values) {
            var detached = new LinkedHashMap<ReadKey, Tag>();
            values.forEach((key, tag) -> detached.put(key, tag.copy()));
            return Map.copyOf(detached);
        }
    }

    private @Nullable Inputs captureTable(LootProgram.Table table) {
        if (tables.containsKey(table)) return tables.get(table);
        var reads = new Reads();
        var rules = new CompoundTag();
        var pools = new ListTag();
        for (var pool : table.pools()) {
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
        var result = reads.complete ? new Inputs(rules, Map.copyOf(reads.children), Set.copyOf(reads.items),
                Set.copyOf(reads.enchantableItems)) : null;
        tables.put(table, result);
        return result;
    }

    private ListTag entries(List<LootProgram.Entry> entries, Reads reads) {
        var values = new ListTag();
        for (var entry : entries) {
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
                    captureItem(item);
                    var itemInput = items.get(item);
                    var changed = stack.getComponentsPatch();
                    var patch = DataComponentPatch.CODEC.encodeStart(ops, changed).result().orElse(null);
                    if (itemInput == null || patch == null) {
                        ticketReads.complete = false;
                        continue;
                    }
                    var actual = new CompoundTag();
                    actual.putString("item", BuiltInRegistries.ITEM.getKey(item).toString());
                    actual.putInt("count", stack.getCount());
                    actual.put("components", patch);
                    stacks.add(actual);
                }
                bound.put("stacks", stacks);
                if (ticket.child() != null) {
                    var call = ticket.child();
                    var called = captureTable(call.table());
                    if (called == null) ticketReads.complete = false;
                    else {
                        ticketReads.items.addAll(called.items());
                        ticketReads.enchantableItems.addAll(called.enchantableItems());
                        ticketReads.children.putAll(called.children());
                        var address = call.table().address();
                        if (address == null) bound.put("inline_draw", called.rules());
                        else {
                            var id = address.table().toString();
                            bound.putString("draw", id);
                            ticketReads.children.put(id, called.rules());
                        }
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
            if (function.gate().chance() == 0) continue;
            if (function.input() == null) {
                reads.complete = false;
                continue;
            }
            var value = new CompoundTag();
            value.put("gate", gate(function.gate()));
            value.put("effect", restrictEnchantments(function.input(), reads.items));
            if (function.group() != null) value.put("steps", functions(function.group().steps(), reads));
            if (function.input() instanceof CompoundTag input && LootNativeFunctions.SMELTING.equals(input.getString("kind"))) {
                var outputs = input.getCompound("outputs");
                for (String id : outputs.getAllKeys()) {
                    if (reads.items.contains(BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)))) {
                        var output = outputs.getCompound(id);
                        if (output.contains("id", Tag.TAG_STRING)) {
                            reads.items.add(BuiltInRegistries.ITEM.get(ResourceLocation.parse(output.getString("id"))));
                        }
                    }
                }
            }
            if (function.input() instanceof CompoundTag input && ENCHANT_WITH_LEVELS.equals(input.getString("kind"))) {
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
            if (function.effect().transfer() != null) reads.items.add(function.effect().transfer());
            if (function.input().equals(StringTag.valueOf("exploration_map"))) reads.items.add(Items.FILLED_MAP);
            values.add(value);
        }
        return values;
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
        var defaults = stack.getComponents();
        var id = BuiltInRegistries.ITEM.getKey(item);
        if (!readsEveryComponent) {
            var identity = signaturePolicy.components(id);
            var enchanted = item == Items.BOOK
                    ? signaturePolicy.components(BuiltInRegistries.ITEM.getKey(Items.ENCHANTED_BOOK))
                    : Set.<DataComponentType<?>>of();
            defaults = defaults.filter(type -> identity.contains(type) || enchanted.contains(type) || componentReads.contains(type));
        }
        Tag components = DataComponentMap.CODEC.encodeStart(ops, defaults).result().orElse(null);
        if (components == null) {
            items.put(item, null);
            return;
        }
        var value = new CompoundTag();
        value.put("defaults", components);
        var candidates = new ListTag();
        signatures.getOrDefault(item, List.of()).forEach(signature -> candidates.add(StringTag.valueOf(signature)));
        value.put("signatures", candidates);
        var identity = new ListTag();
        signaturePolicy.declarations().getOrDefault(id, List.of())
                .forEach(component -> identity.add(StringTag.valueOf(component.toString())));
        value.put("identity_components", identity);
        items.put(item, new ItemInput(value, IntTag.valueOf(item.getEnchantmentValue()),
                stack.isItemEnabled(features)));
    }

    private static CompoundTag gate(LootProgram.Gate gate) {
        var value = new CompoundTag();
        value.putDouble("lower", gate.lower());
        value.putDouble("upper", gate.chance());
        value.putBoolean("condition", gate.conditionRange());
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

    record Inputs(CompoundTag rules, Map<String, CompoundTag> children, Set<Item> items,
                  Set<Item> enchantableItems) {}

    record ItemInput(CompoundTag properties, IntTag enchantability, boolean enabled) {}

    static final class Reads {
        final Set<Item> items = new LinkedHashSet<>();
        final Set<Item> enchantableItems = new LinkedHashSet<>();
        final Map<String, CompoundTag> children = new LinkedHashMap<>();
        boolean complete = true;

        void merge(Reads other) {
            items.addAll(other.items);
            enchantableItems.addAll(other.enchantableItems);
            children.putAll(other.children);
            complete &= other.complete;
        }
    }
}
