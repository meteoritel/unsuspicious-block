package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** 已绑定场景的概率规则。抽取时只操作隔离的物品副本。 */
record LootProgram(Table root, Map<ResourceLocation, Table> tables, List<Modifier> modifiers) {
    static ItemStack copyForFunction(ItemStack stack) {
        if (!stack.isEmpty()) return stack.copy();
        if (stack == ItemStack.EMPTY) return new ItemStack(Items.AIR, 0);
        // 计数归零后，下一条 set_count 仍可恢复同一物品及其组件。
        return new ItemStack(stack.item.builtInRegistryHolder(), 0, stack.components.asPatch());
    }

    record Table(List<Pool> pools, List<Function> functions) {
        static final Table EMPTY = new Table(List.of(), List.of());
    }

    record Pool(double gate, Map<Integer, Double> rolls, List<Entry> entries, List<Function> functions) {}

    record Entry(double gate, Expansion mode, List<Entry> children, List<Ticket> tickets) {}

    enum Expansion { LEAF, GROUP, SEQUENCE, ALTERNATIVES }

    record Ticket(int weight, List<ItemStack> items, Call child, List<Function> functions) {}

    record Call(ResourceLocation id, Table inline, boolean split) {}

    record Function(double gate, List<Outcome> outcomes, boolean worldDependent, Item uncertainReplacement) {
        Function(double gate, List<Outcome> outcomes) {
            this(gate, outcomes, false, null);
        }
    }

    record Outcome(double chance, UnaryOperator<ItemStack> transform) {}

    record Modifier(ResourceLocation id, double gate, boolean replace, List<ItemStack> items, Call child) {}
}
