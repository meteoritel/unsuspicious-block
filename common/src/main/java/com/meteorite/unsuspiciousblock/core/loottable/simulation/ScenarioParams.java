package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGateAnalysis;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 规范场景的幸运、工具与附魔输入。
 * 幸运以 0.01 量化，附魔保留非零等级，工具与等级范围由表签发。
 */
public record ScenarioParams(float luck, ResourceLocation toolId,
                             Map<ResourceLocation, Integer> toolEnchantments) {
    /** 基准模拟的幸运值。 */
    public static final float DEFAULT_LUCK = 0.0F;
    /**
     * 附魔等级的数值边界；vanilla 组件 codec 与构造器都用 0..255（见规划 §3.2）。
     */
    public static final int MAX_ENCHANTMENT_LEVEL = 255;
    /**
     * 量化用的网格分母：幸运精度 0.01。
     */
    private static final float LUCK_GRID = 100.0F;

    public ScenarioParams {
        if (Float.isNaN(luck) || Float.isInfinite(luck)) {
            throw new IllegalArgumentException("Luck must be finite: " + luck);
        }
        if (luck < LuckGateAnalysis.MIN_LUCK || luck > LuckGateAnalysis.MAX_LUCK) {
            throw new IllegalArgumentException("Luck must be within " + LuckGateAnalysis.MIN_LUCK
                    + ".." + LuckGateAnalysis.MAX_LUCK + ": " + luck);
        }
        if (toolId == null) {
            throw new IllegalArgumentException("Base tool is required");
        }
        luck = Math.round(luck * LUCK_GRID) / LUCK_GRID;
        toolEnchantments = canonicalizeEnchantments(toolEnchantments);
    }

    /**
     * 基准参数（决策 17）：无附魔、幸运 0。工具基座由调用方按表类型给出。
     */
    public static ScenarioParams baseline(ResourceLocation toolId) {
        return new ScenarioParams(DEFAULT_LUCK, toolId, Map.of());
    }

    private static Map<ResourceLocation, Integer> canonicalizeEnchantments(
            Map<ResourceLocation, Integer> levels) {
        Map<ResourceLocation, Integer> sorted = new TreeMap<>(
                Comparator.comparing(ResourceLocation::toString));
        for (Map.Entry<ResourceLocation, Integer> entry : levels.entrySet()) {
            Integer level = entry.getValue();
            if (entry.getKey() == null || level == null || level <= 0) {
                continue;
            }
            if (level > MAX_ENCHANTMENT_LEVEL) {
                throw new IllegalArgumentException("Enchantment level must be within 0.." + MAX_ENCHANTMENT_LEVEL
                        + ": " + entry.getKey() + "=" + level);
            }
            sorted.put(entry.getKey(), level);
        }
        return Map.copyOf(sorted);
    }

    // 所有场景都使用玩家填写的工具、附魔和幸运，注入边不再暗中覆盖参数。
    public SimulationProfile applyTo(SimulationProfile base, @Nullable HolderLookup.Provider registries) {
        return base.withLuck(this.luck).withTool(createToolStack(registries));
    }

    /**
     * 构造工具栈：基座物品 + 写入 {@code ENCHANTMENTS} 组件。
     * <p>
     * 走真实组件而不是自造一个"等级"字段，是因为读取链路就是
     * {@code ApplyBonusCount} → {@code EnchantmentHelper.getItemEnchantmentLevel(TOOL)} →
     * {@code ItemEnchantments.getLevel}（纯 map 查表，vanilla 全链路不裁剪到 {@code maxLevel}）。
     * 项目里已有的先例是 {@code SimulationScenarioPlanner} 构造满级钓竿。
     */
    public ItemStack createToolStack(@Nullable HolderLookup.Provider registries) {
        ItemStack tool = new ItemStack(BuiltInRegistries.ITEM.get(this.toolId));
        if (this.toolEnchantments.isEmpty()) {
            return tool;
        }
        if (registries == null) {
            throw new IllegalStateException("Applying enchantment levels requires registry access");
        }
        ItemEnchantments.Mutable enchantments = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        HolderLookup.RegistryLookup<Enchantment> lookup = registries.lookupOrThrow(Registries.ENCHANTMENT);
        for (Map.Entry<ResourceLocation, Integer> entry : this.toolEnchantments.entrySet()) {
            Holder<Enchantment> holder = lookup
                    .get(ResourceKey.create(Registries.ENCHANTMENT, entry.getKey()))
                    .orElse(null);
            if (holder == null) {
                // 附魔不存在就不写：凭空造一个 Holder 会让条件按一个游戏里不存在的等级求值
                continue;
            }
            enchantments.set(holder, entry.getValue());
        }
        tool.set(DataComponents.ENCHANTMENTS, enchantments.toImmutable());
        return tool;
    }

    /**
     * 未指定覆盖时，资格读取与实际构栈相同的默认附魔。
     */
    public Map<ResourceLocation, Integer> effectiveToolEnchantments() {
        if (toolId.equals(ResourceLocation.withDefaultNamespace("air"))) return Map.of();
        if (!toolEnchantments.isEmpty()) return toolEnchantments;
        ItemEnchantments defaults = new ItemStack(BuiltInRegistries.ITEM.get(toolId)).get(DataComponents.ENCHANTMENTS);
        if (defaults == null) return Map.of();
        Map<ResourceLocation, Integer> levels = new LinkedHashMap<>();
        defaults.entrySet().forEach(entry -> entry.getKey().unwrapKey().ifPresent(key ->
                levels.put(key.location(), entry.getIntValue())));
        return Map.copyOf(levels);
    }

    /**
     * ENCHANTMENTS 子谓词要求组件存在，空规则列表也遵循该要求。
     */
    public boolean hasToolEnchantmentsComponent() {
        return !toolId.equals(ResourceLocation.withDefaultNamespace("air")) && (!toolEnchantments.isEmpty()
                || new ItemStack(BuiltInRegistries.ITEM.get(toolId)).has(DataComponents.ENCHANTMENTS));
    }

    /**
     * 便于日志与调试的紧凑描述。
     */
    public String describe() {
        if (this.toolEnchantments.isEmpty()) {
            return "luck=" + this.luck + ",tool=" + this.toolId;
        }
        Map<String, Integer> levels = new LinkedHashMap<>();
        this.toolEnchantments.forEach((id, level) -> levels.put(id.toString(), level));
        return "luck=" + this.luck + ",tool=" + this.toolId + ",ench=" + levels;
    }
}
