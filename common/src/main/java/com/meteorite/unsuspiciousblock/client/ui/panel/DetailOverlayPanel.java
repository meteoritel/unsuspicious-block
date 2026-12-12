package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiProgressBar;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.meteosuikit.api.text.UiTextMetrics;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import java.util.Objects;
import net.minecraft.Util;

import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInteractionSession;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.layout.UiRowMetrics;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.meteosuikit.api.control.UiPaginationState;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 考古信息面板 —— 玩家个人进度：进度条 + 已发现物品列表 + 模组来源
 */
public final class DetailOverlayPanel implements PagePanel, UiInteractionSession.Target {
    private static final int BAR_HEIGHT = 12;
    private static final int LABEL_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().body();
    private static final int MUTED_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().label();
    private static final int ITEM_ROW_HEIGHT = 16;
    private static final int FOOTER_HEIGHT = 32;
    private static final int MOD_SOURCE_TOP_OFFSET = 42;

    private final Consumer<LootResultSignature> locateItem;
    private final UiProgressBar parseProgress =
            new UiProgressBar(JournalPalette.PROGRESS_STYLE, JournalPalette.PROGRESS_FILL_DONE);
    private JournalBookBackground.BookLayout layout;
    private final UiPaginationState pagination = new UiPaginationState(this::computePageCount);
    private @Nullable ResourceLocation tableId;
    private @Nullable ItemTarget pressed;
    private int parsedCount;
    private int totalCount;
    private boolean candidatesComplete = true;
    private String modSource;
    private int progressLabelScrollTicks;
    private int discoveredLabelScrollTicks;
    private int emptyStateScrollTicks;
    private List<DiscoveredItemEntry> unlockedItems = List.of();
    private final UiTextMetrics metrics = new UiTextMetrics();

    private record ItemTarget(ResourceLocation tableId, LootResultSignature signature) {}

    /** 资源重载后丢弃依赖当前字体或语言的文本度量。 */
    public void invalidateResources() {
        metrics.clear();
    }

    public void applyLayout(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
    }

    /** 物品签名由介绍页解析，网格跳转交给右页容器。 */
    public DetailOverlayPanel(JournalBookBackground.BookLayout layout, Consumer<LootResultSignature> locateItem) {
        this.layout = layout;
        this.locateItem = locateItem;
        this.parsedCount = 0;
        this.totalCount = 0;
        this.modSource = "";
    }

    public void setData(ResourceLocation tableId, int parsedCount, int totalCount, boolean candidatesComplete,
                        List<IntroItem> allItems) {
        if (!Objects.equals(this.tableId, tableId)) {
            parseProgress.reset(totalCount > 0 ? (double) parsedCount / totalCount : 0.0, Util.getMillis());
        }
        this.tableId = tableId;
        this.parsedCount = parsedCount;
        this.totalCount = totalCount;
        this.candidatesComplete = candidatesComplete;
        this.metrics.clear();
        this.pagination.reset();
        if (tableId != null) {
            this.modSource = LootReadableFormat.modDisplayName(tableId.getNamespace()).getString();
        } else {
            this.modSource = Component.translatable(
                    "screen.unsuspiciousblock.archaeology_journal.mod_source_unknown").getString();
        }
        this.unlockedItems = new ArrayList<>();
        List<DiscoveredItemEntry> highlightedEntries = new ArrayList<>();
        List<DiscoveredItemEntry> nonHighlightedEntries = new ArrayList<>();
        for (IntroItem item : allItems) {
            if (item.unlocked()) {
                DiscoveredItemEntry entry = new DiscoveredItemEntry(item);
                if (item.highlighted()) {
                    highlightedEntries.add(entry);
                } else {
                    nonHighlightedEntries.add(entry);
                }
            }
        }
        this.unlockedItems.addAll(highlightedEntries);
        this.unlockedItems.addAll(nonHighlightedEntries);
    }

    public boolean containsMouse(double mouseX, double mouseY) {
        return PagePanel.containsPageBounds(mouseX, mouseY,
                this.layout.rightPageX(), this.layout.rightPageY(),
                this.layout.rightPageRight(), this.layout.rightPageBottom());
    }

    public void render(GuiGraphics guiGraphics, Font font, UiPointer pointer) {
        int leftX = this.layout.rightPageX() + 8;
        int contentWidth = this.layout.rightPageWidth() - 20;
        int y = this.layout.rightPageY() + JournalLayout.INTRO_TOP;

        // 解析进度标题
        Component progressLabel = Component.translatable("screen.unsuspiciousblock.archaeology_journal.parse_progress");
        boolean progressLabelHovered = pointer.contains(new UiRect(leftX, y, contentWidth, font.lineHeight));
        this.progressLabelScrollTicks = progressLabelHovered ? this.progressLabelScrollTicks + 1 : 0;
        UiTextMetrics.Measured progressLabelText = progressLabelHovered
                ? this.metrics.measure(font, progressLabel.getString())
                : this.metrics.fit(progressLabel.getString(), contentWidth, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, progressLabelText.text(), progressLabelText.width(),
                leftX, y, contentWidth,
                LABEL_COLOR, progressLabelHovered, this.progressLabelScrollTicks, false);

        y += 14;

        double progress = totalCount > 0 ? (double) parsedCount / totalCount : 0.0;
        Component barLabel = Component.empty();
        if (!this.candidatesComplete) {
            barLabel = Component.translatable(
                    "screen.unsuspiciousblock.archaeology_journal.parse_progress_incomplete", this.parsedCount);
        } else if (this.totalCount > 0) {
            int percent = (int) (progress * 100.0);
            barLabel = Component.translatable(
                    "screen.unsuspiciousblock.archaeology_journal.parse_progress_value",
                    percent, this.parsedCount, this.totalCount);
        }
        parseProgress.render(guiGraphics, new UiRect(leftX, y, contentWidth, BAR_HEIGHT),
                progress, false, Util.getMillis(), font, barLabel, JournalPalette.PROGRESS_TEXT,
                candidatesComplete && totalCount > 0 && parsedCount >= totalCount);
        y += BAR_HEIGHT + 10;

        // 已发现物品列表
        Component discoveredLabel = Component.translatable("screen.unsuspiciousblock.archaeology_journal.discovered_items");
        boolean discoveredLabelHovered = pointer.contains(new UiRect(leftX, y, contentWidth, font.lineHeight));
        this.discoveredLabelScrollTicks = discoveredLabelHovered ? this.discoveredLabelScrollTicks + 1 : 0;
        UiTextMetrics.Measured discoveredText = discoveredLabelHovered
                ? this.metrics.measure(font, discoveredLabel.getString())
                : this.metrics.fit(discoveredLabel.getString(), contentWidth, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, discoveredText.text(), discoveredText.width(),
                leftX, y, contentWidth,
                LABEL_COLOR, discoveredLabelHovered, this.discoveredLabelScrollTicks, false);
        y = listStartY(y);

        if (this.unlockedItems.isEmpty()) {
            int emptyWidth = contentWidth - 4;
            boolean emptyHovered = pointer.contains(new UiRect(leftX + 2, y, emptyWidth, font.lineHeight));
            this.emptyStateScrollTicks = emptyHovered ? this.emptyStateScrollTicks + 1 : 0;
            String emptyLabel = Component.translatable(
                    "screen.unsuspiciousblock.archaeology_journal.no_discoveries").getString();
            UiTextMetrics.Measured emptyText = emptyHovered
                    ? this.metrics.measure(font, emptyLabel)
                    : this.metrics.fit(emptyLabel, emptyWidth, font);
            TextScroll.drawWithEllipsis(guiGraphics, font, emptyText.text(), emptyText.width(),
                    leftX + 2, y, emptyWidth, MUTED_COLOR, emptyHovered, this.emptyStateScrollTicks, false);
            y += 12;
        } else {
            this.emptyStateScrollTicks = 0;
            int maxVisibleItems = maxVisibleItems(y);
            int page = this.pagination.getPage();
            UiPointer rowPointer = pointer.forTarget(this);
            int from = page * maxVisibleItems;
            int to = Math.min(this.unlockedItems.size(), from + maxVisibleItems);
            int showCount = Math.max(0, to - from);
            int countColumnWidth = 0;
            for (int i = from; i < to; i++) {
                countColumnWidth = Math.max(countColumnWidth, this.metrics.measure(font,
                        formatCount(this.unlockedItems.get(i).item.count())).width());
            }

            for (int i = 0; i < showCount; i++) {
                DiscoveredItemEntry entry = this.unlockedItems.get(from + i);
                IntroItem item = entry.item;
                int rowY = y + i * ITEM_ROW_HEIGHT;

                // 图标
                ItemStack stack = item.stack();
                UiRect row = itemRowBounds(rowY);
                if (!stack.isEmpty() && rowPointer.contains(row)) {
                    guiGraphics.fill(row.x(), row.y(), row.right(), row.bottom(), JournalPalette.CARD_SUBTLE_HOVER);
                }
                UiRenderLayers.item(guiGraphics, new UiRect(leftX + 2, rowY - 1, 16, 16), local -> {
                    local.renderItem(stack, leftX + 2, rowY - 1);
                    local.renderItemDecorations(font, stack, leftX + 2, rowY - 1);
                });

                // 获得次数
                UiTextMetrics.Measured count = this.metrics.measure(font, formatCount(item.count()));
                int countX = leftX + contentWidth - countColumnWidth;
                guiGraphics.drawString(font, count.text(), countX + countColumnWidth - count.width(),
                        rowY + 2, LABEL_COLOR, false);

                // 名称
                int nameX = leftX + 22;
                int nameMaxWidth = Math.max(0, countX - nameX - 4);
                boolean hovered = pointer.contains(new UiRect(nameX, rowY, nameMaxWidth, ITEM_ROW_HEIGHT));
                if (!entry.wasHovered && hovered) {
                    entry.scrollTicks = 0;
                }
                entry.wasHovered = hovered;
                if (hovered) {
                    entry.scrollTicks++;
                }
                // 名称（搜索不匹配时变暗）
                int nameColor = entry.highlighted ? LABEL_COLOR : MUTED_COLOR;
                UiTextMetrics.Measured name = hovered
                        ? this.metrics.measure(font, item.displayName().getString())
                        : this.metrics.fit(item.displayName().getString(), nameMaxWidth, font);
                TextScroll.drawWithEllipsis(guiGraphics, font, name.text(), name.width(),
                        nameX, rowY + 2, nameMaxWidth, nameColor, hovered, entry.scrollTicks, false);
            }
            y += showCount * ITEM_ROW_HEIGHT + 6;
        }

        // 模组来源：名称足够短时与标签同行，过长时从下一行开始换行
        y = Math.max(y, this.layout.rightPageBottom() - MOD_SOURCE_TOP_OFFSET);
        Component modLabel = Component.translatable("screen.unsuspiciousblock.archaeology_journal.mod_source");
        UiTextMetrics.Measured labelText = this.metrics.measure(font, modLabel.getString());
        int labelWidth = labelText.width();
        int gap = this.metrics.measure(font, " ").width();
        int sourceWidth = this.metrics.measure(font, this.modSource).width();
        guiGraphics.drawString(font, labelText.text(), leftX, y, LABEL_COLOR, false);
        if (labelWidth + gap + sourceWidth <= contentWidth) {
            guiGraphics.drawString(font, this.modSource, leftX + labelWidth + gap, y, LABEL_COLOR, false);
        } else {
            int sourceY = y + font.lineHeight + 2;
            List<FormattedCharSequence> sourceLines = font.split(
                    Component.literal(this.modSource), contentWidth);
            for (int index = 0; index < sourceLines.size(); index++) {
                guiGraphics.drawString(font, sourceLines.get(index), leftX,
                        sourceY + index * (font.lineHeight + 2), LABEL_COLOR, false);
            }
        }
    }

    public int pageCount() {
        return this.pagination.pageCount();
    }

    public int getPage() {
        return this.pagination.getPage();
    }

    public void changePage(int delta) {
        this.pagination.changePage(delta);
    }

    public void setPage(int page) {
        this.pagination.setPage(page);
    }

    @Override
    public UiPointerHit hitTest(double x, double y) {
        int listY = listStartY(this.layout.rightPageY() + JournalLayout.INTRO_TOP
                + 14 + BAR_HEIGHT + 10);
        int maxVisibleItems = maxVisibleItems(listY);
        int visibleIndex = UiRowMetrics.fixedRowIndex(y - listY, ITEM_ROW_HEIGHT, ITEM_ROW_HEIGHT, maxVisibleItems);
        if (visibleIndex < 0) {
            return null;
        }
        UiRect bounds = itemRowBounds(listY + visibleIndex * ITEM_ROW_HEIGHT);
        int itemIndex = this.pagination.getPage() * maxVisibleItems + visibleIndex;
        if (!bounds.contains(x, y) || itemIndex >= this.unlockedItems.size()) {
            return null;
        }
        ItemStack stack = this.unlockedItems.get(itemIndex).item.stack();
        if (stack.isEmpty()) {
            return null;
        }
        return UiPointerHit.leaf(this, x, y).withRow(this, itemIndex, stack, bounds)
                .withPresentation((g, font, px, py) -> g.renderTooltip(font, stack, px, py));
    }

    @Override
    public boolean mousePressed(UiInputContext context) {
        if (context.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        pressed = itemTarget(context.hit());
        if (pressed == null) return false;
        context.scope().interaction().begin(this, UiInteractionSession.Source.POINTER, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        return true;
    }

    @Override
    public boolean mouseReleased(UiInputContext context) {
        ItemTarget original = pressed;
        if (original == null) return false;
        pressed = null;
        UiPointerHit hit = context.scope().content().hitTest(context.pointerX(), context.pointerY());
        if (original.equals(itemTarget(hit))) locateItem.accept(original.signature());
        return true;
    }

    @Override
    public void interactionEnded(UiInteractionSession.EndReason reason) {
        pressed = null;
    }

    private @Nullable ItemTarget itemTarget(@Nullable UiPointerHit hit) {
        if (hit == null || tableId == null) return null;
        int index = hit.rowIndex(this);
        return index < 0 ? null : new ItemTarget(tableId, unlockedItems.get(index).item.signature());
    }

    private UiRect itemRowBounds(int rowY) {
        return new UiRect(layout.rightPageX() + 8, rowY, layout.rightPageWidth() - 20, ITEM_ROW_HEIGHT);
    }

    private int maxVisibleItems(int listStartY) {
        return Math.max(1, (this.layout.rightPageBottom() - listStartY - FOOTER_HEIGHT) / ITEM_ROW_HEIGHT);
    }

    private int listStartY(int discoveredLabelY) {
        return discoveredLabelY + 14;
    }

    private int computePageCount() {
        if (this.unlockedItems.isEmpty()) {
            return 1;
        }
        int listStartY = listStartY(this.layout.rightPageY() + JournalLayout.INTRO_TOP + 14 + BAR_HEIGHT + 10);
        int maxVisibleItems = maxVisibleItems(listStartY);
        return Math.max(1, (this.unlockedItems.size() + maxVisibleItems - 1) / maxVisibleItems);
    }

    private static String formatCount(int count) {
        return "×" + count;
    }

    private static final class DiscoveredItemEntry {
        private final IntroItem item;
        private final boolean highlighted;
        private int scrollTicks;
        private boolean wasHovered;

        private DiscoveredItemEntry(IntroItem item) {
            this.item = item;
            this.highlighted = item.highlighted();
        }
    }

    /**
     * Intro 列表使用的轻量物品引用，记录值来自当前选中表。
     */
    public record IntroItem(ResourceLocation id, Component displayName, LootResultSignature signature,
                            boolean unlocked, int count, boolean highlighted) {
        public ItemStack stack() {
            return previewStack(id, signature);
        }

        /** 介绍与子表预览使用相同的签名图标。 */
        public static ItemStack previewStack(ResourceLocation id, LootResultSignature signature) {
            ItemStack preview = JournalClientConnection.previewSignature(signature);
            if (!preview.isEmpty()) return preview;
            return new ItemStack(BuiltInRegistries.ITEM.getOptional(id).orElse(Items.BARRIER));
        }
    }
}
