package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 经正常 GLM 执行入口对照引用状态、分派和重复抽取。 */
final class DeepPaths extends DeepPathsBase {
    static final MapCodec<DeepPaths> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(ResourceLocation.CODEC.listOf().fieldOf("tables").forGetter(rule -> List.copyOf(rule.tables)))
            .and(ResourceKey.codec(Registries.LOOT_TABLE).fieldOf("child").forGetter(rule -> rule.child))
            .apply(instance, DeepPaths::new));
    private final Set<ResourceLocation> tables;
    private final ResourceKey<LootTable> child;

    private DeepPaths(LootItemCondition[] conditions, List<ResourceLocation> tables, ResourceKey<LootTable> child) {
        super(conditions);
        this.tables = new LinkedHashSet<>(tables);
        this.child = child;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        ResourceLocation table = context.getQueriedLootTableId();
        if (!tables.contains(table)) return drops;
        if (Objects.equals(table, ResourceLocation.parse("usb_loot_probe:archaeology/alias_zero"))) {
            ItemStack item = append(drops);
            item.setCount(0);
            return drops;
        }
        if (Objects.equals(ResourceLocation.parse("usb_loot_probe:archaeology/alias_branch"), table)) {
            ItemStack item = append(drops);
            if (context.getRandom().nextFloat() < 0.5f) item.setCount(0);
            return drops;
        }
        if (Objects.equals(table, ResourceLocation.parse("usb_loot_probe:archaeology/alias_copy"))) {
            var result = new ObjectArrayList<>(drops);
            var extra = new ArrayList<ItemStack>();
            ItemStack item = append(extra);
            result.add(extra.getFirst().copy());
            result.addAll(extra);
            item.setCount(0);
            return result;
        }
        var tableToDraw = context.getResolver().lookupOrThrow(Registries.LOOT_TABLE).getOrThrow(child).value();
        tableToDraw.getRandomItemsRaw(context, drops::add);
        tableToDraw.getRandomItemsRaw(context, drops::add);
        return drops;
    }

    @Override
    public MapCodec<DeepPaths> codec() {
        return CODEC;
    }

    void selectTables(List<ResourceLocation> ids) {
        tables.clear();
        tables.addAll(ids);
    }
}

abstract class DeepPathsBase extends LootModifier {
    DeepPathsBase(LootItemCondition[] conditions) {
        super(conditions);
    }

    protected final ItemStack append(List<ItemStack> output) {
        var item = new ItemStack(Items.APPLE);
        output.add(item);
        return item;
    }
}
