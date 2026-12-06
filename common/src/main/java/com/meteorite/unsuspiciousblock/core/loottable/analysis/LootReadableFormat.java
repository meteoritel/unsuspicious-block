package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.advancements.critereon.MinMaxBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.enchantment.LevelBasedValue;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 战利品表条件、谓词与函数共用的玩家友好格式化工具。
 *
 * <p>集中维护标签本地化、{@link LevelBasedValue} 表达式、坐标/范围/时段/方位与原版注册对象展示名，
 * 避免条件层与函数层各写一套或直接向玩家暴露原始 JSON 与内部注册名。</p>
 */
public final class LootReadableFormat {

    private static final String PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final String COND_PREFIX = PREFIX + "condition.";
    private static final long TICKS_PER_DAY = 24000L;
    private static final Set<String> KNOWN_FIREWORK_SHAPES = Set.of(
            "small_ball", "large_ball", "star", "creeper", "burst");
    private static final Set<String> KNOWN_NUMBER_PROVIDERS = Set.of(
            "constant", "uniform", "binomial", "score", "storage", "enchantment_level");

    private LootReadableFormat() {
    }

    /**
     * 通用标签本地化：优先读取 {@code tag.<registry>.<namespace>.<path>}，缺失时退回 {@code #<id>}。
     */
    public static Component tagDisplay(String registry, ResourceLocation id) {
        String key = "tag." + registry + "." + id.getNamespace() + "." + id.getPath().replace('/', '.');
        return Component.translatableWithFallback(key, "#" + id);
    }

    /**
     * 结构本地化：优先读取 {@code structure.<namespace>.<path>}，缺失时退回可读路径名。
     */
    public static Component structureDisplay(ResourceLocation id) {
        String key = "structure." + id.getNamespace() + "." + id.getPath().replace('/', '.');
        return Component.translatableWithFallback(key, humanizePath(id.getPath()));
    }

    /**
     * 生物群系 HolderSet 展开为本地化名称列表。
     */
    public static List<Component> biomeNames(HolderSet<?> biomes) {
        List<Component> names = new ArrayList<>();
        biomes.unwrap().ifLeft(tag -> names.add(tagDisplay("worldgen.biome", tag.location())))
                .ifRight(holders -> holders.forEach(holder -> holder.unwrapKey().ifPresent(key -> {
                    ResourceLocation id = key.location();
                    names.add(Component.translatableWithFallback(
                            "biome." + id.getNamespace() + "." + id.getPath(),
                            humanizePath(id.getPath())));
                })));
        return names;
    }

    /**
     * 结构 HolderSet 展开为本地化名称列表。
     */
    public static List<Component> structureNames(HolderSet<?> structures) {
        List<Component> names = new ArrayList<>();
        structures.unwrap().ifLeft(tag -> names.add(tagDisplay("worldgen.structure", tag.location())))
                .ifRight(holders -> holders.forEach(holder -> holder.unwrapKey()
                        .ifPresent(key -> names.add(structureDisplay(key.location())))));
        return names;
    }

    /**
     * 方块 HolderSet 展开为本地化名称列表。
     */
    public static List<Component> blockNames(HolderSet<Block> blocks) {
        List<Component> names = new ArrayList<>();
        blocks.unwrap().ifLeft(tag -> names.add(tagDisplay("block", tag.location())))
                .ifRight(holders -> holders.forEach(holder -> names.add(holder.value().getName())));
        return names;
    }

    /**
     * 流体 HolderSet 展开为本地化名称列表。
     */
    public static List<Component> fluidNames(HolderSet<Fluid> fluids) {
        List<Component> names = new ArrayList<>();
        fluids.unwrap().ifLeft(tag -> names.add(tagDisplay("fluid", tag.location())))
                .ifRight(holders -> holders.forEach(holder -> names.add(fluidDisplay(holder.value()))));
        return names;
    }

    /**
     * 单个流体的本地化展示名（通过对应方块名称复用原版翻译）。
     */
    public static Component fluidDisplay(Fluid fluid) {
        if (fluid == Fluids.EMPTY) {
            return Component.translatable(PREFIX + "function.param.empty");
        }
        Block block = fluid.defaultFluidState().createLegacyBlock().getBlock();
        if (block != Blocks.AIR) {
            return block.getName();
        }
        ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluid);
        return Component.literal(humanizePath(id.getPath()));
    }

    /**
     * 药水本地化展示名（优先读取原版 {@code item.minecraft.potion.effect.<name>}）。
     */
    public static Component potionDisplay(@Nullable ResourceLocation potionId) {
        if (potionId == null) {
            return Component.translatable(PREFIX + "function.param.dynamic");
        }
        Potion potion = BuiltInRegistries.POTION.get(potionId);
        if (potion != null) {
            String key = Potion.getName(Optional.of(BuiltInRegistries.POTION.wrapAsHolder(potion)),
                    "item.minecraft.potion.effect.");
            return Component.translatableWithFallback(key, humanizePath(potionId.getPath()));
        }
        return Component.literal(humanizePath(potionId.getPath()));
    }

    /**
     * 属性本地化展示名（优先读取注册属性自带翻译键）。
     */
    public static Component attributeDisplay(String rawAttributeId) {
        ResourceLocation id = ResourceLocation.tryParse(rawAttributeId);
        if (id != null && BuiltInRegistries.ATTRIBUTE.containsKey(id)) {
            Attribute attribute = BuiltInRegistries.ATTRIBUTE.get(id);
            if (attribute != null) {
                return Component.translatable(attribute.getDescriptionId());
            }
        }
        return Component.literal(id != null ? humanizePath(id.getPath()) : rawAttributeId);
    }

    /**
     * 烟花爆炸形状本地化（复用原版烟花之星形状翻译）。
     */
    public static Component fireworkShapeDisplay(String shape) {
        if (KNOWN_FIREWORK_SHAPES.contains(shape)) {
            return Component.translatable("item.minecraft.firework_star.shape." + shape);
        }
        return Component.literal(humanizePath(shape));
    }

    /**
     * 探索地图目的地结构标签本地化。
     */
    public static Component explorationMapDestination(ResourceLocation destination) {
        return tagDisplay("worldgen.structure", destination);
    }

    /**
     * 等级罗马数字展示（1–10 复用原版 {@code enchantment.level.N}）。
     */
    public static Component levelDisplay(int level) {
        if (level >= 1 && level <= 10) {
            return Component.translatable("enchantment.level." + level);
        }
        return Component.literal(Integer.toString(level));
    }

    /**
     * 整数范围格式化；无约束时返回 {@code null}。
     */
    public static @Nullable String intBounds(MinMaxBounds.Ints bounds) {
        if (bounds.isAny()) {
            return null;
        }
        Optional<Integer> min = bounds.min();
        Optional<Integer> max = bounds.max();
        if (min.isPresent() && max.isPresent()) {
            return min.get().equals(max.get())
                    ? Integer.toString(min.get())
                    : min.get() + "–" + max.get();
        }
        if (min.isPresent()) {
            return "≥ " + min.get();
        }
        return "≤ " + max.orElse(0);
    }

    /**
     * 浮点范围格式化；无约束时返回 {@code null}。
     */
    public static @Nullable String doubleBounds(MinMaxBounds.Doubles bounds) {
        if (bounds.isAny()) {
            return null;
        }
        Optional<Double> min = bounds.min();
        Optional<Double> max = bounds.max();
        if (min.isPresent() && max.isPresent()) {
            String lo = trimNumber(min.get());
            String hi = trimNumber(max.get());
            return lo.equals(hi) ? lo : lo + "–" + hi;
        }
        if (min.isPresent()) {
            return "≥ " + trimNumber(min.get());
        }
        return "≤ " + trimNumber(max.orElse(0.0));
    }

    /**
     * 将 {@link LevelBasedValue} 概率函数转为玩家可读表述，绝不暴露原始 JSON。
     */
    public static FormattedValue levelBasedChance(LevelBasedValue value) {
        return switch (value) {
            case LevelBasedValue.Constant(float constant) -> new FormattedValue(
                    Component.literal(ProbabilityFormat.exactPercent(constant)), false);
            case LevelBasedValue.Linear(float base, float perLevel) -> {
                if (perLevel == 0.0F) {
                    yield new FormattedValue(Component.literal(ProbabilityFormat.exactPercent(base)), false);
                }
                String key = perLevel > 0
                        ? "level_value.linear_increase"
                        : "level_value.linear_decrease";
                yield new FormattedValue(Component.translatable(COND_PREFIX + key,
                        ProbabilityFormat.exactPercent(base),
                        ProbabilityFormat.exactPercent(Math.abs(perLevel))), false);
            }
            case LevelBasedValue.Lookup(List<Float> values, LevelBasedValue fallback) -> {
                if (values.isEmpty()) {
                    yield levelBasedChance(fallback);
                }
                List<String> parts = new ArrayList<>(values.size());
                for (int i = 0; i < values.size(); i++) {
                    parts.add((i + 1) + ": " + ProbabilityFormat.exactPercent(values.get(i)));
                }
                yield new FormattedValue(Component.literal(String.join(" / ", parts)), false);
            }
            case LevelBasedValue.Clamped(LevelBasedValue inner, float min, float max) -> {
                FormattedValue innerFormatted = levelBasedChance(inner);
                yield new FormattedValue(Component.translatable(COND_PREFIX + "level_value.clamped",
                        innerFormatted.text(),
                        ProbabilityFormat.exactPercent(min),
                        ProbabilityFormat.exactPercent(max)), innerFormatted.partial());
            }
            default -> {
                // 其他非线性变体按 1–3 级采样值直观呈现，避免暴露内部公式结构
                String sample = "1: " + ProbabilityFormat.exactPercent(value.calculate(1))
                        + " / 2: " + ProbabilityFormat.exactPercent(value.calculate(2))
                        + " / 3: " + ProbabilityFormat.exactPercent(value.calculate(3));
                yield new FormattedValue(Component.translatable(COND_PREFIX + "level_value.dynamic_sample", sample), true);
            }
        };
    }

    /**
     * 将日循环时间刻（{@code period == 24000}）转为玩家直观的游戏时段或时钟表达。
     */
    public static @Nullable Component formatDayTimeRange(@Nullable Long period, @Nullable Long min, @Nullable Long max) {
        if (period == null || period != TICKS_PER_DAY || min == null || max == null) {
            return null;
        }
        long lo = Math.floorMod(min, TICKS_PER_DAY);
        long hi = Math.floorMod(max, TICKS_PER_DAY);
        if (lo == 0 && hi >= 11500 && hi <= 12500) {
            return Component.translatable(COND_PREFIX + "time_period.day");
        }
        if (lo >= 12500 && lo <= 13500 && (hi >= 22500 || hi == 0)) {
            return Component.translatable(COND_PREFIX + "time_period.night");
        }
        if (lo >= 11500 && lo <= 12500 && hi >= 13000 && hi <= 14000) {
            return Component.translatable(COND_PREFIX + "time_period.dusk");
        }
        if (lo >= 22500 && (hi <= 1000 || hi >= 23500)) {
            return Component.translatable(COND_PREFIX + "time_period.dawn");
        }
        return Component.translatable(COND_PREFIX + "time_period.clock_range",
                formatClock(lo), formatClock(hi));
    }

    /**
     * 将位置检测偏移转为直观方位（单轴偏移用上下/东西南北表达，复合偏移用简洁坐标）。
     */
    public static Component offsetDescription(BlockPos offset) {
        int x = offset.getX();
        int y = offset.getY();
        int z = offset.getZ();
        int nonZeroAxes = (x != 0 ? 1 : 0) + (y != 0 ? 1 : 0) + (z != 0 ? 1 : 0);
        if (nonZeroAxes == 1) {
            if (y > 0) return Component.translatable(COND_PREFIX + "offset.above", y);
            if (y < 0) return Component.translatable(COND_PREFIX + "offset.below", -y);
            if (x > 0) return Component.translatable(COND_PREFIX + "offset.east", x);
            if (x < 0) return Component.translatable(COND_PREFIX + "offset.west", -x);
            if (z > 0) return Component.translatable(COND_PREFIX + "offset.south", z);
            return Component.translatable(COND_PREFIX + "offset.north", -z);
        }
        return Component.translatable(COND_PREFIX + "location_check_offset", x, y, z);
    }

    /**
     * 将 {@code NumberProvider} 的 JSON 转为玩家可读类型名称，不暴露命名空间前缀或原始 JSON。
     */
    public static Component numberProviderLabel(@Nullable JsonElement encoded) {
        if (encoded == null || encoded.isJsonNull()) {
            return Component.translatable(PREFIX + "function.param.dynamic");
        }
        if (encoded.isJsonPrimitive() && encoded.getAsJsonPrimitive().isNumber()) {
            return Component.literal(trimNumber(encoded.getAsDouble()));
        }
        if (encoded.isJsonObject()) {
            JsonObject obj = encoded.getAsJsonObject();
            String type = LootParseUtil.normalizeType(LootParseUtil.getString(obj, "type", ""));
            if (KNOWN_NUMBER_PROVIDERS.contains(type)) {
                return Component.translatable(COND_PREFIX + "number_provider." + type);
            }
        }
        return Component.translatable(PREFIX + "function.param.dynamic");
    }

    /**
     * 使用逗号/顿号拼接组件列表。
     */
    public static Component joinList(List<Component> parts) {
        if (parts.isEmpty()) {
            return Component.empty();
        }
        MutableComponent result = Component.empty().append(parts.getFirst());
        Component sep = Component.translatable(PREFIX + "function.param.list_separator");
        for (int i = 1; i < parts.size(); i++) {
            result.append(sep).append(parts.get(i));
        }
        return result;
    }

    /**
     * 模组来源的玩家可读名：已加载模组取平台显示名，否则退回可读名，不暴露裸模组 ID。
     */
    public static Component modDisplayName(String modId) {
        String name = Services.PLATFORM.getModDisplayName(modId);
        if (!name.isBlank() && !name.equals(modId)) {
            return Component.literal(name);
        }
        String humanized = humanizePath(modId);
        return Component.literal(humanized.isBlank() ? modId : humanized);
    }

    /**
     * 将路径（如 {@code desert_pyramid}）格式化为易读回退名（如 {@code Desert Pyramid}）。
     */
    public static String humanizePath(String path) {
        int slash = path.lastIndexOf('/');
        String segment = slash >= 0 ? path.substring(slash + 1) : path;
        String[] words = segment.split("[_.-]+");
        StringBuilder builder = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) continue;
            if (!builder.isEmpty()) builder.append(' ');
            builder.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) {
                builder.append(word.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return builder.isEmpty() ? path : builder.toString();
    }

    /**
     * 将 [0, 1] 单精度比例转为不带百分号的精确数字文本（如 {@code 0.025F -> "2.5"}）。
     * 先取 {@link Float#toString(float)} 最短十进制表示再乘 100，避免 {@code float -> double} 精度尾数。
     */
    public static String exactPercentNumber(float fraction) {
        if (!Float.isFinite(fraction)) {
            return "?";
        }
        return new BigDecimal(Float.toString(fraction)).movePointRight(2)
                .setScale(4, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }

    /** 格式化结果，附带是否仍有未展开细节的标记。 */
    public record FormattedValue(Component text, boolean partial) {
    }

    private static String formatClock(long tick) {
        // 原版 0 tick = 06:00，每 1000 tick = 1 小时
        long shifted = Math.floorMod(tick + 6000L, TICKS_PER_DAY);
        long hours = shifted / 1000L;
        long minutes = (shifted % 1000L) * 60L / 1000L;
        return String.format(Locale.ROOT, "%02d:%02d", hours, minutes);
    }

    private static String trimNumber(double value) {
        if (!Double.isFinite(value)) {
            return "?";
        }
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }
}
