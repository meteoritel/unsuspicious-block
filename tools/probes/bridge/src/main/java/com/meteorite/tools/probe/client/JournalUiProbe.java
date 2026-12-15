package com.meteorite.tools.probe.client;

import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiLayoutNode;
import com.meteorite.meteosuikit.api.render.UiRichTooltip.RowSnapshot;
import com.meteorite.tools.probe.journal.JournalSnapshot;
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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 在客户端主线程从活动布局树与实际命中读取笔记网格与富提示，避免镜像生产排版公式。 */
public final class JournalUiProbe {
    private JournalUiProbe() {}

    /** 从活动 Screen 的布局节点读取实际网格单元格坐标，未打开笔记或无网格命中时返回 JSON null。 */
    public static String gridCells(Minecraft client) {
        if (!(client.screen instanceof ArchaeologyJournalScreen screen)) return "null";
        var cells = collectActiveGridCells(screen);
        return JournalSnapshot.json(Map.of("cells", cells));
    }

    /** 单次 RPC 批量读回当前页的网格状态、真实格位坐标与全部富提示度量。 */
    public static String gridPageBatch(Minecraft client) {
        if (!(client.screen instanceof ArchaeologyJournalScreen screen)) return "null";
        var activeCells = collectActiveGridCells(screen);
        var byIndex = new LinkedHashMap<Integer, Map<String, Object>>();
        var byKey = new LinkedHashMap<String, Map<String, Object>>();
        ItemGridPanel grid = null;
        for (var cell : activeCells) {
            int index = (Integer) cell.get("index");
            byIndex.put(index, cell);
            if (cell.get("key") instanceof String key && !key.isEmpty()) {
                byKey.putIfAbsent(key, cell);
            }
            if (grid == null) {
                grid = findGridOwner(screen.inspectPointerHit((Double) cell.get("x"), (Double) cell.get("y")));
            }
        }
        if (grid == null) {
            grid = probeGridPanel(screen);
        }
        if (grid == null) return "null";

        var snapshots = grid.visibleCellSnapshots();
        var entries = new ArrayList<Map<String, Object>>(snapshots.size());
        for (var slot : snapshots) {
            var geom = byIndex.getOrDefault(slot.index(), byKey.get(slot.key()));
            var entry = new LinkedHashMap<String, Object>();
            entry.put("index", slot.index());
            entry.put("key", slot.key());
            entry.put("unlocked", slot.unlocked());
            entry.put("renderedName", slot.renderedName());
            entry.put("renderedProbability", slot.renderedProbability());
            if (geom != null) {
                double cx = (Double) geom.get("x");
                double cy = (Double) geom.get("y");
                entry.put("hasLayoutNode", true);
                entry.put("x", cx);
                entry.put("y", cy);
                entry.put("bounds", geom.get("bounds"));
                entry.put("tooltip", measureTooltipMap(client, cx, cy));
            } else {
                entry.put("hasLayoutNode", false);
                entry.put("tooltip", Map.of("hasTooltip", false, "reason", "no_layout_node"));
            }
            entries.add(entry);
        }
        var active = grid.getActiveGroup();
        var result = new LinkedHashMap<String, Object>();
        result.put("activeGroup", active == null ? null : active.toString());
        result.put("page", grid.getPage());
        result.put("pageCount", grid.pageCount());
        result.put("slots", entries);
        return JournalSnapshot.json(result);
    }

    /** 返回实际命中网格的可见槽位和页状态，未命中时返回 JSON null。 */
    public static String gridAt(Minecraft client, double x, double y) {
        var grid = findGridOwner(hit(client, x, y));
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
        return JournalSnapshot.json(measureTooltipMap(client, x, y));
    }

    /** 根据活动布局实际指针命中返回网格槽位索引，未命中返回 -1。 */
    public static int gridSlot(Minecraft client, double x, double y) {
        var hit = hit(client, x, y);
        if (hit == null) return -1;
        for (var row : hit.rows()) {
            if (row.owner() instanceof ItemGridPanel) {
                return row.index();
            }
        }
        return -1;
    }

    static Map<String, String> renderedProbabilities(Minecraft client) {
        var rendered = new LinkedHashMap<String, String>();
        if (!(client.screen instanceof ArchaeologyJournalScreen screen)) return rendered;
        var grid = probeGridPanel(screen);
        if (grid == null) return rendered;
        for (var cell : grid.visibleCellSnapshots()) {
            if (cell.renderedProbability() != null) rendered.put(cell.key(), cell.renderedProbability());
        }
        return rendered;
    }

    private static List<Map<String, Object>> collectActiveGridCells(ArchaeologyJournalScreen screen) {
        var nodes = new ArrayList<UiLayoutNode>();
        collectVisibleNodes(screen.layoutNodes(), nodes);
        var byIndex = new LinkedHashMap<Integer, Map<String, Object>>();
        for (var node : nodes) {
            var clip = node.visibleRect();
            if (clip.width() <= 0 || clip.height() <= 0) continue;
            double cx = clip.x() + clip.width() / 2.0;
            double cy = clip.y() + clip.height() / 2.0;
            var hit = screen.inspectPointerHit(cx, cy);
            if (hit == null) continue;
            for (var row : hit.rows()) {
                if (row.owner() instanceof ItemGridPanel) {
                    int index = row.index();
                    if (!byIndex.containsKey(index)) {
                        var cell = new LinkedHashMap<String, Object>();
                        cell.put("index", index);
                        cell.put("key", node.key());
                        cell.put("x", cx);
                        cell.put("y", cy);
                        cell.put("bounds", Map.of("x", clip.x(), "y", clip.y(),
                                "width", clip.width(), "height", clip.height()));
                        byIndex.put(index, cell);
                    }
                    break;
                }
            }
        }
        var sorted = new ArrayList<>(byIndex.values());
        sorted.sort(Comparator.comparingInt(cell -> (Integer) cell.get("index")));
        return sorted;
    }

    private static void collectVisibleNodes(List<UiLayoutNode> source, List<UiLayoutNode> out) {
        for (var node : source) {
            if (node.visible()) {
                out.add(node);
            }
            collectVisibleNodes(node.children(), out);
        }
    }

    private static @Nullable ItemGridPanel probeGridPanel(ArchaeologyJournalScreen screen) {
        var nodes = new ArrayList<UiLayoutNode>();
        collectVisibleNodes(screen.layoutNodes(), nodes);
        for (var node : nodes) {
            var clip = node.visibleRect();
            if (clip.width() <= 0 || clip.height() <= 0) continue;
            var owner = findGridOwner(screen.inspectPointerHit(clip.x() + clip.width() / 2.0,
                    clip.y() + clip.height() / 2.0));
            if (owner != null) return owner;
        }
        return null;
    }

    private static @Nullable ItemGridPanel findGridOwner(@Nullable UiPointerHit hit) {
        if (hit == null) return null;
        for (var row : hit.rows()) {
            if (row.owner() instanceof ItemGridPanel owner) return owner;
        }
        return null;
    }

    private static Map<String, Object> measureTooltipMap(Minecraft client, double x, double y) {
        var spec = JournalRichTooltip.extractSpec(hit(client, x, y));
        if (spec == null) return Map.of("hasTooltip", false);
        int width = client.getWindow().getGuiScaledWidth();
        int height = client.getWindow().getGuiScaledHeight();
        var layout = JournalRichTooltip.inspect(client.font, spec, width, height);
        if (layout == null) return Map.of("hasTooltip", false);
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
        return result;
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
