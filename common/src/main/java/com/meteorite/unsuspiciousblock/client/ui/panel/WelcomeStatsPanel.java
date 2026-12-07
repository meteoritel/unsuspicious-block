package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInteractionSession;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiGridMetrics;
import com.meteorite.meteosuikit.api.layout.UiLayoutNode;
import com.meteorite.meteosuikit.api.layout.UiLayoutSource;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.ClientLootTableLanguageStore;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalFormatHelper;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Preview;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import com.meteorite.unsuspiciousblock.core.world.GameTimeFormatHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 考古笔记分类首页的信息面板，负责汇总并渲染玩家统计与最近发现。
 */
public final class WelcomeStatsPanel implements UiInteractionSession.Target, UiLayoutSource {
    // 与语义色表同值，直接引用以消除重复字面量（值未变）
    private static final int TITLE_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().title();
    // 次要标签：原字面量 0x8A7358 在书页底色 #E8DCBC 上只有 3.29:1，改引语义色表的 LABEL（5.03:1）。
    private static final int LABEL_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().label();
    private static final int VALUE_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().body();
    private static final int SEPARATOR_COLOR = JournalPalette.SEPARATOR;
    private static final int COLUMN_GAP = 8;
    private static final int ITEM_SIZE = 16;
    private static final int ITEM_GAP = 4;
    private static final int SLOT_BORDER = 1;
    private static final int SEPARATOR_BOTTOM_OFFSET = 38;
    private static final int SEPARATOR_CLEARANCE = 2;

    private final Predicate<ResourceLocation> hasCatalogTable;
    private final Consumer<Preview> openRecord;
    private final BiConsumer<ResourceLocation, LootResultSignature> locateItem;
    private JournalBookBackground.BookLayout layout;
    private long lastConnectionEpoch = Long.MIN_VALUE;
    private long lastLogRevision = Long.MIN_VALUE;
    private long lastNameRevision = Long.MIN_VALUE;
    private long lifetimeEntries;
    private int currentEntries;
    private int notedEntries;
    private @Nullable Preview latest;
    private Component latestRecordText = Component.translatable(
            "screen.unsuspiciousblock.archaeology_journal.welcome.none");
    private List<LatestItem> latestItems = List.of();
    private @Nullable NavigationTarget pressed;

    private record LatestItem(LootResultSignature signature, ItemStack stack) {}

    private record NavigationTarget(Preview record, @Nullable LootResultSignature item) {}

    /** 目录决定入口是否可用，根界面负责提交记录和物品导航。 */
    public WelcomeStatsPanel(JournalBookBackground.BookLayout layout, Predicate<ResourceLocation> hasCatalogTable,
                             Consumer<Preview> openRecord, BiConsumer<ResourceLocation, LootResultSignature> locateItem) {
        this.layout = layout;
        this.hasCatalogTable = hasCatalogTable;
        this.openRecord = openRecord;
        this.locateItem = locateItem;
    }

    public void applyLayout(JournalBookBackground.BookLayout layout) { this.layout = layout; }

    /** 按当前书页命中状态绘制统计和可用入口。 */
    public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        refreshSnapshot();
        UiPointer pagePointer = pointer.forTarget(this);
        boolean canNavigate = canNavigate();

        int pageX = this.layout.rightPageX();
        int pageRight = this.layout.rightPageRight();
        int titleX = pageX + 8;
        int titleWidth = this.layout.rightPageWidth() - 16;
        int titleY = this.layout.rightPageY() + 18;
        drawCenteredTrimmed(graphics, font,
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.welcome.title"),
                titleX, titleY, titleWidth, TITLE_COLOR);

        int separatorLeft = pageX + 14;
        int separatorRight = pageRight - 14;
        int firstSeparatorY = titleY + font.lineHeight + 8;
        graphics.fill(separatorLeft, firstSeparatorY, separatorRight, firstSeparatorY + 1, SEPARATOR_COLOR);

        int contentX = pageX + 12;
        int contentWidth = this.layout.rightPageWidth() - 24;
        int columnWidth = (contentWidth - COLUMN_GAP) / 2;
        int rightColumnX = contentX + columnWidth + COLUMN_GAP;
        int firstRowY = firstSeparatorY + 10;

        drawMetricCard(graphics, font, contentX, firstRowY, columnWidth,
                "screen.unsuspiciousblock.archaeology_journal.welcome.stat.lifetime_entries",
                Long.toString(this.lifetimeEntries));
        drawMetricCard(graphics, font, rightColumnX, firstRowY, columnWidth,
                "screen.unsuspiciousblock.archaeology_journal.welcome.stat.chest_opens",
                Long.toString(JournalClientConnection.log().totals().containers()));
        drawMetricCard(graphics, font, contentX, firstRowY + 20, columnWidth,
                "screen.unsuspiciousblock.archaeology_journal.welcome.stat.current_entries",
                Integer.toString(this.currentEntries));
        drawMetricCard(graphics, font, rightColumnX, firstRowY + 20, columnWidth,
                "screen.unsuspiciousblock.archaeology_journal.welcome.stat.noted_entries",
                Integer.toString(this.notedEntries));

        UiRect recent = recentBounds(font);
        if (canNavigate && pagePointer.contains(recent)) {
            graphics.fill(recent.x(), recent.y(), recent.right(), recent.bottom(), JournalPalette.CARD_SUBTLE_HOVER);
        }
        Component recentLabel = Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.welcome.latest_record");
        graphics.drawString(font, recentLabel.getString(), contentX, recent.y(), LABEL_COLOR, false);
        int recordValY = recent.y() + font.lineHeight + 2;
        String valText = TextScroll.trimToWidth(font, this.latestRecordText.getString(), contentWidth, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, valText, contentX, recordValY, VALUE_COLOR, false);

        int discoveryY = discoveryY(font);
        Component discoveryLabel = Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.welcome.latest_discovery");
        UiGridMetrics grid = itemGrid();
        int visibleCount = visibleItemCount(grid, font);
        int hiddenCount = Math.max(0, this.latestItems.size() - visibleCount);
        UiRect overflow = hiddenCount > 0 ? overflowBounds(font, hiddenCount, discoveryY) : null;
        int labelMaxWidth = overflow == null ? contentWidth : Math.max(0, overflow.x() - contentX - 4);
        graphics.drawString(font, TextScroll.trimToWidth(font, discoveryLabel.getString(), labelMaxWidth, TextScroll.DEFAULT_ELLIPSIS),
                contentX, discoveryY, LABEL_COLOR, false);
        if (overflow != null) {
            boolean overflowHovered = canNavigate && pagePointer.contains(overflow);
            if (overflowHovered) {
                graphics.fill(overflow.x(), overflow.y(), overflow.right(), overflow.bottom(),
                        JournalPalette.CARD_SUBTLE_HOVER);
            }
            graphics.drawString(font, moreItemsText(hiddenCount), overflow.x() + 2, discoveryY,
                    overflowHovered ? UnsuspiciousUiTheme.PARCHMENT.textScheme().title() : LABEL_COLOR, false);
        }
        int itemsY = discoveryY + 14;
        if (this.latestItems.isEmpty()) {
            graphics.drawString(font,
                    Component.translatable("screen.unsuspiciousblock.archaeology_journal.welcome.none"),
                    contentX, itemsY + 4, VALUE_COLOR, false);
        } else {
            for (int index = 0; index < visibleCount; index++) {
                UiRect cell = itemBounds(grid, index, font);
                JournalPalette.drawSlot(graphics, cell.x() - 1, cell.y() - 1, ITEM_SIZE + 2,
                        canNavigate && pagePointer.contains(cell));
                new UiIcon.Item(latestItems.get(index).stack()).render(graphics, cell.x(), cell.y());
            }
        }

        int secondSeparatorY = secondSeparatorY();
        graphics.fill(separatorLeft, secondSeparatorY, separatorRight, secondSeparatorY + 1, SEPARATOR_COLOR);
    }

    private int recentY(Font font) {
        return layout.rightPageY() + 85 + font.lineHeight;
    }

    private UiRect recentBounds(Font font) {
        return new UiRect(layout.rightPageX() + 12, recentY(font), layout.rightPageWidth() - 24, font.lineHeight * 2 + 4);
    }

    private int discoveryY(Font font) {
        return recentY(font) + font.lineHeight * 2 + 10;
    }

    private int secondSeparatorY() {
        return this.layout.rightPageBottom() - SEPARATOR_BOTTOM_OFFSET;
    }

    private UiGridMetrics itemGrid() {
        return new UiGridMetrics(Math.max(1, (layout.rightPageWidth() - 24) / (ITEM_SIZE + ITEM_GAP)), ITEM_SIZE, ITEM_SIZE, ITEM_GAP, 4);
    }

    // 结合底部横线纵坐标与槽位外框下沿限制行数，避免物品过多时下溢遮挡外链按钮。
    private int visibleItemCount(UiGridMetrics grid, Font font) {
        if (this.latestItems.isEmpty()) {
            return 0;
        }
        int firstRowY = discoveryY(font) + 14;
        int maxSlotBottom = secondSeparatorY() - SEPARATOR_CLEARANCE;
        int slotHeightWithBorder = ITEM_SIZE + SLOT_BORDER;
        if (maxSlotBottom < firstRowY + slotHeightWithBorder) {
            return 0;
        }
        int maxRows = 1 + (maxSlotBottom - (firstRowY + slotHeightWithBorder)) / (ITEM_SIZE + ITEM_GAP);
        return Math.min(this.latestItems.size(), maxRows * grid.columns());
    }

    private static Component moreItemsText(int hiddenCount) {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.welcome.more_items", hiddenCount);
    }

    private UiRect overflowBounds(Font font, int hiddenCount, int discoveryY) {
        int textWidth = font.width(moreItemsText(hiddenCount));
        int right = layout.rightPageX() + layout.rightPageWidth() - 12;
        return new UiRect(right - textWidth - 4, discoveryY - 1, textWidth + 4, font.lineHeight + 2);
    }

    private UiRect itemBounds(UiGridMetrics grid, int index, Font font) {
        UiRect cell = grid.cellBounds(index);
        return new UiRect(layout.rightPageX() + 12 + cell.x(), discoveryY(font) + 14 + cell.y(), ITEM_SIZE, ITEM_SIZE);
    }

    /**
     * 导出与物品命中共用的格子位置。
     */
    @Override
    public List<UiLayoutNode> layoutNodes() {
        refreshSnapshot();
        Font font = Minecraft.getInstance().font;
        UiGridMetrics grid = itemGrid();
        int visibleCount = visibleItemCount(grid, font);
        List<UiLayoutNode> items = new ArrayList<>();
        for (int index = 0; index < visibleCount; index++) {
            UiRect cell = itemBounds(grid, index, font);
            items.add(new UiLayoutNode(UiLayoutNode.Kind.ROW, cell, latestItems.get(index).stack().getHoverName(),
                    0, 0, true, true, List.of()));
        }
        int hiddenCount = Math.max(0, this.latestItems.size() - visibleCount);
        if (hiddenCount > 0) {
            UiRect overflow = overflowBounds(font, hiddenCount, discoveryY(font));
            items.add(new UiLayoutNode(UiLayoutNode.Kind.CONTROL, overflow, moreItemsText(hiddenCount),
                    0, 0, canNavigate(), true, List.of()).identified("journal/welcome/more_items", this));
        }
        UiRect page = new UiRect(layout.rightPageX(), layout.rightPageY(), layout.rightPageWidth(),
                layout.rightPageBottom() - layout.rightPageY());
        return List.of(new UiLayoutNode(UiLayoutNode.Kind.FRAME, page, Component.empty(), 0, 0,
                true, true, items, "journal/welcome", page, this));
    }

    @Override
    public UiPointerHit hitTest(double x, double y) {
        refreshSnapshot();
        Font font = Minecraft.getInstance().font;
        UiGridMetrics grid = itemGrid();
        int visibleCount = visibleItemCount(grid, font);
        for (int index = 0; index < visibleCount; index++) {
            UiRect bounds = itemBounds(grid, index, font);
            if (bounds.contains(x, y)) {
                ItemStack stack = latestItems.get(index).stack();
                return UiPointerHit.leaf(this, x, y).withRow(this, index, stack, bounds)
                        .withPresentation((graphics, textFont, px, py) -> graphics.renderTooltip(textFont, stack, px, py));
            }
        }
        int hiddenCount = Math.max(0, this.latestItems.size() - visibleCount);
        if (hiddenCount > 0) {
            UiRect overflow = overflowBounds(font, hiddenCount, discoveryY(font));
            if (overflow.contains(x, y)) {
                List<Component> lines = new ArrayList<>();
                lines.add(Component.translatable(
                        "screen.unsuspiciousblock.archaeology_journal.welcome.more_items_tooltip",
                        hiddenCount, this.latestItems.size()).withStyle(TooltipBuilder.BODY));
                if (canNavigate()) {
                    lines.add(Component.translatable(
                            "screen.unsuspiciousblock.archaeology_journal.welcome.open_record").withStyle(TooltipBuilder.HINT));
                }
                return JournalRichTooltip.attachText(UiPointerHit.leaf(this, x, y).withTextTooltip(lines, overflow), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
            }
        }
        UiRect recent = recentBounds(font);
        if (!recent.contains(x, y)) {
            return null;
        }
        Component title = latestRecordText.copy().withStyle(TooltipBuilder.BODY);
        List<Component> lines = canNavigate() ? List.of(title, Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.welcome.open_record").withStyle(TooltipBuilder.HINT))
                : List.of(title);
        return JournalRichTooltip.attachText(UiPointerHit.leaf(this, x, y).withTextTooltip(lines, recent), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    @Override
    public boolean mousePressed(UiInputContext context) {
        if (context.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        pressed = navigationTarget(context.hit());
        if (pressed == null) return false;
        context.scope().interaction().begin(this, UiInteractionSession.Source.POINTER, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        return true;
    }

    @Override
    public boolean mouseReleased(UiInputContext context) {
        NavigationTarget original = pressed;
        if (original == null) return false;
        pressed = null;
        UiPointerHit hit = context.scope().content().hitTest(context.pointerX(), context.pointerY());
        if (original.equals(navigationTarget(hit))) {
            if (original.item() == null) openRecord.accept(original.record());
            else locateItem.accept(original.record().tableId(), original.item());
        }
        return true;
    }

    @Override
    public void interactionEnded(UiInteractionSession.EndReason reason) {
        pressed = null;
    }

    private @Nullable NavigationTarget navigationTarget(@Nullable UiPointerHit hit) {
        if (hit == null || !hit.owns(this) || !canNavigate()) return null;
        int row = hit.rowIndex(this);
        return new NavigationTarget(latest, row < 0 ? null : latestItems.get(row).signature());
    }

    private boolean canNavigate() {
        return latest != null && hasCatalogTable.test(latest.tableId());
    }

    private void refreshSnapshot() {
        long epoch = JournalClientConnection.epoch();
        long logRevision = JournalClientConnection.log().summaryRevision();
        long nameRevision = ClientLootTableLanguageStore.revision();
        if (epoch == this.lastConnectionEpoch && logRevision == this.lastLogRevision && nameRevision == this.lastNameRevision) {
            return;
        }

        var totals = JournalClientConnection.log().totals();
        this.lifetimeEntries = totals.archaeology();
        this.currentEntries = totals.count();
        this.notedEntries = totals.noted();
        this.latest = totals.latest();
        if (latest == null) {
            this.latestRecordText = Component.translatable(
                    "screen.unsuspiciousblock.archaeology_journal.welcome.none");
            this.latestItems = List.of();
        } else {
            int day = GameTimeFormatHelper.fromTime(
                    latest.updated().gameTime(), latest.updated().dayTime()).day();
            Component tableName = ClientLootTableLanguageStore.displayName(latest.tableId());
            this.latestRecordText = Component.translatable(
                    "screen.unsuspiciousblock.archaeology_journal.welcome.latest_record_value", day, tableName);
            List<LatestItem> items = new ArrayList<>();
            for (var loot : JournalFormatHelper.sortedLootEntries(latest.loot())) {
                LootResultSignature signature = LootResultSignature.fromStoredKey(loot.getKey());
                int count = loot.getValue();
                if (signature == null || count <= 0) continue;
                ItemStack stack = JournalClientConnection.previewSignature(signature);
                if (stack.isEmpty()) continue;
                items.add(new LatestItem(signature, stack.copyWithCount(Math.min(count, stack.getMaxStackSize()))));
            }
            this.latestItems = List.copyOf(items);
        }

        this.lastConnectionEpoch = epoch;
        this.lastLogRevision = logRevision;
        this.lastNameRevision = nameRevision;
    }

    private static void drawMetricCard(GuiGraphics graphics, Font font, int x, int y, int width,
                                       String labelKey, String value) {
        JournalPalette.drawStatPill(graphics, x - 2, y - 3, width + 4, font.lineHeight + 6, false);
        Component label = Component.translatable(labelKey);
        int valueWidth = font.width(value);
        int labelWidth = Math.max(0, width - valueWidth - 4);
        String labelText = TextScroll.trimToWidth(font, label.getString(), labelWidth, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, labelText, x + 1, y, LABEL_COLOR, false);
        graphics.drawString(font, value, x + width - valueWidth - 1, y, UnsuspiciousUiTheme.PARCHMENT.textScheme().title(), false);
    }


    private static void drawCenteredTrimmed(GuiGraphics graphics, Font font, Component text,
                                            int x, int y, int width, int color) {
        String rendered = TextScroll.trimToWidth(font, text.getString(), width, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, rendered, x + (width - font.width(rendered)) / 2, y, color, false);
    }
}
