package com.meteorite.unsuspiciousblock.client.ui.tooltip;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 考古笔记富文本 Tooltip 数据模型。
 *
 * <p>在兼容标准 {@link Component} 文本行与可选 {@link TooltipComponent} 预览图的同时，
 * 支持图标行、指标/条件芯片流、细分隔线与途径竖标分组，严格消费 {@link TooltipBuilder} 暗底语义色并交由
 * {@link JournalRichTooltip} 统一测量、防截断与绘制。</p>
 */
public record JournalTooltipSpec(
        List<Entry> entries,
        @Nullable TooltipComponent image,
        @Nullable String overflowHintKey
) {

    /** 空提示常量。 */
    public static final JournalTooltipSpec EMPTY = new JournalTooltipSpec(List.of(), null, null);

    public JournalTooltipSpec {
        entries = List.copyOf(entries);
    }

    /** 结构化 Tooltip 渲染项。 */
    public sealed interface Entry permits TextLine, BlankLine, Divider, IconLine, StatStrip, PathHeader {
    }

    /** 普通文本行（支持缩进与途径左竖标）。 */
    public record TextLine(Component text, int indent, boolean accentBar) implements Entry {
        public TextLine {
            text = Objects.requireNonNull(text).copy();
        }
    }

    /** 段间留白。 */
    public record BlankLine() implements Entry {
        public static final BlankLine INSTANCE = new BlankLine();
    }

    /** 柔和水平分隔线（较空行更省垂直空间且层次更清晰）。 */
    public record Divider() implements Entry {
        public static final Divider INSTANCE = new Divider();
    }

    /** 带行首像素图标的文本行，折行续行与文字起笔对齐。 */
    public record IconLine(UiIcon icon, Component text, int indent, boolean accentBar) implements Entry {
        public IconLine {
            Objects.requireNonNull(icon);
            text = Objects.requireNonNull(text).copy();
        }
    }

    /** 指标/条件芯片流中的单枚芯片。 */
    public record Chip(@Nullable UiIcon icon, Component text, boolean pill) {
        public Chip {
            text = Objects.requireNonNull(text).copy();
        }
    }

    /** 横向流式排布的紧凑指标条或条件芯片组，超宽自动换行。 */
    public record StatStrip(List<Chip> chips, int indent) implements Entry {
        public StatStrip {
            chips = List.copyOf(chips);
        }
    }

    /** 多途径区块头：带序号铜金微标与可选副标题。 */
    public record PathHeader(int index, @Nullable Component subtitle) implements Entry {
        public PathHeader {
            subtitle = subtitle == null ? null : subtitle.copy();
        }
    }

    /** 构造仅包含纯文本行的提示。 */
    public static JournalTooltipSpec of(List<Component> lines) {
        return of(lines, null);
    }

    /** 构造包含文本行与可选图像组件的提示。 */
    public static JournalTooltipSpec of(List<Component> lines, @Nullable TooltipComponent image) {
        if (lines.isEmpty() && image == null) {
            return EMPTY;
        }
        Builder builder = builder();
        for (Component line : lines) {
            if (line.getString().isEmpty()) {
                builder.blank();
            } else {
                builder.line(line);
            }
        }
        builder.image(image);
        return builder.build();
    }

    /**
     * 导出兼容旧接口的纯文本行列表，供只读断言或纯文本回退消费。
     */
    public List<Component> lines() {
        if (entries.isEmpty()) {
            return List.of();
        }
        List<Component> out = new ArrayList<>(entries.size());
        for (Entry entry : entries) {
            switch (entry) {
                case TextLine line -> out.add(line.text().copy());
                case BlankLine ignored -> out.add(CommonComponents.EMPTY);
                case Divider ignored -> out.add(CommonComponents.EMPTY);
                case IconLine iconLine -> out.add(iconLine.text().copy());
                case StatStrip strip -> {
                    MutableComponent joined = Component.empty();
                    for (int i = 0; i < strip.chips().size(); i++) {
                        if (i > 0) {
                            joined.append(Component.literal(" · ").withStyle(TooltipBuilder.HINT));
                        }
                        joined.append(strip.chips().get(i).text().copy());
                    }
                    if (!joined.getString().isEmpty()) {
                        out.add(joined);
                    }
                }
                case PathHeader header -> {
                    MutableComponent label = Component.literal("#" + header.index()).withStyle(TooltipBuilder.ACCENT);
                    if (header.subtitle() != null && !header.subtitle().getString().isEmpty()) {
                        label.append(Component.literal(" ")).append(header.subtitle().copy());
                    }
                    out.add(label);
                }
            }
        }
        return List.copyOf(out);
    }

    /** @return 是否不包含任何可渲染内容。 */
    public boolean isEmpty() {
        return entries.isEmpty() && image == null;
    }

    /** @return 当前客户端是否开启原版高级物品提示（{@code F3+H}）。 */
    public static boolean showAdvancedIds() {
        return Minecraft.getInstance().options.advancedItemTooltips;
    }

    /** 创建新的构建器。 */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 考古笔记富文本 Tooltip 流式构建器，自动合并冗余空白与首尾分隔线。
     */
    @SuppressWarnings("UnusedReturnValue")
    public static final class Builder {
        private final List<Entry> entries = new ArrayList<>();
        @Nullable
        private TooltipComponent image;
        @Nullable
        private String overflowHintKey;
        private boolean pendingBlank;
        private boolean pendingDivider;

        private Builder() {
        }

        /** 追加一行富文本。 */
        public Builder line(Component text) {
            if (text.getString().isEmpty()) {
                return blank();
            }
            flushPending();
            entries.add(new TextLine(text, 0, false));
            return this;
        }

        /** 追加指定语义色的文本行。 */
        public Builder line(Component text, ChatFormatting color) {
            return line(text.copy().withStyle(color));
        }

        /** 追加带缩进或途径竖标的文本行。 */
        public Builder line(Component text, int indent, boolean accentBar) {
            if (text.getString().isEmpty()) {
                return blank();
            }
            flushPending();
            entries.add(new TextLine(text, indent, accentBar));
            return this;
        }

        /** 追加行首带 10×10 暗底像素图标的文本行。 */
        public Builder iconLine(UiIcon icon, Component text) {
            return iconLine(icon, text, 0, false);
        }

        /** 追加带语义色与行首图标的文本行。 */
        public Builder iconLine(UiIcon icon, Component text, ChatFormatting color) {
            return iconLine(icon, text.copy().withStyle(color), 0, false);
        }

        /** 追加带行首图标、缩进与可选途径竖标的文本行。 */
        public Builder iconLine(UiIcon icon, Component text, int indent, boolean accentBar) {
            if (text.getString().isEmpty()) {
                return this;
            }
            flushPending();
            entries.add(new IconLine(icon, text, indent, accentBar));
            return this;
        }

        /** 追加紧凑指标条或条件芯片组。 */
        public Builder statStrip(List<Chip> chips) {
            return statStrip(chips, 0);
        }

        /** 追加带缩进的指标条或条件芯片组。 */
        public Builder statStrip(List<Chip> chips, int indent) {
            if (chips.isEmpty()) {
                return this;
            }
            flushPending();
            entries.add(new StatStrip(chips, indent));
            return this;
        }

        /** 追加多途径编号头。 */
        public Builder pathHeader(int index, @Nullable Component subtitle) {
            flushPending();
            entries.add(new PathHeader(index, subtitle));
            return this;
        }

        /** 追加分区标题行（使用 {@link TooltipBuilder#TITLE}）。 */
        public Builder section(Component title) {
            return line(title, TooltipBuilder.TITLE);
        }

        /** 追加「标签：值」语义行，外层使用 {@link TooltipBuilder#LABEL}。 */
        public Builder labelValue(String key, Component value) {
            return line(Component.translatable(key, value).withStyle(TooltipBuilder.LABEL));
        }

        /** 标记段间柔和分隔线；连续调用与首尾位置自动抑制。 */
        public Builder divider() {
            if (!entries.isEmpty()) {
                pendingDivider = true;
                pendingBlank = false;
            }
            return this;
        }

        /** 标记一个段间空行；首行之前、末尾与分隔线相邻处自动合并。 */
        public Builder blank() {
            if (!entries.isEmpty() && !pendingDivider) {
                pendingBlank = true;
            }
            return this;
        }

        /** 指定高度溢出截断时末行使用的本地化键（接收单参数：未展示条数）。 */
        public Builder overflowHintKey(@Nullable String key) {
            this.overflowHintKey = key;
            return this;
        }

        /** 附带原生或自定义 {@link TooltipComponent}（如标本箱预览图）。 */
        public Builder image(@Nullable TooltipComponent component) {
            if (component != null) {
                this.image = component;
            }
            return this;
        }

        /** 完成构建，返回不可变 {@link JournalTooltipSpec}。 */
        public JournalTooltipSpec build() {
            return entries.isEmpty() && image == null
                    ? EMPTY
                    : new JournalTooltipSpec(entries, image, overflowHintKey);
        }

        private void flushPending() {
            if (pendingDivider) {
                if (!(entries.getLast() instanceof Divider)) {
                    entries.add(Divider.INSTANCE);
                }
                pendingDivider = false;
                pendingBlank = false;
            } else if (pendingBlank) {
                if (!(entries.getLast() instanceof BlankLine) && !(entries.getLast() instanceof Divider)) {
                    entries.add(BlankLine.INSTANCE);
                }
                pendingBlank = false;
            }
        }
    }
}
