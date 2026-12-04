package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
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
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 从原始表已绑定的算子读取本次观测的输入。 */
final class LootObservationInputs {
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
        signatures.forEach((item, values) -> candidates.put(item, values.stream().map(LootResultSignature::toStoredKey).toList()));
        this.signatures = candidates;
    }

    void capture(LootProgram program) {
        captureTable(program.root());
        for (var modifier : program.modifiers()) {
            for (var effect : modifier.paths()) {
                for (var call : effect.draws()) captureTable(call.table());
            }
        }
        captureItem(Items.FILLED_MAP);
        captureItem(Items.ENCHANTED_BOOK);
    }

    @Nullable Inputs table(LootProgram.Table table) {
        return tables.get(table);
    }

    @Nullable ItemInput item(Item item) {
        return items.get(item);
    }

    ListTag excludedComponents(Set<DataComponentType<?>> written) {
        var values = new ListTag();
        signaturePolicy.excludedComponents(written).forEach(component -> values.add(StringTag.valueOf(component.toString())));
        return values;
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
            value.put("entries", entries(pool.entries(), reads));
            value.put("functions", functions(pool.functions(), reads));
            value.putBoolean("opaque", pool.opaque());
            pools.add(value);
        }
        rules.put("pools", pools);
        rules.put("functions", functions(table.functions(), reads));
        var result = reads.complete ? new Inputs(rules, Map.copyOf(reads.children), Set.copyOf(reads.items),
                Set.copyOf(reads.calls), Set.copyOf(reads.components)) : null;
        tables.put(table, result);
        return result;
    }

    private ListTag entries(List<LootProgram.Entry> entries, Reads reads) {
        var values = new ListTag();
        for (var entry : entries) {
            var value = new CompoundTag();
            value.put("gate", gate(entry.gate()));
            value.putString("expansion", entry.mode().name());
            value.put("children", entries(entry.children(), reads));
            var tickets = new ListTag();
            for (var ticket : entry.tickets()) {
                var bound = new CompoundTag();
                bound.putInt("weight", ticket.weight());
                var stacks = new ListTag();
                for (ItemStack stack : ticket.items()) {
                    Item item = stack.getItem();
                    reads.items.add(item);
                    captureItem(item);
                    var itemInput = items.get(item);
                    var changed = stack.getComponentsPatch();
                    changed.entrySet().forEach(component -> reads.components.add(component.getKey()));
                    var patch = DataComponentPatch.CODEC.encodeStart(ops, changed).result().orElse(null);
                    if (itemInput == null || patch == null) {
                        reads.complete = false;
                        continue;
                    }
                    var actual = new CompoundTag();
                    actual.putString("item", BuiltInRegistries.ITEM.getKey(item).toString());
                    actual.putInt("count", stack.getCount());
                    actual.put("components", patch);
                    stacks.add(actual);
                }
                bound.put("stacks", stacks);
                bound.put("functions", functions(ticket.functions(), reads));
                if (ticket.child() != null) {
                    var call = ticket.child();
                    var called = captureTable(call.table());
                    if (called == null) reads.complete = false;
                    else {
                        reads.items.addAll(called.items());
                        reads.calls.addAll(called.calls());
                        reads.components.addAll(called.components());
                        reads.children.putAll(called.children());
                        var address = call.table().address();
                        if (address == null) bound.put("inline_draw", called.rules());
                        else {
                            var id = address.table().toString();
                            bound.putString("draw", id);
                            reads.children.put(id, called.rules());
                        }
                    }
                    if (call.site() != null) {
                        reads.calls.add(call.site());
                        bound.put("site", site(call.site()));
                    }
                }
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
            if (function.input() == null) {
                reads.complete = false;
                continue;
            }
            var value = new CompoundTag();
            value.put("gate", gate(function.gate()));
            value.put("effect", function.input());
            if (function.uncertainty() != null) value.putString("reason", function.uncertainty().name());
            var replacement = function.uncertainReplacement();
            if (replacement != null) {
                value.putString("replacement", BuiltInRegistries.ITEM.getKey(replacement).toString());
                reads.items.add(replacement);
            }
            if (function.input() instanceof CompoundTag effect) {
                switch (effect.getString("kind")) {
                    case "enchant_randomly", "enchant_with_levels" -> {
                        reads.items.add(Items.ENCHANTED_BOOK);
                        reads.components.add(DataComponents.ENCHANTMENTS);
                        reads.components.add(DataComponents.STORED_ENCHANTMENTS);
                    }
                    case "stew" -> reads.components.add(DataComponents.SUSPICIOUS_STEW_EFFECTS);
                    case "item_name" -> reads.components.add(DataComponents.ITEM_NAME);
                    case "custom_name" -> reads.components.add(DataComponents.CUSTOM_NAME);
                    case "potion" -> reads.components.add(DataComponents.POTION_CONTENTS);
                    case "damage" -> reads.components.add(DataComponents.DAMAGE);
                    default -> { }
                }
            }
            if (function.input().equals(StringTag.valueOf("exploration_map"))) reads.items.add(Items.FILLED_MAP);
            values.add(value);
        }
        return values;
    }

    private void captureItem(Item item) {
        if (items.containsKey(item)) return;
        var stack = new ItemStack(item);
        Tag components = DataComponentMap.CODEC.encodeStart(ops, stack.getComponents()).result().orElse(null);
        if (components == null) {
            items.put(item, null);
            return;
        }
        var value = new CompoundTag();
        value.put("defaults", components);
        value.putInt("enchantability", item.getEnchantmentValue());
        var candidates = new ListTag();
        signatures.getOrDefault(item, List.of()).forEach(signature -> candidates.add(StringTag.valueOf(signature)));
        value.put("signatures", candidates);
        var id = BuiltInRegistries.ITEM.getKey(item);
        value.putBoolean("item_identity", signaturePolicy.itemIds().contains(id));
        items.put(item, new ItemInput(value, stack.isItemEnabled(features)));
    }

    private static CompoundTag gate(LootProgram.Gate gate) {
        var value = new CompoundTag();
        value.putDouble("lower", gate.lower());
        value.putDouble("upper", gate.chance());
        value.putBoolean("condition", gate.conditionRange());
        if (gate.reason() != null) value.putString("reason", gate.reason().name());
        return value;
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
                  Set<LootCallSite> calls, Set<DataComponentType<?>> components) {}

    record ItemInput(CompoundTag properties, boolean enabled) {}

    static final class Reads {
        final Set<Item> items = new LinkedHashSet<>();
        final Set<LootCallSite> calls = new LinkedHashSet<>();
        final Set<DataComponentType<?>> components = new LinkedHashSet<>();
        final Map<String, CompoundTag> children = new LinkedHashMap<>();
        boolean complete = true;
    }
}
