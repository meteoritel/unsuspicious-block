package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Instrument;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.JukeboxPlayable;
import net.minecraft.world.item.LingeringPotionItem;
import net.minecraft.world.item.TippedArrowItem;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.entity.BannerPatternLayers;

import java.util.ArrayList;
import java.util.List;

/**
 * 为考古笔记提取可区分物品变体的精简 tooltip 信息。
 */
public final class JournalItemDetailAppender {

    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    private JournalItemDetailAppender() {
    }

    // 仅追加影响物品身份辨识的信息，避免恢复原版 tooltip 中的属性、耐久等冗余内容
    public static void append(List<Component> lines, ItemStack stack) {
        Item.TooltipContext context = Item.TooltipContext.of(Minecraft.getInstance().level);
        appendPotionEffects(lines, stack, context);
        appendSuspiciousStew(lines, stack, context);
        appendOminousBottle(lines, stack);
        appendJukeboxSong(lines, stack, context);
        appendInstrument(lines, stack);
        appendArmorTrim(lines, stack, context);
        appendBannerPatterns(lines, stack);
        appendFireworks(lines, stack, context);
        appendWrittenBook(lines, stack);
        appendEnchantments(lines, stack, context);
    }

    // 复用原版效果文本格式，但截断其后附带的属性修饰信息
    private static void appendPotionEffects(List<Component> lines, ItemStack stack,
                                            Item.TooltipContext context) {
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null || !contents.hasEffects()) {
            return;
        }

        List<Component> potionLines = new ArrayList<>();
        contents.addPotionTooltip(potionLines::add, potionDurationFactor(stack), context.tickRate());
        for (Component line : potionLines) {
            if (line.getString().isEmpty()) {
                break;
            }
            lines.add(line);
        }
    }

    private static void appendSuspiciousStew(List<Component> lines, ItemStack stack,
                                             Item.TooltipContext context) {
        SuspiciousStewEffects stew = stack.get(DataComponents.SUSPICIOUS_STEW_EFFECTS);
        if (stew == null || stew.effects().isEmpty()) {
            return;
        }
        List<Component> stewLines = new ArrayList<>();
        PotionContents.addPotionTooltip(
                stew.effects().stream().map(SuspiciousStewEffects.Entry::createEffectInstance).toList(),
                stewLines::add, 1.0F, context.tickRate());
        for (Component line : stewLines) {
            if (line.getString().isEmpty()) {
                break;
            }
            lines.add(line);
        }
    }

    private static void appendOminousBottle(List<Component> lines, ItemStack stack) {
        Integer amplifier = stack.get(DataComponents.OMINOUS_BOTTLE_AMPLIFIER);
        if (amplifier == null) {
            return;
        }
        lines.add(Component.translatable(KEY_PREFIX + "function.set_ominous_bottle_amplifier",
                LootReadableFormat.levelDisplay(amplifier + 1)).withStyle(TooltipBuilder.LABEL));
    }

    // 原版滞留药水与药箭展示的是实际生效时长，需使用对应的持续时间倍率
    private static float potionDurationFactor(ItemStack stack) {
        if (stack.getItem() instanceof LingeringPotionItem) {
            return 0.25F;
        }
        if (stack.getItem() instanceof TippedArrowItem) {
            return 0.125F;
        }
        return 1.0F;
    }

    private static void appendJukeboxSong(List<Component> lines, ItemStack stack,
                                          Item.TooltipContext context) {
        JukeboxPlayable playable = stack.get(DataComponents.JUKEBOX_PLAYABLE);
        if (playable != null) {
            playable.addToTooltip(context, lines::add, TooltipFlag.NORMAL);
        }
    }

    private static void appendInstrument(List<Component> lines, ItemStack stack) {
        Holder<Instrument> instrument = stack.get(DataComponents.INSTRUMENT);
        if (instrument == null) {
            return;
        }
        instrument.unwrapKey()
                .map(ResourceKey::location)
                .map(id -> Component.translatable(Util.makeDescriptionId("instrument", id))
                        .withStyle(TooltipBuilder.LABEL))
                .ifPresent(lines::add);
    }

    private static void appendArmorTrim(List<Component> lines, ItemStack stack, Item.TooltipContext context) {
        ArmorTrim trim = stack.get(DataComponents.TRIM);
        if (trim != null) {
            trim.addToTooltip(context, lines::add, TooltipFlag.NORMAL);
        }
    }

    private static void appendBannerPatterns(List<Component> lines, ItemStack stack) {
        BannerPatternLayers patterns = stack.get(DataComponents.BANNER_PATTERNS);
        if (patterns != null && !patterns.layers().isEmpty()) {
            lines.add(Component.translatable(KEY_PREFIX + "function.set_banner_pattern",
                    patterns.layers().size()).withStyle(TooltipBuilder.LABEL));
        }
    }

    private static void appendFireworks(List<Component> lines, ItemStack stack, Item.TooltipContext context) {
        Fireworks fireworks = stack.get(DataComponents.FIREWORKS);
        if (fireworks == null) {
            return;
        }
        List<Component> fwLines = new ArrayList<>();
        fireworks.addToTooltip(context, fwLines::add, TooltipFlag.NORMAL);
        int limit = Math.min(fwLines.size(), 3);
        for (int i = 0; i < limit; i++) {
            lines.add(fwLines.get(i));
        }
    }

    private static void appendWrittenBook(List<Component> lines, ItemStack stack) {
        WrittenBookContent book = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
        if (book != null && !book.author().isBlank()) {
            lines.add(Component.translatable("book.byAuthor", book.author()).withStyle(TooltipBuilder.LABEL));
        }
    }

    private static void appendEnchantments(List<Component> lines, ItemStack stack,
                                            Item.TooltipContext context) {
        appendEnchantments(lines, stack.get(DataComponents.STORED_ENCHANTMENTS), context);
        appendEnchantments(lines, stack.get(DataComponents.ENCHANTMENTS), context);
    }

    private static void appendEnchantments(List<Component> lines, ItemEnchantments enchantments,
                                            Item.TooltipContext context) {
        if (enchantments != null && !enchantments.isEmpty()) {
            enchantments.addToTooltip(context, lines::add, TooltipFlag.NORMAL);
        }
    }
}
