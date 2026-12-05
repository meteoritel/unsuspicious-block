package com.meteorite.unsuspiciousblock.client.ui.tooltip;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiTooltipPanel;
import com.meteorite.meteosuikit.api.style.UiTooltipSkin;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 考古笔记富文本 Tooltip 统一呈现器。
 *
 * <p>在古铜墨板外框内支持文本、10×10 暗底像素图标行、流式指标/条件芯片条、柔和分隔线、
 * 途径铜金竖标分组与原生 {@link ClientTooltipComponent} 预览图；并内置「默认宽 → 宽屏重排 →
 * 高度预算安全截断 + 尾注引导」两阶段防溢出机制，避免长 Shift 提示冲出屏幕被静默硬切。</p>
 */
public final class JournalRichTooltip {

    private static final int DEFAULT_CONTENT_WIDTH = 220;
    private static final int WIDE_CONTENT_WIDTH = 300;
    private static final int FIRST_LINE_GAP = 2;
    private static final int LINE_GAP = 1;
    private static final int BLANK_LINE_HEIGHT = 4;
    private static final int DIVIDER_HEIGHT = 5;
    private static final int IMAGE_TOP_GAP = 3;
    private static final int ICON_TEXT_GAP = 3;
    private static final int ACCENT_BAR_WIDTH = 2;
    private static final int ACCENT_BAR_GAP = 4;
    private static final int CHIP_PAD_X = 3;
    private static final int CHIP_PAD_Y = 1;
    private static final int CHIP_GAP_X = 4;
    private static final int CHIP_GAP_Y = 2;
    private static final int CHIP_ICON_GAP = 2;
    private static final int DEFAULT_TEXT_COLOR = 0xFFFFFFFF;
    private static final int DIVIDER_COLOR = 0x58A68246;
    private static final int ACCENT_BAR_COLOR = 0xCCBF8E40;
    private static final int CHIP_BG_COLOR = 0x2EA8844A;
    private static final int CHIP_BORDER_COLOR = 0x58C89E54;
    private static final int BADGE_BG_COLOR = 0x4AC89B48;
    private static final int BADGE_BORDER_COLOR = 0x9AE0B45A;
    private static final String DEFAULT_OVERFLOW_KEY =
            "screen.unsuspiciousblock.archaeology_journal.tooltip.overflow_more";

    /** 绑定至命中结果的富文本 Tooltip 载体，保留原始模型以便只读诊断读取。 */
    private record SpecTooltip(JournalTooltipSpec spec) implements UiPointerHit.Tooltip {
        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y) {
            JournalRichTooltip.render(graphics, font, spec, x, y);
        }
    }

    /** 测量后单行类型，与渲染模型保持一一对应。 */
    public enum RowKind {
        TEXT,
        ICON,
        CHIP_FLOW,
        PATH_HEADER,
        DIVIDER,
        BLANK,
        IMAGE
    }

    /** 流式芯片的只读排版快照。 */
    public record ChipSnapshot(String text, boolean pill, int width, int height) {
    }

    /** 单行 Tooltip 的只读测量快照。 */
    public record RowSnapshot(RowKind kind, @Nullable FormattedCharSequence sequence, boolean hasIcon,
                              String badge, @Nullable Component subtitle, List<ChipSnapshot> chips,
                              int width, int height) {
    }

    /** Tooltip 排版与自适应预算决策的完整只读快照。 */
    public record LayoutSnapshot(int guiWidth, int guiHeight, int budget, int defaultBudget, int wideBudget,
                                 boolean widened, boolean clipped, int contentWidth, int contentHeight,
                                 int maxContentHeight, List<RowSnapshot> rows) {
    }

    private record PreparedLayout(UiTooltipSkin skin, UiRect host, int budget, int defaultBudget, int wideBudget,
                                  boolean widened, boolean clipped, int contentWidth, int contentHeight,
                                  int maxContentHeight, List<MeasuredEntry> entries) {
    }

    private JournalRichTooltip() {
    }

    /** 将 {@link JournalTooltipSpec} 绑定为 {@link UiPointerHit.Tooltip} 呈现回调。 */
    public static UiPointerHit.Tooltip presentation(JournalTooltipSpec spec) {
        return new SpecTooltip(spec);
    }

    /** 从指针命中结果提取实际生效的富文本 Tooltip 规格；若无可用内容则返回 {@code null}。 */
    public static @Nullable JournalTooltipSpec extractSpec(@Nullable UiPointerHit hit) {
        if (hit == null) {
            return null;
        }
        if (hit.presentation() instanceof SpecTooltip(JournalTooltipSpec spec)) {
            return spec.isEmpty() ? null : spec;
        }
        if (hit.tooltip() != null && hit.tooltip().tooltip() != null && !hit.tooltip().tooltip().isEmpty()) {
            return JournalTooltipSpec.of(hit.tooltip().tooltip());
        }
        return null;
    }

    /** 若 {@code spec} 非空，将其统一呈现回调附加到命中结果上。 */
    public static UiPointerHit attach(UiPointerHit hit, @Nullable JournalTooltipSpec spec) {
        if (spec == null || spec.isEmpty()) {
            return hit;
        }
        return hit.withPresentation(presentation(spec));
    }

    /** 为仅携带纯文本提示的 {@link UiPointerHit} 升级为统一的原生阴影 Tooltip 呈现。 */
    public static UiPointerHit attachText(UiPointerHit hit) {
        if (hit.presentation() != null || hit.tooltip() == null || hit.tooltip().tooltip().isEmpty()) {
            return hit;
        }
        return hit.withPresentation(presentation(JournalTooltipSpec.of(hit.tooltip().tooltip())));
    }

    /** 仅计算指定屏幕尺寸下的富文本 Tooltip 排版快照，不执行绘制。 */
    public static @Nullable LayoutSnapshot inspect(Font font, JournalTooltipSpec spec, int guiWidth, int guiHeight) {
        PreparedLayout prepared = prepare(font, spec, guiWidth, guiHeight);
        if (prepared == null) {
            return null;
        }
        List<RowSnapshot> rows = prepared.entries().stream().map(JournalRichTooltip::snapshotOf).toList();
        return new LayoutSnapshot(guiWidth, guiHeight, prepared.budget(), prepared.defaultBudget(),
                prepared.wideBudget(), prepared.widened(), prepared.clipped(), prepared.contentWidth(),
                prepared.contentHeight(), prepared.maxContentHeight(), rows);
    }

    /** 在原版 GUI 坐标系中测量、防截断并绘制考古笔记 Tooltip。 */
    public static void render(GuiGraphics graphics, Font font, JournalTooltipSpec spec, int mouseX, int mouseY) {
        PreparedLayout prepared = prepare(font, spec, graphics.guiWidth(), graphics.guiHeight());
        if (prepared == null) {
            return;
        }
        List<MeasuredEntry> finalEntries = prepared.entries();
        int finalWidth = prepared.contentWidth();
        UiTooltipPanel panel = UiTooltipPanel.layout(prepared.host(), finalWidth, prepared.contentHeight(),
                prepared.skin().padding(), mouseX, mouseY);
        panel.render(graphics, rect -> prepared.skin().paint(graphics, rect), content -> {
            int y = content.y();
            for (int i = 0; i < finalEntries.size(); i++) {
                MeasuredEntry entry = finalEntries.get(i);
                int gap = i + 1 < finalEntries.size() ? gapBetween(entry, finalEntries.get(i + 1)) : 0;
                entry.render(graphics, font, content.x(), y, finalWidth, gap);
                y += entry.height() + gap;
            }
        });
    }

    private static @Nullable PreparedLayout prepare(Font font, JournalTooltipSpec spec, int guiWidth, int guiHeight) {
        if (spec.isEmpty()) {
            return null;
        }
        UiTooltipSkin skin = UnsuspiciousUiTheme.PARCHMENT.tooltipSkin();
        UiRect host = new UiRect(0, 0, guiWidth, guiHeight);
        int defaultBudget = UiTooltipPanel.contentWidth(host, DEFAULT_CONTENT_WIDTH, skin.padding(),
                UiTooltipPanel.SCREEN_MARGIN);
        int budget = defaultBudget;
        if (budget <= 0) {
            return null;
        }
        int wideBudget = UiTooltipPanel.contentWidth(host, WIDE_CONTENT_WIDTH, skin.padding(),
                UiTooltipPanel.SCREEN_MARGIN);
        int maxContentHeight = Math.max(font.lineHeight * 3,
                host.height() - skin.padding() * 2 - UiTooltipPanel.SCREEN_MARGIN * 2);

        List<MeasuredEntry> entries = measureEntries(font, spec, budget);
        if (entries.isEmpty()) {
            return null;
        }

        boolean widened = false;
        // 高度超出当前屏幕可用区时，先放宽宽度预算重排以减少长行折行消耗。
        if (totalHeight(entries) > maxContentHeight && wideBudget > budget) {
            budget = wideBudget;
            widened = true;
            entries = measureEntries(font, spec, budget);
        }

        boolean clipped = false;
        // 若放宽后仍超出屏幕，按高度预算安全裁剪并追加醒目尾注，避免底部被无声硬切。
        if (totalHeight(entries) > maxContentHeight) {
            clipped = true;
            entries = applyHeightBudget(font, spec, entries, budget, maxContentHeight);
        }

        int contentWidth = 0;
        int contentHeight = totalHeight(entries);
        for (MeasuredEntry entry : entries) {
            contentWidth = Math.max(contentWidth, entry.width());
        }
        contentWidth = Math.min(budget, contentWidth);
        return new PreparedLayout(skin, host, budget, defaultBudget, wideBudget, widened, clipped,
                contentWidth, contentHeight, maxContentHeight, List.copyOf(entries));
    }

    private static RowSnapshot snapshotOf(MeasuredEntry entry) {
        return switch (entry) {
            case TextRow row -> new RowSnapshot(RowKind.TEXT, row.sequence(), false, "", null, List.of(),
                    row.width(), row.height());
            case IconRow row -> new RowSnapshot(RowKind.ICON, row.sequence(), true, "", null, List.of(),
                    row.width(), row.height());
            case ChipFlowRow row -> new RowSnapshot(RowKind.CHIP_FLOW, null, false, "", null,
                    row.chips().stream()
                            .map(chip -> new ChipSnapshot(chip.text().getString(), chip.pill(),
                                    chip.width(), chip.height()))
                            .toList(),
                    row.width(), row.height());
            case PathHeaderRow row -> new RowSnapshot(RowKind.PATH_HEADER, null, false, row.badge(),
                    row.subtitle(), List.of(), row.width(), row.height());
            case DividerRow ignored -> new RowSnapshot(RowKind.DIVIDER, null, false, "", null, List.of(),
                    entry.width(), entry.height());
            case BlankGap ignored -> new RowSnapshot(RowKind.BLANK, null, false, "", null, List.of(),
                    entry.width(), entry.height());
            case ImageBlock row -> new RowSnapshot(RowKind.IMAGE, null, false, "", null, List.of(),
                    row.width(), row.height());
        };
    }

    private static List<MeasuredEntry> measureEntries(Font font, JournalTooltipSpec spec, int budget) {
        List<MeasuredEntry> out = new ArrayList<>(spec.entries().size() + 2);
        boolean seenTitle = false;
        for (JournalTooltipSpec.Entry entry : spec.entries()) {
            switch (entry) {
                case JournalTooltipSpec.BlankLine ignored -> {
                    if (!out.isEmpty() && !(out.getLast() instanceof BlankGap) && !(out.getLast() instanceof DividerRow)) {
                        out.add(BlankGap.INSTANCE);
                    }
                }
                case JournalTooltipSpec.Divider ignored -> {
                    if (!out.isEmpty() && !(out.getLast() instanceof DividerRow)) {
                        if (out.getLast() instanceof BlankGap) {
                            out.removeLast();
                        }
                        out.add(DividerRow.INSTANCE);
                    }
                }
                case JournalTooltipSpec.TextLine textLine -> {
                    boolean isTitle = !seenTitle;
                    seenTitle = true;
                    int leftOffset = textLine.indent() + (textLine.accentBar() ? ACCENT_BAR_WIDTH + ACCENT_BAR_GAP : 0);
                    int textBudget = Math.max(24, budget - leftOffset);
                    List<FormattedCharSequence> wrapped = font.split(textLine.text(), textBudget);
                    for (int i = 0; i < wrapped.size(); i++) {
                        FormattedCharSequence seq = wrapped.get(i);
                        boolean endsTitle = isTitle && i == wrapped.size() - 1;
                        out.add(new TextRow(seq, leftOffset + font.width(seq), font.lineHeight,
                                leftOffset, textLine.indent(), textLine.accentBar(), endsTitle));
                    }
                }
                case JournalTooltipSpec.IconLine iconLine -> {
                    seenTitle = true;
                    appendIconEntry(font, out, iconLine.icon(), iconLine.text(),
                            iconLine.indent(), iconLine.accentBar(), budget);
                }
                case JournalTooltipSpec.StatStrip strip -> {
                    seenTitle = true;
                    appendStatStrip(font, out, strip, budget);
                }
                case JournalTooltipSpec.PathHeader header -> {
                    seenTitle = true;
                    String num = Integer.toString(header.index());
                    int badgeW = Math.max(10, font.width(num) + 4);
                    int subtitleW = header.subtitle() == null ? 0 : font.width(header.subtitle());
                    int totalW = badgeW + (subtitleW > 0 ? 4 + subtitleW : 0);
                    int height = Math.max(font.lineHeight + 2, 11);
                    out.add(new PathHeaderRow(num, header.subtitle(), badgeW, totalW, height));
                }
            }
        }
        trimTrailingSpacers(out);
        if (spec.image() != null) {
            ClientTooltipComponent client = ModTooltipComponents.create(spec.image());
            if (client != null) {
                out.add(new ImageBlock(client, client.getWidth(font), client.getHeight()));
            }
        }
        return out;
    }

    private static void appendIconEntry(Font font, List<MeasuredEntry> out, UiIcon icon, Component text,
                                        int indent, boolean accentBar, int budget) {
        int barOffset = accentBar ? ACCENT_BAR_WIDTH + ACCENT_BAR_GAP : 0;
        int iconX = indent + barOffset;
        int textX = iconX + icon.width() + ICON_TEXT_GAP;
        int textBudget = Math.max(24, budget - textX);
        List<FormattedCharSequence> wrapped = font.split(text, textBudget);
        if (wrapped.isEmpty()) {
            return;
        }
        int firstH = Math.max(font.lineHeight, icon.height());
        for (int i = 0; i < wrapped.size(); i++) {
            FormattedCharSequence seq = wrapped.get(i);
            int width = textX + font.width(seq);
            if (i == 0) {
                out.add(new IconRow(icon, seq, width, firstH, iconX, textX, indent, accentBar));
            } else {
                out.add(new TextRow(seq, width, font.lineHeight, textX, indent, accentBar, false));
            }
        }
    }

    private static void appendStatStrip(Font font, List<MeasuredEntry> out,
                                        JournalTooltipSpec.StatStrip strip, int budget) {
        int indent = strip.indent();
        int available = Math.max(32, budget - indent);
        List<MeasuredChip> currentRow = new ArrayList<>();
        int rowX = 0;
        int rowH = 0;

        for (JournalTooltipSpec.Chip chip : strip.chips()) {
            int iconW = chip.icon() == null ? 0 : chip.icon().width() + CHIP_ICON_GAP;
            int padX = chip.pill() ? CHIP_PAD_X : 0;
            int padY = chip.pill() ? CHIP_PAD_Y : 0;
            int textW = font.width(chip.text());
            int chipW = padX * 2 + iconW + textW;
            int chipH = padY * 2 + Math.max(font.lineHeight, chip.icon() == null ? 0 : chip.icon().height());

            // 单个芯片自身超过整行宽度时，退化为带折行的图标行或文本行，保证不超界。
            if (chipW > available) {
                if (!currentRow.isEmpty()) {
                    out.add(new ChipFlowRow(List.copyOf(currentRow), indent + rowX, rowH, indent));
                    currentRow.clear();
                    rowX = 0;
                    rowH = 0;
                }
                if (chip.icon() != null) {
                    appendIconEntry(font, out, chip.icon(), chip.text(), indent, false, budget);
                } else {
                    List<FormattedCharSequence> wrapped = font.split(chip.text(), available);
                    for (FormattedCharSequence seq : wrapped) {
                        out.add(new TextRow(seq, indent + font.width(seq), font.lineHeight, indent, indent, false, false));
                    }
                }
                continue;
            }

            int nextX = currentRow.isEmpty() ? 0 : rowX + CHIP_GAP_X;
            if (!currentRow.isEmpty() && nextX + chipW > available) {
                out.add(new ChipFlowRow(List.copyOf(currentRow), indent + rowX, rowH, indent));
                currentRow.clear();
                nextX = 0;
                rowH = 0;
            }
            currentRow.add(new MeasuredChip(chip.icon(), chip.text(), chip.pill(), nextX, chipW, chipH));
            rowX = nextX + chipW;
            rowH = Math.max(rowH, chipH);
        }
        if (!currentRow.isEmpty()) {
            out.add(new ChipFlowRow(List.copyOf(currentRow), indent + rowX, rowH, indent));
        }
    }

    private static List<MeasuredEntry> applyHeightBudget(Font font, JournalTooltipSpec spec,
                                                         List<MeasuredEntry> entries,
                                                         int budget, int maxHeight) {
        int reserveHeight = Math.max(font.lineHeight, UiAtlas.TT_LIGHTBOX.height()) + DIVIDER_HEIGHT + LINE_GAP * 2;
        int limit = Math.max(font.lineHeight * 2, maxHeight - reserveHeight);

        List<MeasuredEntry> kept = new ArrayList<>();
        int used = 0;
        int cutIndex = entries.size();
        for (int i = 0; i < entries.size(); i++) {
            MeasuredEntry entry = entries.get(i);
            int gap = kept.isEmpty() ? 0 : gapBetween(kept.getLast(), entry);
            if (!kept.isEmpty() && used + gap + entry.height() > limit) {
                cutIndex = i;
                break;
            }
            used += gap + entry.height();
            kept.add(entry);
        }
        trimTrailingSpacers(kept);

        int omitted = 0;
        for (int i = cutIndex; i < entries.size(); i++) {
            MeasuredEntry skipped = entries.get(i);
            if (!(skipped instanceof BlankGap) && !(skipped instanceof DividerRow)) {
                omitted++;
            }
        }
        if (omitted > 0) {
            kept.add(DividerRow.INSTANCE);
            String hintKey = spec.overflowHintKey() != null ? spec.overflowHintKey() : DEFAULT_OVERFLOW_KEY;
            Component hint = Component.translatable(hintKey, omitted).withStyle(TooltipBuilder.ACCENT);
            appendIconEntry(font, kept, UiAtlas.TT_LIGHTBOX, hint, 0, false, budget);
        }
        return kept;
    }

    private static void trimTrailingSpacers(List<MeasuredEntry> entries) {
        while (!entries.isEmpty() && (entries.getLast() instanceof BlankGap || entries.getLast() instanceof DividerRow)) {
            entries.removeLast();
        }
    }

    private static int totalHeight(List<MeasuredEntry> entries) {
        int height = 0;
        for (int i = 0; i < entries.size(); i++) {
            height += entries.get(i).height();
            if (i + 1 < entries.size()) {
                height += gapBetween(entries.get(i), entries.get(i + 1));
            }
        }
        return height;
    }

    private static int gapBetween(MeasuredEntry current, MeasuredEntry next) {
        if (next instanceof ImageBlock) {
            return current instanceof BlankGap || current instanceof DividerRow ? 0 : IMAGE_TOP_GAP;
        }
        if (current instanceof BlankGap || next instanceof BlankGap
                || current instanceof DividerRow || next instanceof DividerRow) {
            return 0;
        }
        if (current instanceof ChipFlowRow && next instanceof ChipFlowRow) {
            return CHIP_GAP_Y;
        }
        if (next instanceof PathHeaderRow) {
            return FIRST_LINE_GAP + LINE_GAP;
        }
        boolean endsTitle = current instanceof TextRow row && row.endsTitle();
        return endsTitle ? FIRST_LINE_GAP + LINE_GAP : LINE_GAP;
    }

    private sealed interface MeasuredEntry
            permits TextRow, BlankGap, DividerRow, IconRow, ChipFlowRow, PathHeaderRow, ImageBlock {
        int width();

        int height();

        void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap);
    }

    private record TextRow(FormattedCharSequence sequence, int width, int height,
                           int textOffsetX, int barOffsetX, boolean accentBar,
                           boolean endsTitle) implements MeasuredEntry {
        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap) {
            if (accentBar) {
                graphics.fill(x + barOffsetX, y, x + barOffsetX + ACCENT_BAR_WIDTH,
                        y + height + Math.min(nextGap, LINE_GAP), ACCENT_BAR_COLOR);
            }
            graphics.drawString(font, sequence, x + textOffsetX, y, DEFAULT_TEXT_COLOR, true);
        }
    }

    private record IconRow(UiIcon icon, FormattedCharSequence sequence, int width, int height,
                           int iconOffsetX, int textOffsetX, int barOffsetX,
                           boolean accentBar) implements MeasuredEntry {
        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap) {
            if (accentBar) {
                graphics.fill(x + barOffsetX, y, x + barOffsetX + ACCENT_BAR_WIDTH,
                        y + height + Math.min(nextGap, LINE_GAP), ACCENT_BAR_COLOR);
            }
            int iconY = y + (height - icon.height()) / 2;
            int textY = y + (height - font.lineHeight) / 2;
            icon.render(graphics, x + iconOffsetX, iconY);
            graphics.drawString(font, sequence, x + textOffsetX, textY, DEFAULT_TEXT_COLOR, true);
        }
    }

    private record MeasuredChip(@Nullable UiIcon icon, Component text, boolean pill,
                                int offsetX, int width, int height) {
    }

    private record ChipFlowRow(List<MeasuredChip> chips, int width, int height,
                               int indent) implements MeasuredEntry {
        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap) {
            for (MeasuredChip chip : chips) {
                int cx = x + indent + chip.offsetX();
                int cy = y + (height - chip.height()) / 2;
                if (chip.pill()) {
                    graphics.fill(cx, cy, cx + chip.width(), cy + chip.height(), CHIP_BG_COLOR);
                    graphics.fill(cx, cy, cx + chip.width(), cy + 1, CHIP_BORDER_COLOR);
                    graphics.fill(cx, cy + chip.height() - 1, cx + chip.width(), cy + chip.height(), CHIP_BORDER_COLOR);
                    graphics.fill(cx, cy, cx + 1, cy + chip.height(), CHIP_BORDER_COLOR);
                    graphics.fill(cx + chip.width() - 1, cy, cx + chip.width(), cy + chip.height(), CHIP_BORDER_COLOR);
                }
                int cursorX = cx + (chip.pill() ? CHIP_PAD_X : 0);
                if (chip.icon() != null) {
                    int iconY = cy + (chip.height() - chip.icon().height()) / 2;
                    chip.icon().render(graphics, cursorX, iconY);
                    cursorX += chip.icon().width() + CHIP_ICON_GAP;
                }
                int textY = cy + (chip.height() - font.lineHeight) / 2;
                graphics.drawString(font, chip.text(), cursorX, textY, DEFAULT_TEXT_COLOR, true);
            }
        }
    }

    private record PathHeaderRow(String badge, @Nullable Component subtitle, int badgeWidth,
                                 int width, int height) implements MeasuredEntry {
        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap) {
            int badgeH = height;
            graphics.fill(x, y, x + badgeWidth, y + badgeH, BADGE_BG_COLOR);
            graphics.fill(x, y, x + badgeWidth, y + 1, BADGE_BORDER_COLOR);
            graphics.fill(x, y + badgeH - 1, x + badgeWidth, y + badgeH, BADGE_BORDER_COLOR);
            graphics.fill(x, y, x + 1, y + badgeH, BADGE_BORDER_COLOR);
            graphics.fill(x + badgeWidth - 1, y, x + badgeWidth, y + badgeH, BADGE_BORDER_COLOR);
            int numX = x + (badgeWidth - font.width(badge)) / 2;
            int textY = y + (badgeH - font.lineHeight) / 2;
            graphics.drawString(font, badge, numX, textY, 0xFFFFE688, true);
            if (subtitle != null && !subtitle.getString().isEmpty()) {
                graphics.drawString(font, subtitle, x + badgeWidth + 4, textY, DEFAULT_TEXT_COLOR, true);
            }
        }
    }

    private record DividerRow() implements MeasuredEntry {
        private static final DividerRow INSTANCE = new DividerRow();

        @Override
        public int width() {
            return 20;
        }

        @Override
        public int height() {
            return DIVIDER_HEIGHT;
        }

        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap) {
            int lineY = y + DIVIDER_HEIGHT / 2;
            graphics.fill(x, lineY, x + Math.max(20, contentWidth), lineY + 1, DIVIDER_COLOR);
        }
    }

    private record BlankGap() implements MeasuredEntry {
        private static final BlankGap INSTANCE = new BlankGap();

        @Override
        public int width() {
            return 0;
        }

        @Override
        public int height() {
            return BLANK_LINE_HEIGHT;
        }

        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap) {
        }
    }

    private record ImageBlock(ClientTooltipComponent component, int width, int height) implements MeasuredEntry {
        @Override
        public void render(GuiGraphics graphics, Font font, int x, int y, int contentWidth, int nextGap) {
            component.renderImage(font, x, y, graphics);
        }
    }
}
