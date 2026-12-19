package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiFlowLayout;
import com.meteorite.meteosuikit.api.layout.UiGridMetrics;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiPixelShapes;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.ClientLootTableLanguageStore;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalFormatHelper;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalMirror;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalControls;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState.TableProgress;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Preview;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Totals;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import com.meteorite.unsuspiciousblock.core.world.GameTimeFormatHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 考古笔记分类首页的信息面板，负责汇总并渲染来源统计胶囊与最近发现卡片。
 */
public final class WelcomeStatsPanel implements UiInputContainer {
    private static final int TITLE_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().title();
    private static final int LABEL_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().label();
    private static final int VALUE_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().body();
    private static final int SEPARATOR_COLOR = JournalPalette.SEPARATOR;

    private static final int PAGE_PADDING_X = 10;
    private static final int TITLE_Y_OFFSET = 14;
    private static final int STATS_TOP_GAP = 6;
    private static final int SECTION_GAP = 7;
    private static final int FOOTER_LINE_BOTTOM_OFFSET = 34;
    private static final int FOOTER_CLEARANCE = 6;

    private static final int PILL_HEIGHT = 16;
    private static final int PILL_GAP = 4;
    private static final int PILL_PAD_LEFT = 4;
    private static final int PILL_PAD_RIGHT = 5;
    private static final int PILL_ICON_SIZE = 12;
    private static final int PILL_ICON_GAP = 3;

    private static final int CARD_PAD = 6;
    private static final int ITEM_SIZE = 16;
    private static final int ITEM_GAP = 4;
    private static final int SLOT_BORDER = 1;
    private static final int OVERFLOW_PAD_X = 3;

    private static final String WELCOME = "screen.unsuspiciousblock.archaeology_journal.welcome.";
    private static final int ART_WIDTH = 144;
    private static final int ART_HEIGHT = 54;
    private static final UiIcon FIRST_VISIT = new UiIcon.Sprite(ResourceLocation.fromNamespaceAndPath(
            Constants.MOD_ID, "textures/gui/journal_welcome.png"), 0, 0, ART_WIDTH, ART_HEIGHT, ART_WIDTH, ART_HEIGHT);

    private final Predicate<ResourceLocation> canOpenTable;
    private final Consumer<Preview> openRecord;
    private final BiConsumer<ResourceLocation, LootResultSignature> locateItem;
    private final UiControlGroup controls = new UiControlGroup();

    private JournalBookBackground.BookLayout layout;
    private long lastConnectionEpoch = Long.MIN_VALUE;
    private long lastLogRevision = Long.MIN_VALUE;
    private long lastNameRevision = Long.MIN_VALUE;
    private long lastProgressRevision = Long.MIN_VALUE;
    private long lastProjectionRevision = Long.MIN_VALUE;
    private int lastLineHeight = -1;
    private JournalMirror.Status summaryStatus;
    private Language language;
    private boolean firstVisit;
    private boolean controlsDirty = true;
    private boolean statLayoutDirty = true;
    private boolean navigationAvailable;

    private List<StatPill> statPills = List.of();
    private List<UiRect> statBounds = List.of();
    private int statsBottomY;
    private Component latestTime = Component.empty();
    private @Nullable Preview latest;
    private Component latestRecordText = Component.translatable(WELCOME + "none");
    private List<LatestItem> latestItems = List.of();

    private record StatPill(Component label, ItemStack icon, String countText) {}

    private record LatestItem(LootResultSignature signature, ItemStack stack) {}

    private record CardMetrics(int x, int y, int width, int innerX, int innerWidth,
                               int headerY, int dividerY, UiRect recordBounds,
                               int discoveryY, int gridX, int gridY, UiGridMetrics grid,
                               int visibleCount, int hiddenCount, int height) {}

    /** 目录决定入口是否可用，根界面负责提交记录和物品导航。 */
    public WelcomeStatsPanel(JournalBookBackground.BookLayout layout, Predicate<ResourceLocation> canOpenTable,
                             Consumer<Preview> openRecord, BiConsumer<ResourceLocation, LootResultSignature> locateItem) {
        this.layout = layout;
        this.canOpenTable = canOpenTable;
        this.openRecord = openRecord;
        this.locateItem = locateItem;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT_HOTSPOTS);
    }

    /** 按书页重新安排统计胶囊、卡片和最近记录。 */
    public void applyLayout(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controlsDirty = true;
        statLayoutDirty = true;
    }

    @Override
    public UiChildren<UiControl> inputChildren() {
        return controls.inputChildren();
    }

    /** 记录、语言、字体或视口变化时更新同一批鼠标与键盘目标。 */
    public void prepareUi(Font font) {
        refreshSnapshot();
        ensureStatLayout(font);
        boolean canNavigate = canNavigate();
        if (!controlsDirty && navigationAvailable == canNavigate && lastLineHeight == font.lineHeight) {
            return;
        }
        lastLineHeight = font.lineHeight;
        navigationAvailable = canNavigate;
        controlsDirty = false;
        controls.beginUpdate();
        if (canNavigate) {
            var record = Objects.requireNonNull(latest);
            CardMetrics card = cardMetrics(font);
            addTarget("record", font, card.recordBounds(), latestRecordText, () -> openRecord.accept(record));
            if (card.hiddenCount() > 0) {
                addTarget("more_items", font, overflowBounds(font, card),
                        moreItemsText(card.hiddenCount()), () -> openRecord.accept(record));
            }
            for (int index = 0; index < card.visibleCount(); index++) {
                var item = latestItems.get(index);
                addTarget("item/" + item.signature().toStoredKey(), font, itemBounds(card, index),
                        item.stack().getHoverName(), () -> locateItem.accept(record.tableId(), item.signature()));
            }
        }
        JournalControls.finishRows(controls);
    }

    private void addTarget(String id, Font font, UiRect rect, Component label, Runnable navigate) {
        var target = controls.obtain(id);
        target.setLayoutKey("journal/welcome/" + id);
        target.setBounds(rect.x(), rect.y(), rect.width(), rect.height());
        UiControls.configureIcon(target, font, null, List.of(label), navigate::run);
        target.setAccessibleName(label);
    }

    /** 按当前书页命中状态绘制统计胶囊与最近发现卡片。 */
    public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        UiPointer pagePointer = pointer.forTarget(this);
        boolean canNavigate = canNavigate();
        ensureStatLayout(font);

        int contentX = contentX();
        int contentWidth = contentWidth();
        int titleY = layout.rightPageY() + TITLE_Y_OFFSET;
        drawCenteredTrimmed(graphics, font, Component.translatable(WELCOME + "title"),
                contentX, titleY, contentWidth);

        int firstSeparatorY = firstSeparatorY(font);
        graphics.fill(contentX + 2, firstSeparatorY, contentX + contentWidth - 2, firstSeparatorY + 1, SEPARATOR_COLOR);

        if (summaryStatus != JournalMirror.Status.READY) {
            drawCenteredTrimmed(graphics, font, Component.translatable(summaryStatus == JournalMirror.Status.FAILED
                    ? "screen.unsuspiciousblock.archaeology_journal.log_load_failed" : WELCOME + "loading"),
                    contentX, firstSeparatorY + 44, contentWidth);
            return;
        }

        int footerLineY = footerLineY();
        graphics.fill(contentX + 2, footerLineY, contentX + contentWidth - 2, footerLineY + 1, SEPARATOR_COLOR);

        if (firstVisit) {
            renderGuide(graphics, font, firstSeparatorY, contentX, contentWidth);
            return;
        }

        renderStatPills(graphics, font, pagePointer);

        CardMetrics card = cardMetrics(font);
        if (latest == null) {
            drawCenteredLines(graphics, font, latestRecordText, contentX, card.y() + 26, contentWidth);
            return;
        }

        renderLatestCard(graphics, font, pagePointer, card, canNavigate);
        controls.render(graphics, font, pointer);
    }

    private void renderStatPills(GuiGraphics graphics, Font font, UiPointer pagePointer) {
        float scale = PILL_ICON_SIZE / 16f;
        int textOffsetY = (PILL_HEIGHT - font.lineHeight) / 2 + 1;
        for (int index = 0; index < statPills.size(); index++) {
            StatPill pill = statPills.get(index);
            UiRect rect = statBounds.get(index);
            boolean hovered = pagePointer.contains(rect);
            JournalPalette.drawStatPill(graphics, rect.x(), rect.y(), rect.width(), rect.height(), hovered);
            int iconX = rect.x() + PILL_PAD_LEFT;
            int iconY = rect.y() + (PILL_HEIGHT - PILL_ICON_SIZE) / 2;
            UiRect iconRect = new UiRect(iconX, iconY, PILL_ICON_SIZE, PILL_ICON_SIZE);
            UiRenderLayers.item(graphics, iconRect, local -> {
                local.pose().pushPose();
                try {
                    local.pose().translate(iconX, iconY, 0);
                    local.pose().scale(scale, scale, 1);
                    local.renderItem(pill.icon(), 0, 0);
                } finally {
                    local.pose().popPose();
                }
            });
            int textX = iconX + PILL_ICON_SIZE + PILL_ICON_GAP;
            int textMaxW = Math.max(0, rect.right() - PILL_PAD_RIGHT - textX);
            String rendered = TextScroll.trimToWidth(font, pill.countText(), textMaxW, TextScroll.DEFAULT_ELLIPSIS);
            graphics.drawString(font, rendered, textX, rect.y() + textOffsetY, hovered ? TITLE_COLOR : VALUE_COLOR, false);
        }
    }

    private void renderLatestCard(GuiGraphics graphics, Font font, UiPointer pagePointer,
                                  CardMetrics card, boolean canNavigate) {
        UiAtlas.STAT_PILL_SUBTLE.render(graphics, new UiRect(card.x(), card.y(), card.width(), card.height()));
        graphics.drawString(font, Component.translatable(WELCOME + "latest_record"),
                card.innerX(), card.headerY(), LABEL_COLOR, false);
        graphics.fill(card.innerX(), card.dividerY(), card.innerX() + card.innerWidth(), card.dividerY() + 1,
                SEPARATOR_COLOR);

        UiRect recent = card.recordBounds();
        if (canNavigate && pagePointer.contains(recent)) {
            UiPixelShapes.drawTagChip(graphics, recent, JournalPalette.CARD_SUBTLE_HOVER);
        }
        String name = TextScroll.trimToWidth(font, latestRecordText.getString(), recent.width() - 4, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, name, recent.x() + 2, recent.y() + 2, VALUE_COLOR, false);
        String time = TextScroll.trimToWidth(font, latestTime.getString(), recent.width() - 4, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, time, recent.x() + 2, recent.y() + font.lineHeight + 4, LABEL_COLOR, false);

        if (latestItems.isEmpty()) {
            return;
        }
        Component discoveryLabel = Component.translatable(WELCOME + "latest_discovery");
        UiRect overflow = card.hiddenCount() > 0 ? overflowBounds(font, card) : null;
        int labelMaxWidth = overflow == null ? card.innerWidth() : Math.max(0, overflow.x() - card.innerX() - 4);
        graphics.drawString(font,
                TextScroll.trimToWidth(font, discoveryLabel.getString(), labelMaxWidth, TextScroll.DEFAULT_ELLIPSIS),
                card.innerX(), card.discoveryY(), LABEL_COLOR, false);
        if (overflow != null) {
            boolean overflowHovered = canNavigate && pagePointer.contains(overflow);
            UiPixelShapes.drawTagChip(graphics, overflow,
                    overflowHovered ? JournalPalette.NOTE_BANNER_BG : JournalPalette.CHIP_BG,
                    overflowHovered ? JournalPalette.BORDER_WARM : JournalPalette.CHIP_BORDER);
            graphics.drawString(font, moreItemsText(card.hiddenCount()),
                    overflow.x() + OVERFLOW_PAD_X, card.discoveryY(),
                    overflowHovered ? TITLE_COLOR : LABEL_COLOR, false);
        }
        for (int index = 0; index < card.visibleCount(); index++) {
            UiRect cell = itemBounds(card, index);
            JournalPalette.drawSlot(graphics, cell.x() - 1, cell.y() - 1, ITEM_SIZE + 2,
                    canNavigate && pagePointer.contains(cell));
            new UiIcon.Item(latestItems.get(index).stack()).render(graphics, cell.x(), cell.y());
        }
    }

    private void renderGuide(GuiGraphics graphics, Font font, int top, int left, int width) {
        FIRST_VISIT.render(graphics, left + (width - ART_WIDTH) / 2, top + 10);
        int y = top + ART_HEIGHT + 18;
        drawCenteredLines(graphics, font, Component.translatable(WELCOME + "explore"), left, y, width);
    }

    private static void drawCenteredLines(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        for (var line : font.split(text, width)) {
            graphics.drawString(font, line, x + (width - font.width(line)) / 2, y, LABEL_COLOR, false);
            y += font.lineHeight + 2;
        }
    }

    private int contentX() {
        return layout.rightPageX() + PAGE_PADDING_X;
    }

    private int contentWidth() {
        return layout.rightPageWidth() - PAGE_PADDING_X * 2;
    }

    private int firstSeparatorY(Font font) {
        return layout.rightPageY() + TITLE_Y_OFFSET + font.lineHeight + 4;
    }

    private int footerLineY() {
        return layout.rightPageBottom() - FOOTER_LINE_BOTTOM_OFFSET;
    }

    private void ensureStatLayout(Font font) {
        if (!statLayoutDirty && lastLineHeight == font.lineHeight) {
            return;
        }
        statLayoutDirty = false;
        int statsY = firstSeparatorY(font) + STATS_TOP_GAP;
        int contentX = contentX();
        int contentWidth = contentWidth();
        if (statPills.isEmpty()) {
            statBounds = List.of();
            statsBottomY = statsY;
            return;
        }
        int[] widths = new int[statPills.size()];
        for (int index = 0; index < statPills.size(); index++) {
            int rawWidth = PILL_PAD_LEFT + PILL_ICON_SIZE + PILL_ICON_GAP
                    + font.width(statPills.get(index).countText()) + PILL_PAD_RIGHT;
            widths[index] = Math.min(contentWidth, rawWidth);
        }
        UiFlowLayout.Wrap wrap = UiFlowLayout.wrap(widths, contentWidth, PILL_GAP, PILL_HEIGHT);
        List<UiRect> placed = new ArrayList<>(statPills.size());
        int rowStart = 0;
        while (rowStart < statPills.size()) {
            int rowY = wrap.bounds(rowStart).y();
            int rowEnd = rowStart;
            int rowWidth = 0;
            while (rowEnd < statPills.size() && wrap.bounds(rowEnd).y() == rowY) {
                rowWidth = Math.max(rowWidth, wrap.bounds(rowEnd).right());
                rowEnd++;
            }
            int offsetX = contentX + (contentWidth - rowWidth) / 2;
            for (int index = rowStart; index < rowEnd; index++) {
                UiRect rel = wrap.bounds(index);
                placed.add(new UiRect(offsetX + rel.x(), statsY + rel.y(), rel.width(), rel.height()));
            }
            rowStart = rowEnd;
        }
        statBounds = List.copyOf(placed);
        statsBottomY = statsY + wrap.height();
    }

    private CardMetrics cardMetrics(Font font) {
        int cardX = contentX();
        int cardWidth = contentWidth();
        int cardY = statsBottomY + SECTION_GAP;
        int innerX = cardX + CARD_PAD;
        int innerWidth = cardWidth - CARD_PAD * 2;
        int headerY = cardY + CARD_PAD;
        int dividerY = headerY + font.lineHeight + 2;
        int recordY = dividerY + 4;
        int recordHeight = font.lineHeight * 2 + 5;
        UiRect recordBounds = new UiRect(innerX - 2, recordY, innerWidth + 4, recordHeight);
        int discoveryY = recordY + recordHeight + 4;
        int gridY = discoveryY + font.lineHeight + 3;

        int columns = Math.max(1, (innerWidth + ITEM_GAP) / (ITEM_SIZE + ITEM_GAP));
        UiGridMetrics grid = new UiGridMetrics(columns, ITEM_SIZE, ITEM_SIZE, ITEM_GAP, ITEM_GAP);
        int gridWidth = columns * ITEM_SIZE + (columns - 1) * ITEM_GAP;
        int gridX = innerX + (innerWidth - gridWidth) / 2;

        int maxCardBottom = footerLineY() - FOOTER_CLEARANCE;
        int maxSlotBottom = maxCardBottom - CARD_PAD - SLOT_BORDER;
        int visibleCount = visibleItemCount(grid.columns(), gridY, maxSlotBottom);
        int hiddenCount = Math.max(0, latestItems.size() - visibleCount);

        int bottomY;
        if (latestItems.isEmpty()) {
            bottomY = recordY + recordHeight + CARD_PAD;
        } else if (visibleCount == 0) {
            bottomY = discoveryY + font.lineHeight + CARD_PAD;
        } else {
            int rows = (visibleCount - 1) / grid.columns() + 1;
            bottomY = gridY + rows * ITEM_SIZE + (rows - 1) * ITEM_GAP + SLOT_BORDER + CARD_PAD;
        }
        return new CardMetrics(cardX, cardY, cardWidth, innerX, innerWidth,
                headerY, dividerY, recordBounds, discoveryY, gridX, gridY, grid,
                visibleCount, hiddenCount, Math.max(0, bottomY - cardY));
    }

    // 结合页脚分隔线纵坐标与槽位外框下沿限制行数，避免物品过多时下溢遮挡外链按钮。
    private int visibleItemCount(int columns, int firstRowY, int maxSlotBottom) {
        if (latestItems.isEmpty()) {
            return 0;
        }
        int slotHeightWithBorder = ITEM_SIZE + SLOT_BORDER;
        if (maxSlotBottom < firstRowY + slotHeightWithBorder) {
            return 0;
        }
        int maxRows = 1 + (maxSlotBottom - (firstRowY + slotHeightWithBorder)) / (ITEM_SIZE + ITEM_GAP);
        return Math.min(latestItems.size(), maxRows * columns);
    }

    private static Component moreItemsText(int hiddenCount) {
        return Component.translatable(WELCOME + "more_items", hiddenCount);
    }

    private static UiRect overflowBounds(Font font, CardMetrics card) {
        int chipWidth = font.width(moreItemsText(card.hiddenCount())) + OVERFLOW_PAD_X * 2;
        int right = card.innerX() + card.innerWidth();
        return new UiRect(right - chipWidth, card.discoveryY() - 1, chipWidth, font.lineHeight + 2);
    }

    private static UiRect itemBounds(CardMetrics card, int index) {
        UiRect cell = card.grid().cellBounds(index);
        return new UiRect(card.gridX() + cell.x(), card.gridY() + cell.y(), ITEM_SIZE, ITEM_SIZE);
    }

    /**
     * 导出与胶囊、物品及最近记录命中共用的位置。
     */
    @Override
    public UiPointerHit hitTest(double x, double y) {
        if (summaryStatus != JournalMirror.Status.READY || firstVisit) {
            return null;
        }
        UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
        if (hit == null) {
            hit = UiPointerHit.leaf(this, x, y);
        }
        Font font = Minecraft.getInstance().font;
        ensureStatLayout(font);
        for (int index = 0; index < statPills.size(); index++) {
            UiRect rect = statBounds.get(index);
            if (rect.contains(x, y)) {
                StatPill pill = statPills.get(index);
                List<Component> lines = List.of(
                        pill.label().copy().withStyle(TooltipBuilder.TITLE),
                        Component.translatable(WELCOME + "stat_tooltip",
                                Component.literal(pill.countText()).withStyle(TooltipBuilder.BODY))
                                .withStyle(TooltipBuilder.LABEL)
                );
                return JournalRichTooltip.attachText(hit.withTextTooltip(lines, rect), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
            }
        }
        if (latest == null) {
            return null;
        }
        CardMetrics card = cardMetrics(font);
        for (int index = 0; index < card.visibleCount(); index++) {
            UiRect bounds = itemBounds(card, index);
            if (bounds.contains(x, y)) {
                ItemStack stack = latestItems.get(index).stack();
                return hit.withRow(this, index, stack, bounds)
                        .withPresentation((graphics, textFont, px, py) -> graphics.renderTooltip(textFont, stack, px, py));
            }
        }
        if (card.hiddenCount() > 0) {
            UiRect overflow = overflowBounds(font, card);
            if (overflow.contains(x, y)) {
                List<Component> lines = new ArrayList<>();
                lines.add(Component.translatable(WELCOME + "more_items_tooltip",
                        card.hiddenCount(), latestItems.size()).withStyle(TooltipBuilder.BODY));
                if (canNavigate()) {
                    lines.add(Component.translatable(WELCOME + "open_record").withStyle(TooltipBuilder.HINT));
                }
                return JournalRichTooltip.attachText(hit.withTextTooltip(lines, overflow), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
            }
        }
        UiRect recent = card.recordBounds();
        if (!recent.contains(x, y)) {
            return null;
        }
        Component title = latestRecordText.copy().withStyle(TooltipBuilder.BODY);
        List<Component> lines = canNavigate()
                ? List.of(title, Component.translatable(WELCOME + "open_record").withStyle(TooltipBuilder.HINT))
                : List.of(title, Component.translatable(WELCOME + "source_unavailable").withStyle(TooltipBuilder.HINT));
        return JournalRichTooltip.attachText(hit.withTextTooltip(lines, recent), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    private boolean canNavigate() {
        return summaryStatus == JournalMirror.Status.READY && latest != null && canOpenTable.test(latest.tableId());
    }

    private void refreshSnapshot() {
        long epoch = JournalClientConnection.epoch();
        long logRevision = JournalClientConnection.log().summaryRevision();
        long nameRevision = ClientLootTableLanguageStore.revision();
        long progress = ArchaeologyJournalClientState.getStateRevision();
        var status = JournalClientConnection.log().summaryStatus();
        long projectionRevision = JournalClientConnection.scenario().projectionRevision();
        if (status == summaryStatus && projectionRevision == lastProjectionRevision && epoch == lastConnectionEpoch
                && logRevision == lastLogRevision && nameRevision == lastNameRevision
                && progress == lastProgressRevision && language == Language.getInstance()) {
            return;
        }

        Totals totals = JournalClientConnection.log().totals();
        summaryStatus = status;
        lastProjectionRevision = projectionRevision;
        statPills = buildStatPills(totals);
        statLayoutDirty = true;
        // 最近发现固定取父表（根表）的日志预览，避免展示同一次抽取派生出的子表记录。
        this.latest = totals.latest();
        language = Language.getInstance();
        lastProgressRevision = progress;
        firstVisit = totals.sourceCounts().isEmpty() && totals.count() == 0 && latest == null
                && ArchaeologyJournalClientState.getState().getTables().values().stream().allMatch(TableProgress::isEmpty);
        controlsDirty = true;
        if (latest == null) {
            this.latestRecordText = Component.translatable(WELCOME + "none");
            this.latestItems = List.of();
        } else {
            var time = GameTimeFormatHelper.fromTime(latest.updated().gameTime(), latest.updated().dayTime());
            latestTime = Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_time_short",
                    time.day(), time.formattedClock());
            latestRecordText = ClientLootTableLanguageStore.displayName(latest.tableId());
            List<LatestItem> items = new ArrayList<>();
            for (var loot : JournalFormatHelper.sortedLootEntries(latest.loot())) {
                LootResultSignature signature = LootResultSignature.fromStoredKey(loot.getKey());
                int count = loot.getValue();
                if (signature == null || count <= 0) continue;
                items.add(new LatestItem(signature, JournalFormatHelper.historyStack(signature, count)));
            }
            this.latestItems = List.copyOf(items);
        }

        this.lastConnectionEpoch = epoch;
        this.lastLogRevision = logRevision;
        this.lastNameRevision = nameRevision;
    }

    private static List<StatPill> buildStatPills(Totals totals) {
        var sources = LootSourceType.registry().values();
        List<StatPill> pills = new ArrayList<>(sources.size());
        for (LootSourceType source : sources) {
            long count = totals.sourceCount(source);
            pills.add(new StatPill(source.displayName(), source.iconItem(), Long.toString(count)));
        }
        return List.copyOf(pills);
    }

    private static void drawCenteredTrimmed(GuiGraphics graphics, Font font, Component text,
                                            int x, int y, int width) {
        String rendered = TextScroll.trimToWidth(font, text.getString(), width, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, rendered, x + (width - font.width(rendered)) / 2, y, TITLE_COLOR, false);
    }
}
