package com.meteorite.tools.probe.client;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiGridMetrics;
import com.meteorite.meteosuikit.api.layout.UiLayoutNode;
import com.meteorite.meteosuikit.api.render.UiRichTooltip.RowSnapshot;
import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import com.meteorite.unsuspiciousblock.client.ui.panel.DetailOverlayPanel;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel;
import com.meteorite.unsuspiciousblock.client.ui.panel.RightPageContainer;
import com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 在客户端主线程读取活动笔记网格与实际命中的富提示。 */
public final class JournalUiProbe {
    private JournalUiProbe() {}

    /** 返回活动 Screen 的网格坐标，未打开笔记时返回 JSON null。 */
    public static String gridCells(Minecraft client) {
        if (!(client.screen instanceof ArchaeologyJournalScreen screen)) return "null";
        var viewport = screen.viewport();
        var book = JournalBookBackground.compute(viewport.logicalWidth(), viewport.logicalHeight(),
                RightPageContainer.bookmarkWidth(client.font));
        var metrics = new UiGridMetrics(JournalLayout.GRID_CELLS_PER_ROW, JournalLayout.GRID_CELL_WIDTH,
                JournalLayout.GRID_CELL_HEIGHT, JournalLayout.GRID_COLUMN_GAP, 0);
        var cells = new ArrayList<Map<String, ?>>();
        for (int index = 0; index < JournalLayout.GRID_ITEMS_PER_PAGE; index++) {
            var rect = metrics.cellBounds(index);
            var projected = viewport.project(new UiRect(book.rightPageX() + JournalLayout.GRID_LEFT_PAD + rect.x(),
                    book.rightPageY() + JournalLayout.GRID_TOP + rect.y(), rect.width(), rect.height()));
            cells.add(Map.of("index", index, "x", projected.x() + projected.width() / 2.0,
                    "y", projected.y() + projected.height() / 2.0, "bounds", Map.of(
                            "x", projected.x(), "y", projected.y(), "width", projected.width(), "height", projected.height())));
        }
        return JournalSnapshot.json(Map.of("rightPage", Map.of("x", book.rightPageX(), "y", book.rightPageY(),
                "w", book.rightPageWidth(), "h", book.rightPageHeight()), "cells", cells));
    }

    /** 返回实际命中网格的可见槽位和页状态，未命中时返回 JSON null。 */
    public static String gridAt(Minecraft client, double x, double y) {
        var hit = hit(client, x, y);
        if (hit == null) return "null";
        ItemGridPanel grid = null;
        for (var row : hit.rows()) {
            if (row.owner() instanceof ItemGridPanel owner) grid = owner;
        }
        if (grid == null) return "null";
        Map<String, Object> state = new LinkedHashMap<>();
        var active = grid.getActiveGroup();
        state.put("activeGroup", active == null ? null : active.toString());
        state.put("page", grid.getPage());
        state.put("pageCount", grid.pageCount());
        state.put("slots", grid.visibleCellSnapshots());
        return JournalSnapshot.json(state);
    }

    /** 观察活动介绍页的实际条目列表，未显示介绍时返回 JSON null。 */
    public static String introItems(Minecraft client) throws ReflectiveOperationException {
        if (!(client.screen instanceof ArchaeologyJournalScreen screen)) {
            return "null";
        }
        var rightPage = (RightPageContainer) readField(ArchaeologyJournalScreen.class, screen, "rightPage");
        if (rightPage.getActiveTab() != RightPageContainer.Tab.INTRO) {
            return "null";
        }
        var detail = readField(RightPageContainer.class, rightPage, "detailPanel");
        var entries = (List<?>) readField(DetailOverlayPanel.class, detail, "unlockedItems");
        var items = new ArrayList<Map<String, Object>>();
        for (var entry : entries) {
            var item = (DetailOverlayPanel.IntroItem) readField(entry.getClass(), entry, "item");
            items.add(Map.of("signature", item.signature().toStoredKey(), "name", item.displayName().getString(),
                    "count", item.count()));
        }
        return JournalSnapshot.json(items);
    }

    private static Object readField(Class<?> owner, Object instance, String name) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    /** 根据实际指针命中返回富提示布局与可见文字。 */
    public static String tooltipAt(Minecraft client, double x, double y) {
        var spec = JournalRichTooltip.extractSpec(hit(client, x, y));
        if (spec == null) return JournalSnapshot.json(Map.of("hasTooltip", false));
        int width = client.getWindow().getGuiScaledWidth();
        int height = client.getWindow().getGuiScaledHeight();
        var layout = JournalRichTooltip.inspect(client.font, spec, width, height);
        if (layout == null) return JournalSnapshot.json(Map.of("hasTooltip", false));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hasTooltip", true);
        result.put("advancedIds", client.options.advancedItemTooltips);
        result.put("shiftDown", ClientTooltipBridge.isExpandKeyDown());
        result.put("guiScreen", new int[]{width, height});
        result.put("budget", layout.budget());
        result.put("defaultBudget", layout.defaultBudget());
        result.put("wideBudget", layout.wideBudget());
        result.put("widened", layout.widened());
        result.put("clipped", layout.clipped());
        result.put("overflowHintKey", JournalRichTooltip.overflowHintKey(spec));
        result.put("maxRowWidth", layout.rows().stream().mapToInt(RowSnapshot::width).max().orElse(0));
        result.put("totalHeight", layout.contentHeight());
        result.put("maxContentHeight", layout.maxContentHeight());
        result.put("textLines", spec.lines().stream().map(line -> line.getString()).toList());
        result.put("renderedRows", layout.rows().stream().map(JournalUiProbe::row).toList());
        return JournalSnapshot.json(result);
    }

    /** 根据活动布局坐标定位网格槽位。 */
    public static int gridSlot(Minecraft client, double x, double y) {
        var screen = (ArchaeologyJournalScreen) client.screen;
        var viewport = screen.viewport();
        var book = JournalBookBackground.compute(viewport.logicalWidth(), viewport.logicalHeight(),
                RightPageContainer.bookmarkWidth(client.font));
        var metrics = new UiGridMetrics(JournalLayout.GRID_CELLS_PER_ROW, JournalLayout.GRID_CELL_WIDTH,
                JournalLayout.GRID_CELL_HEIGHT, JournalLayout.GRID_COLUMN_GAP, 0);
        return metrics.indexAt(viewport.toLogical(x) - book.rightPageX() - JournalLayout.GRID_LEFT_PAD,
                viewport.toLogical(y) - book.rightPageY() - JournalLayout.GRID_TOP, JournalLayout.GRID_ITEMS_PER_PAGE);
    }

    static Map<String, String> renderedProbabilities(Minecraft client) {
        var rendered = new LinkedHashMap<String, String>();
        if (!(client.screen instanceof ArchaeologyJournalScreen screen)) return rendered;
        var hit = firstItemHit(screen, screen.layoutNodes());
        if (hit == null) return rendered;
        for (var row : hit.rows()) {
            if (row.owner() instanceof ItemGridPanel grid) {
                for (var cell : grid.visibleCellSnapshots()) {
                    if (cell.renderedProbability() != null) rendered.put(cell.key(), cell.renderedProbability());
                }
            }
        }
        return rendered;
    }

    private static @Nullable UiPointerHit firstItemHit(ArchaeologyJournalScreen screen, List<UiLayoutNode> nodes) {
        for (var node : nodes) {
            if (node.visible() && node.key().startsWith("item:")) {
                var clip = node.visibleRect();
                var hit = screen.inspectPointerHit(clip.x() + clip.width() / 2.0, clip.y() + clip.height() / 2.0);
                if (hit != null) return hit;
            }
            var nestedHit = firstItemHit(screen, node.children());
            if (nestedHit != null) return nestedHit;
        }
        return null;
    }

    private static @Nullable UiPointerHit hit(Minecraft client, double x, double y) {
        return client.screen instanceof ArchaeologyJournalScreen screen ? screen.inspectPointerHit(x, y) : null;
    }

    private static Map<String, Object> row(RowSnapshot row) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", switch (row.kind()) {
            case TEXT -> "TextRow";
            case ICON -> "IconRow";
            case CHIP_FLOW -> "ChipFlowRow";
            case SECTION_HEADER -> "PathHeaderRow";
            case DIVIDER -> "DividerRow";
            case BLANK -> "BlankGap";
            case IMAGE -> "ImageBlock";
        });
        result.put("width", row.width());
        result.put("height", row.height());
        switch (row.kind()) {
            case TEXT, ICON -> result.putAll(text(row.sequence()));
            case CHIP_FLOW -> result.put("chips", row.chips().stream().map(chip -> Map.of(
                    "text", chip.text(), "pill", chip.pill(), "width", chip.width())).toList());
            case SECTION_HEADER -> {
                var subtitle = row.subtitle();
                result.put("badge", String.valueOf(row.badge()));
                result.put("subtitle", subtitle == null ? null : subtitle.getString());
            }
            default -> {}
        }
        return result;
    }

    private static Map<String, ?> text(FormattedCharSequence sequence) {
        var text = new StringBuilder();
        var colors = new LinkedHashSet<String>();
        var flags = new FontStyle();
        sequence.accept((position, style, codePoint) -> {
            text.appendCodePoint(codePoint);
            var color = style.getColor();
            if (color != null) colors.add("#" + HexFormat.of().toHexDigits(color.getValue(), 6));
            flags.italic |= style.isItalic();
            flags.bold |= style.isBold();
            return true;
        });
        return Map.of("text", text.toString(), "colors", colors, "italic", flags.italic, "bold", flags.bold);
    }

    private static final class FontStyle {
        private boolean italic;
        private boolean bold;
    }
}
