package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.List;
import java.util.regex.Pattern;

/** 同一张表的规则由资源组合，游戏抽取与目录共用 NeoForge 的正常入口。 */
final class FallbackDraws extends LootModifier {
    static final MapCodec<FallbackDraws> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(Codec.INT.fieldOf("mode").forGetter(rule -> rule.mode))
            .and(BuiltInRegistries.ITEM.byNameCodec().listOf().fieldOf("rewards").forGetter(rule -> rule.rewards))
            .apply(instance, FallbackDraws::new));
    private static final Pattern CHEST = Pattern.compile("usb_loot_probe:chests/glm_fallback");
    private static final Pattern PLAINS = Pattern.compile("minecraft:plains");

    private final int mode;
    private final List<Item> rewards;

    private FallbackDraws(LootItemCondition[] conditions, int mode, List<Item> rewards) {
        super(conditions);
        this.mode = mode;
        this.rewards = List.copyOf(rewards);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        if (mode == 0) return exact(drops, context);
        if (mode == 1) {
            if (context.getRandom().nextFloat() < 0.5F && thirdPartyFact(context, "usb_declared")) {
                appendRewards(drops);
            }
            return drops;
        }
        if (mode == 2) {
            int index = context.getRandom().nextInt(rewards.size());
            drops.add(rewards.get(index).getDefaultInstance());
            drops.add(rewards.get(index).getDefaultInstance());
            return drops;
        }
        if (thirdPartyFact(context, "usb_unknown")) appendRewards(drops);
        return drops;
    }

    private void appendRewards(ObjectArrayList<ItemStack> drops) {
        for (Item item : rewards) drops.add(new ItemStack(item));
    }

    private ObjectArrayList<ItemStack> exact(ObjectArrayList<ItemStack> drops, LootContext context) {
        var entity = context.getParamOrNull(LootContextParams.THIS_ENTITY);
        var position = context.getParamOrNull(LootContextParams.ORIGIN);
        if (entity == null || position == null || entity.level().dimension() != Level.OVERWORLD
                || context.getLevel().dimension() != Level.OVERWORLD) return drops;
        String table = context.getQueriedLootTableId().toString();
        if (!List.of(CHEST).stream().anyMatch(pattern -> pattern.matcher(table).matches()))
            return drops;
        var origin = new BlockPos((int) position.x(), (int) position.y(), (int) position.z());
        if (!PLAINS.matcher(entity.level().getBiome(origin).getRegisteredName()).matches()) return drops;
        var selected = rewards.get(context.getRandom().nextInt(rewards.size()));
        drops.add(selected.getDefaultInstance());
        return drops;
    }

    private static boolean thirdPartyFact(LootContext context, String rule) {
        return context.getLevel().getServer().getScoreboard().getObjective(rule) != null;
    }

    @Override
    public MapCodec<FallbackDraws> codec() {
        return CODEC;
    }
}
