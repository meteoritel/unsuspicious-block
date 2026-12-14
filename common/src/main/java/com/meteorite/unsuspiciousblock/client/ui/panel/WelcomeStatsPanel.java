package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiGridMetrics;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.client.keybind.ModKeyBindings;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.ClientLootTableLanguageStore;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalFormatHelper;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState.TableProgress;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Preview;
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
 * 考古笔记分类首页的信息面板，负责汇总并渲染玩家统计与最近发现。
 */
public final class WelcomeStatsPanel implements UiInputContainer {
    private static final int TITLE_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().title();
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
    private static final String WELCOME = "screen.unsuspiciousblock.archaeology_journal.welcome.";
    private static final int ART_WIDTH = 144;
    private static final int ART_HEIGHT = 54;
    private static final UiIcon FIRST_VISIT = new UiIcon.Sprite(ResourceLocation.fromNamespaceAndPath(
            Constants.MOD_ID, "textures/gui/journal_welcome.png"), 0, 0, ART_WIDTH, ART_HEIGHT, ART_WIDTH, ART_HEIGHT);
    private final UiControlGroup controls = new UiControlGroup();
    private long lastProgressRevision = Long.MIN_VALUE;
    private boolean firstVisit;
    private boolean controlsDirty = true;
    private boolean navigationAvailable;
    private Language language;

    private record LatestItem(LootResultSignature signature, ItemStack stack) {}

    /** 目录决定入口是否可用，根界面负责提交记录和物品导航。 */
    public WelcomeStatsPanel(JournalBookBackground.BookLayout layout, Predicate<ResourceLocation> hasCatalogTable,
                             Consumer<Preview> openRecord, BiConsumer<ResourceLocation, LootResultSignature> locateItem) {
        this.layout = layout;
        this.hasCatalogTable = hasCatalogTable;
        this.openRecord = openRecord;
        this.locateItem = locateItem;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT_HOTSPOTS);
    }

    /** 按书页重新安排插画和最近记录。 */
    public void applyLayout(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controlsDirty = true;
    }

    @Override
    public UiChildren<UiControl> inputChildren() {
        return controls.inputChildren();
    }

    /** 记录、语言或视口变化时更新同一批鼠标与键盘目标。 */
    public void prepareUi(Font font) {
        refreshSnapshot();
        boolean canNavigate = canNavigate();
        if (!controlsDirty && navigationAvailable == canNavigate) {
            return;
        }
        navigationAvailable = canNavigate;
        controlsDirty = false;
        controls.beginUpdate();
        if (canNavigate) {
            var record = Objects.requireNonNull(latest);
            addTarget("record", font, recentBounds(font), latestRecordText, () -> openRecord.accept(record));
            var grid = itemGrid();
            int visible = visibleItemCount(grid, font);
            int hidden = latestItems.size() - visible;
            if (hidden > 0) {
                addTarget("more_items", font, overflowBounds(font, hidden, discoveryY(font)),
                        moreItemsText(hidden), () -> openRecord.accept(record));
            }
            for (int index = 0; index < visible; index++) {
                var item = latestItems.get(index);
                addTarget("item/" + item.signature().toStoredKey(), font, itemBounds(grid, index, font),
                        item.stack().getHoverName(), () -> locateItem.accept(record.tableId(), item.signature()));
            }
        }
        controls.endUpdate();
    }

    private void addTarget(String id, Font font, UiRect rect, Component label, Runnable navigate) {
        var target = controls.obtain(id);
        target.setLayoutKey("journal/welcome/" + id);
        target.setBounds(rect.x(), rect.y(), rect.width(), rect.height());
        UiControls.configureIcon(target, font, null, List.of(label), navigate::run);
        target.setAccessibleName(label);
    }

    /** 按当前书页命中状态绘制统计和可用入口。 */
    public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        UiPointer pagePointer = pointer.forTarget(this);
        boolean canNavigate = canNavigate();

        int pageX = this.layout.rightPageX();
        int pageRight = this.layout.rightPageRight();
        int titleX = pageX + 8;
        int titleWidth = this.layout.rightPageWidth() - 16;
        int titleY = this.layout.rightPageY() + 18;
        drawCenteredTrimmed(graphics, font,
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.welcome.title"),
                titleX, titleY, titleWidth);

        int separatorLeft = pageX + 14;
        int separatorRight = pageRight - 14;
        int firstSeparatorY = titleY + font.lineHeight + 8;
        graphics.fill(separatorLeft, firstSeparatorY, separatorRight, firstSeparatorY + 1, SEPARATOR_COLOR);

        int contentX = pageX + 12;
        int contentWidth = this.layout.rightPageWidth() - 24;
        if (firstVisit) {
            renderGuide(graphics, font, firstSeparatorY, contentX, contentWidth);
            return;
        }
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
        controls.render(graphics, font, pointer);
    }

    private void renderGuide(GuiGraphics graphics, Font font, int top, int left, int width) {
        FIRST_VISIT.render(graphics, left + (width - ART_WIDTH) / 2, top + 6);
        int y = top + ART_HEIGHT + 12;
        var key = ModKeyBindings.JOURNAL_OPEN.getTranslatedKeyMessage();
        var guidance = List.of(Component.translatable(WELCOME + "explore"),
                Component.translatable(WELCOME + "lookup", key));
        for (var message : guidance) {
            for (var line : font.split(message, width)) {
                graphics.drawString(font, line, left + (width - font.width(line)) / 2, y, LABEL_COLOR, false);
                y += font.lineHeight + 2;
            }
            y += 5;
        }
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
    public UiPointerHit hitTest(double x, double y) {
        if (firstVisit) {
            return null;
        }
        UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
        if (hit == null) {
            hit = UiPointerHit.leaf(this, x, y);
        }
        Font font = Minecraft.getInstance().font;
        UiGridMetrics grid = itemGrid();
        int visibleCount = visibleItemCount(grid, font);
        for (int index = 0; index < visibleCount; index++) {
            UiRect bounds = itemBounds(grid, index, font);
            if (bounds.contains(x, y)) {
                ItemStack stack = latestItems.get(index).stack();
                return hit.withRow(this, index, stack, bounds)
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
                return JournalRichTooltip.attachText(hit.withTextTooltip(lines, overflow), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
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
        return JournalRichTooltip.attachText(hit.withTextTooltip(lines, recent), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    private boolean canNavigate() {
        return latest != null && hasCatalogTable.test(latest.tableId());
    }

    private void refreshSnapshot() {
        long epoch = JournalClientConnection.epoch();
        long logRevision = JournalClientConnection.log().summaryRevision();
        long nameRevision = ClientLootTableLanguageStore.revision();
        long progress = ArchaeologyJournalClientState.getStateRevision();
        if (epoch == lastConnectionEpoch && logRevision == lastLogRevision && nameRevision == lastNameRevision
                && progress == lastProgressRevision && language == Language.getInstance()) {
            return;
        }

        var totals = JournalClientConnection.log().totals();
        this.lifetimeEntries = totals.archaeology();
        this.currentEntries = totals.count();
        this.notedEntries = totals.noted();
        this.latest = totals.latest();
        language = Language.getInstance();
        lastProgressRevision = progress;
        firstVisit = lifetimeEntries == 0 && totals.containers() == 0 && currentEntries == 0 && latest == null
                && ArchaeologyJournalClientState.getState().getTables().values().stream().allMatch(TableProgress::isEmpty);
        controlsDirty = true;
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
                items.add(new LatestItem(signature, JournalFormatHelper.historyStack(signature, count)));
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
                                            int x, int y, int width) {
        String rendered = TextScroll.trimToWidth(font, text.getString(), width, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, rendered, x + (width - font.width(rendered)) / 2, y, TITLE_COLOR, false);
    }
}
