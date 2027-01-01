package com.meteorite.tools.probe.client;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiLayoutNode;
import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel;
import com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 在客户端主线程从活动布局树与实际命中读取笔记网格与富提示，避免镜像生产排版公式。 */
public final class JournalUiProbe {
    private JournalUiProbe() {}

    /** 从活动 Screen 的布局节点读取实际网格单元格坐标，未打开笔记或无网格命中时返回 JSON null。 */
    public static String gridCells(Minecraft client) {
        if (!(client.screen instanceof ArchaeologyJournalScreen screen) || !screen.hasCommittedLayout()) return "null";
        var cells = collectActiveGridCells(screen).values().stream().map(GridHit::cell).toList();
        return JournalSnapshot.json(Map.of("cells", cells));
    }

    /** 按可见槽位关联实际命中坐标与解锁状态。 */
    public static String gridPageBatch(Minecraft client) {
        if (!(client.screen instanceof ArchaeologyJournalScreen screen) || !screen.hasCommittedLayout()) return "null";
        var activeCells = collectActiveGridCells(screen);
        if (activeCells.isEmpty()) {
            return "null";
        }
        ItemGridPanel grid = activeCells.firstEntry().getValue().owner();
        var snapshots = grid.visibleCellSnapshots();
        var entries = new ArrayList<Map<String, Object>>(snapshots.size());
        for (var slot : snapshots) {
            var active = activeCells.get(slot.index());
            if (active != null) {
                var cell = active.cell();
                entries.add(Map.of("key", slot.key(), "unlocked", slot.unlocked(), "x", cell.x(), "y", cell.y()));
            }
        }
        if (entries.isEmpty()) return "null";
        return JournalSnapshot.json(Map.of("page", grid.getPage(), "pageCount", grid.pageCount(), "slots", entries));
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

    /** 判断实际指针命中处是否有场景摘要提示。 */
    public static boolean tooltipAt(Minecraft client, double x, double y) {
        return JournalRichTooltip.extractSpec(hit(client, x, y)) != null;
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
        if (!(client.screen instanceof ArchaeologyJournalScreen screen) || !screen.hasCommittedLayout()) return rendered;
        var grid = probeGridPanel(screen);
        if (grid == null) return rendered;
        for (var cell : grid.visibleCellSnapshots()) {
            if (cell.renderedProbability() != null) rendered.put(cell.key(), cell.renderedProbability());
        }
        return rendered;
    }

    private record GridCell(int index, String key, double x, double y, UiRect bounds) { }

    private record GridHit(GridCell cell, ItemGridPanel owner) { }

    private static TreeMap<Integer, GridHit> collectActiveGridCells(ArchaeologyJournalScreen screen) {
        var nodes = new ArrayList<UiLayoutNode>();
        collectVisibleNodes(screen.layoutNodes(), nodes);
        var byIndex = new TreeMap<Integer, GridHit>();
        for (var node : nodes) {
            var clip = node.visibleRect();
            if (clip.width() <= 0 || clip.height() <= 0) continue;
            double cx = clip.x() + clip.width() / 2.0;
            double cy = clip.y() + clip.height() / 2.0;
            var hit = screen.inspectPointerHit(cx, cy);
            if (hit == null) continue;
            for (var row : hit.rows()) {
                if (row.owner() instanceof ItemGridPanel owner) {
                    if (!byIndex.containsKey(row.index())) {
                        var cell = new GridCell(row.index(), node.key(), cx, cy, clip);
                        byIndex.put(row.index(), new GridHit(cell, owner));
                    }
                    break;
                }
            }
        }
        return byIndex;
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

    private static @Nullable UiPointerHit hit(Minecraft client, double x, double y) {
        return client.screen instanceof ArchaeologyJournalScreen screen ? screen.inspectPointerHit(x, y) : null;
    }
}
