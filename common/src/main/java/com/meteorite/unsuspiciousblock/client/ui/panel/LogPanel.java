package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.meteosuikit.api.text.UiTextMetrics;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;

import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import net.minecraft.locale.Language;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalFormatHelper;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalMirror;
import com.meteorite.unsuspiciousblock.client.ui.support.UntrackedCatalogNoticeClientState;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import com.meteorite.unsuspiciousblock.client.ui.support.LogGrouper;
import com.meteorite.meteosuikit.api.control.UiPaginationState;
import com.meteorite.unsuspiciousblock.client.ui.widget.CopyCoordinateButton;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 日志列表面板——紧凑两行布局、精灵图集背景、搜索排序、分组视图
 */
public final class LogPanel implements PagePanel, UiInputContainer {
    private final UiControlGroup controls = new UiControlGroup();
    private boolean controlsDirty = true;
    private int noticeReserved;
    private int noticeScrollTicks;
    private boolean noteEditingAvailable;
    private Consumer<ExcavationLogEntry> onOpenEntry = entry -> {
    };

    public void setOnOpenEntry(Consumer<ExcavationLogEntry> action) {
        onOpenEntry = action;
    }

    @Override
    public UiChildren<UiControl> inputChildren() {
        return controls.inputChildren();
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        return UiInputContainer.super.hitTest(x, y);
    }

    public void renderControls(GuiGraphics graphics, Font font, UiPointer pointer) {
        controls.render(graphics, font, pointer);
    }

    @Override
    public void prepareUi() {
        if (!controlsDirty) return;
        controlsDirty = false;
        Font font = Minecraft.getInstance().font;
        controls.beginUpdate();
        if (loadStatus != JournalMirror.Status.READY) {
            controls.endUpdate();
            return;
        }
        int bgX = layout.rightPageX() + 4;
        int y = layout.rightPageY() + JournalLayout.LOG_LIST_TOP;
        IntRange visible = computeVisibleRows(pagination.getPage());
        for (int index = visible.start(); index < visible.end(); index++) {
            DisplayRow row = displayRows.get(index);
            if (row instanceof GroupHeaderRow(String groupName, List<LogEntryState> entries)) {
                if (batchSelectionMode) {
                    UiControl group = controls.obtain("group:" + groupName);
                    group.setBounds(bgX, y, JournalLayout.LOG_ENTRY_TEXTURE_WIDTH, row.height());
                    UiControls.configureIcon(group, font, null, List.of(), () -> toggleGroupSelection(groupName, entries));
                    group.setAccessibleName(LogGrouper.groupHeader(groupMode, groupName, entries.size()));
                }
            } else if (row instanceof EntryRow(LogEntryState state)) {
                UiControl entry = controls.obtain(state.entry.entryId());
                entry.setLayoutKey("log/" + state.entry.entryId());
                entry.setBounds(bgX, y, JournalLayout.LOG_ENTRY_TEXTURE_WIDTH, row.height());
                UiControls.configureIcon(entry, font, null,
                        noteTooltipLines(state.entry),
                        () -> {
                            if (batchSelectionMode) toggleEntrySelection(state.entry.entryId());
                            else onOpenEntry.accept(state.entry);
                        });
                entry.setAccessibleName(Component.literal(entryTimeText(state)));
                if (!batchSelectionMode) {
                    UiControl copy = controls.obtain("copy:" + state.entry.entryId());
                    copy.setBounds(bgX + JournalLayout.LOG_ENTRY_TEXTURE_WIDTH - CopyCoordinateButton.WIDTH
                                    - JournalLayout.LOG_ENTRY_COPY_BTN_RIGHT_PAD, y + JournalLayout.LOG_ENTRY_COPY_BTN_TOP_OFFSET,
                            CopyCoordinateButton.WIDTH, CopyCoordinateButton.HEIGHT);
                    CopyCoordinateButton.configure(copy, state.entry);
                    if (state.entry.hasNote()) {
                        UiRect hitBounds = noteBadge(bgX, y).hitBounds();
                        UiControl note = controls.obtain("note:" + state.entry.entryId());
                        note.setBounds(hitBounds.x(), hitBounds.y(), hitBounds.width(), hitBounds.height());
                        Component label = Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_note_edit_from_list_tooltip")
                                .withStyle(TooltipBuilder.BODY);
                        UiControls.configureIcon(note, font, null, List.of(label),
                                () -> {
                                    if (noteClickHandler != null) noteClickHandler.accept(state.entry);
                                });
                        note.setAccessibleName(label);
                        note.setEnabled(noteEditingAvailable);
                    }
                }
            }
            y += row.height();
        }
        controls.endUpdate();
    }

    private static List<Component> noteTooltipLines(ExcavationLogEntry entry) {
        if (!entry.hasNote()) {
            return List.of();
        }
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_note_tooltip_title")
                .withStyle(TooltipBuilder.TITLE));
        for (String line : entry.note().split("\n", -1)) {
            lines.add(Component.literal(line.isEmpty() ? " " : line).withStyle(TooltipBuilder.BODY));
        }
        return lines;
    }

    private static final ResourceLocation ENTRY_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "textures/gui/log_entry.png");
    // 精灵图集状态纵向偏移：normal=0, hovered=26, selected=52
    private static final int[] STATE_V = {0, JournalLayout.LOG_ENTRY_STATE_HEIGHT, JournalLayout.LOG_ENTRY_STATE_HEIGHT * 2};

    // 空态等弱化文本：原字面量 #7A6247 在书页底色 #E8DCBC 上只有 4.20:1，改引语义色表 LABEL（5.03:1）
    private static final int MUTED_COLOR = UnsuspiciousUiTheme.PARCHMENT.textScheme().label();
    private static final int SELECTED_TEXT_COLOR = JournalTextColors.SELECTED;
    private static final Comparator<ExcavationLogEntry> ENTRY_TIME_ORDER = Comparator
            .comparingLong(ExcavationLogEntry::lastUpdatedGameTime)
            .thenComparingLong(ExcavationLogEntry::lastUpdatedDayTime)
            .thenComparingLong(ExcavationLogEntry::createdGameTime)
            .thenComparingLong(ExcavationLogEntry::createdDayTime)
            .thenComparing(ExcavationLogEntry::entryId);

    // 备注图标点击回调（由外部 screen 设置，打开备注编辑界面）
    @Nullable
    private Consumer<ExcavationLogEntry> noteClickHandler;

    /**
     * 显示行：组头或条目，混合高度分页
     */
    private interface DisplayRow {
        int height();
    }

    /**
     * 行索引区间 [start, end)
     */
    private record IntRange(int start, int end) {
    }

    /**
     * 计算指定页码下可见行索引区间 [start, end)；越界返回空区间
     */
    private IntRange computeVisibleRows(int page) {
        if (page < 0 || page >= this.pageRanges.size()) {
            return new IntRange(0, 0);
        }
        return this.pageRanges.get(page);
    }

    // 按行高把 displayRows 切成页区间：渲染、命中与总页数读同一份结果（R-5）。
    // 切分规则（与原 computeVisibleRows 逐行判定等价）：行放不下就在该行之前断页，该行成为下一页首行。
    private List<IntRange> buildPageRanges() {
        List<IntRange> ranges = new ArrayList<>();
        if (this.displayRows.isEmpty()) {
            return ranges;
        }
        int availableHeight = availableListHeight();
        int start = 0;
        int usedHeight = 0;
        for (int i = 0; i < this.displayRows.size(); i++) {
            int rowHeight = this.displayRows.get(i).height();
            if (usedHeight + rowHeight > availableHeight) {
                ranges.add(new IntRange(start, i));
                start = i;
                usedHeight = 0;
            }
            usedHeight += rowHeight;
        }
        ranges.add(new IntRange(start, this.displayRows.size()));
        return ranges;
    }

    /** 显示组名和条目数，批选模式下可操作整组。 */
    private record GroupHeaderRow(String groupName, List<LogEntryState> entries) implements DisplayRow {

        @Override
        public int height() {
            return JournalLayout.LOG_GROUP_HEADER_HEIGHT;
        }
    }

    /**
     * 条目行——可点击，可选中
     */
    private record EntryRow(LogEntryState state) implements DisplayRow {

        @Override
        public int height() {
            return JournalLayout.LOG_ROW_HEIGHT;
        }
    }

    private JournalBookBackground.BookLayout layout;
    private final Map<UUID, LogEntryState> entriesById = new HashMap<>();
    private final NavigableSet<LogEntryState> timeOrder = new TreeSet<>(Comparator.comparing(state -> state.entry, ENTRY_TIME_ORDER));
    private long historyRevision;
    private final Map<UUID, String> groupByEntry = new HashMap<>();
    private final Map<String, Integer> selectedPerGroup = new HashMap<>();
    private final List<DisplayRow> displayRows = new ArrayList<>();
    // 分页区间随显示行重建，绘制和控件装配共用。
    private List<IntRange> pageRanges = List.of();
    // 已测宽度缓存：与行文案缓存同一失效事件（语言/字体实例、setData）
    private final UiTextMetrics metrics = new UiTextMetrics();
    private final UiPaginationState pagination = new UiPaginationState(this::computePageCount);
    // 排序方向：true=降序（最新在前），false=升序（最旧在前）
    private boolean sortDescending = true;
    // 分组状态——默认按时间区间分组
    private LogGrouper.GroupMode groupMode = LogGrouper.GroupMode.TIME;
    // 时间分组参考刻：仅在玩家切换到日志页时刷新一次，避免每帧重算
    private long referenceGameTime = 0L;
    @Nullable
    private UUID selectedEntryId;
    private boolean batchSelectionMode;
    private final Set<UUID> selectedEntryIds = new LinkedHashSet<>();

    /** 资源重载后丢弃依赖当前字体或语言的文本度量。 */
    public void invalidateResources() {
        metrics.clear();
    }

    public void applyLayout(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT_HOTSPOTS);
        controlsDirty = true;
    }

    /**
     * 为列表底部的只读提示行预留高度，分页与绘制都随之收缩。
     *
     * <p>提示行位于列表与页码指示器之间；不预留就会与末行重叠，
     * 也会让分页按旧高度切分。高度不变时跳过重算。</p>
     */
    public void setNoticeReserved(int height) {
        int reserved = Math.max(0, height);
        if (this.noticeReserved == reserved) return;
        this.noticeReserved = reserved;
        this.pageRanges = buildPageRanges();
        this.pagination.pageCount();
        controlsDirty = true;
    }

    /**
     * 提示行占位矩形；未预留时返回 {@code null}。
     */
    public @Nullable UiRect noticeBounds() {
        if (this.noticeReserved <= 0) return null;
        return new UiRect(layout.rightPageX() + 8, noticeListTop() + availableListHeight(),
                JournalLayout.LOG_ENTRY_TEXTURE_WIDTH, this.noticeReserved);
    }

    private int noticeListTop() {
        return layout.rightPageY() + JournalLayout.LOG_LIST_TOP;
    }

    private int availableListHeight() {
        return JournalLayout.LOG_LIST_BOTTOM - JournalLayout.LOG_LIST_TOP - this.noticeReserved;
    }

    public LogPanel(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT_HOTSPOTS);
    }

    // 设置日志数据
    private JournalMirror.Status loadStatus = JournalMirror.Status.IDLE;

    /** 已提交完整历史，包含空表。 */
    public boolean hasLoadedHistory() {
        return loadStatus == JournalMirror.Status.READY;
    }

    /** 在途编辑期间暂停列表行的备注入口。 */
    public void setNoteEditingAvailable(boolean available) {
        if (noteEditingAvailable == available) return;
        noteEditingAvailable = available;
        controlsDirty = true;
    }

    public void setLoadStatus(JournalMirror.Status status) {
        if (this.loadStatus == status) return;
        this.loadStatus = status;
        controlsDirty = true;
    }

    /** 同 UUID 保留行状态，时间或分组键变化时重新分页。 */
    public void setData(List<ExcavationLogEntry> history) {
        long revision = ++historyRevision;
        boolean regroup = false;
        boolean updated = false;
        for (ExcavationLogEntry entry : history) {
            UUID id = entry.entryId();
            LogEntryState row = entriesById.get(id);
            if (row == null) {
                row = new LogEntryState(entry);
                entriesById.put(id, row);
                timeOrder.add(row);
                regroup = true;
            } else if (row.entry != entry) {
                boolean moved = ENTRY_TIME_ORDER.compare(row.entry, entry) != 0;
                if (moved) timeOrder.remove(row);
                regroup |= moved || !groupKey(row.entry).equals(groupKey(entry));
                row.update(entry);
                if (moved) timeOrder.add(row);
                updated = true;
            }
            row.historyRevision = revision;
        }
        // 镜像已按 UUID 去重。只有旧 UUID 仍在索引时才需要扫描并移除旧行。
        if (entriesById.size() > history.size()) {
            var iterator = entriesById.values().iterator();
            while (iterator.hasNext()) {
                LogEntryState row = iterator.next();
                if (row.historyRevision == revision) continue;
                timeOrder.remove(row);
                selectedEntryIds.remove(row.entry.entryId());
                iterator.remove();
            }
            regroup = true;
        }
        if (regroup || updated) metrics.clear();
        if (regroup) rebuildDisplayRows();
        else if (updated) controlsDirty = true;
    }

    /** 同时应用排序方向与分组方式，布局重建只计算一次。 */
    public void setView(boolean descending, LogGrouper.GroupMode mode) {
        if (this.sortDescending == descending && this.groupMode == mode) return;
        this.sortDescending = descending;
        this.groupMode = mode;
        rebuildDisplayRows();
    }

    // 时间基准只影响时间分组。
    public void setReferenceGameTime(long gameTime) {
        if (referenceGameTime == gameTime) return;
        referenceGameTime = gameTime;
        if (groupMode == LogGrouper.GroupMode.TIME && !entriesById.isEmpty()) rebuildDisplayRows();
    }

    // 设置选中的日志条目 ID
    public void setSelectedEntryId(@Nullable UUID entryId) {
        this.selectedEntryId = entryId;
    }

    // 设置备注图标点击回调（列表页点击铅笔图标时触发，打开备注编辑界面）
    public void setNoteClickHandler(@Nullable Consumer<ExcavationLogEntry> handler) {
        this.noteClickHandler = handler;
    }

    public void setBatchSelectionMode(boolean enabled) {
        controlsDirty = true;
        this.batchSelectionMode = enabled;
        if (!enabled) {
            this.selectedEntryIds.clear();
            this.selectedPerGroup.clear();
        }
        this.selectedEntryId = null;
    }

    public boolean isBatchSelectionMode() {
        return this.batchSelectionMode;
    }

    public int getSelectedEntryCount() {
        return this.selectedEntryIds.size();
    }

    public List<UUID> getSelectedEntryIds() {
        return List.copyOf(this.selectedEntryIds);
    }

    // 恢复 resize 前的批量模式，并丢弃已不在当前表中的条目。
    public void restoreBatchSelection(boolean enabled, Collection<UUID> entryIds) {
        controlsDirty = true;
        this.batchSelectionMode = enabled;
        this.selectedEntryIds.clear();
        if (enabled) {
            for (UUID entryId : entryIds) {
                if (entriesById.containsKey(entryId)) selectedEntryIds.add(entryId);
            }
        }
        rebuildGroupSelection();
        if (enabled) this.selectedEntryId = null;
    }

    private String groupKey(ExcavationLogEntry entry) {
        return LogGrouper.groupKey(groupMode, entry, referenceGameTime);
    }

    private void rebuildDisplayRows() {
        controlsDirty = true;
        var sortedEntries = sortDescending ? timeOrder.descendingSet() : timeOrder;
        groupByEntry.clear();

        LinkedHashMap<String, List<LogEntryState>> groups = new LinkedHashMap<>();
        if (this.groupMode == LogGrouper.GroupMode.TIME) {
            // 时间桶的顺序跟随排序方向，维度和群系则沿用条目首次出现的顺序。
            List<LogGrouper.TimeBucket> buckets = List.of(LogGrouper.TimeBucket.values());
            for (LogGrouper.TimeBucket bucket : sortDescending ? buckets : buckets.reversed()) {
                groups.put(bucket.key(), new ArrayList<>());
            }
        } else if (this.groupMode == LogGrouper.GroupMode.NOTED) {
            // 已备注分组：固定 "已备注" 在前、"未备注" 在后
            groups.put("yes", new ArrayList<>());
            groups.put("no", new ArrayList<>());
        }
        for (LogEntryState state : sortedEntries) {
            String key = groupKey(state.entry);
            groupByEntry.put(state.entry.entryId(), key);
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(state);
        }

        this.displayRows.clear();
        for (var group : groups.entrySet()) {
            List<LogEntryState> entries = group.getValue();
            if (entries.isEmpty()) {
                continue;
            }
            this.displayRows.add(new GroupHeaderRow(group.getKey(), List.copyOf(entries)));
            for (LogEntryState state : entries) {
                this.displayRows.add(new EntryRow(state));
            }
        }

        this.pageRanges = buildPageRanges();
        this.pagination.pageCount();
        rebuildGroupSelection();
    }

    @Override
    public void render(GuiGraphics guiGraphics, Font font, UiPointer pointer) {
        int leftX = this.layout.rightPageX() + 8;
        int listStartY = noticeListTop();
        // 重置按钮悬停缓存（在 renderEntry 中重新填充）
        if (loadStatus != JournalMirror.Status.READY || this.displayRows.isEmpty()) {
            guiGraphics.drawString(font,
                    Component.translatable(switch (loadStatus) {
                        case IDLE, LOADING -> "screen.unsuspiciousblock.archaeology_journal.log_loading";
                        case FAILED -> "screen.unsuspiciousblock.archaeology_journal.log_load_failed";
                        case READY -> "screen.unsuspiciousblock.archaeology_journal.log_empty";
                    }),
                    leftX, listStartY, MUTED_COLOR, false);
            renderUntrackedNotice(guiGraphics, font, pointer);
            return;
        }

        // 计算当前页可见的 displayRows（混合高度）
        int availableHeight = availableListHeight();
        IntRange visible = computeVisibleRows(this.pagination.getPage());

        // 渲染当前页的行
        int yOffset = 0;
        for (int i = visible.start(); i < visible.end() && i < this.displayRows.size(); i++) {
            DisplayRow row = this.displayRows.get(i);
            int rowY = listStartY + yOffset;
            if (rowY + row.height() > listStartY + availableHeight) break;

            if (row instanceof GroupHeaderRow header) {
                renderGroupHeader(guiGraphics, font, leftX, rowY, header);
            } else if (row instanceof EntryRow(LogEntryState state)) {
                renderEntry(guiGraphics, font, leftX, rowY, state, pointer);
            }
            yOffset += row.height();
        }

        renderUntrackedNotice(guiGraphics, font, pointer);
    }

    // 提示行只陈述现状，tooltip 由宿主注册的热点控件提供。
    private void renderUntrackedNotice(GuiGraphics guiGraphics, Font font, UiPointer pointer) {
        UiRect bounds = noticeBounds();
        if (bounds == null) return;
        boolean hovered = pointer.allowed() && pointer.x() >= bounds.x() && pointer.x() < bounds.right()
                && pointer.y() >= bounds.y() && pointer.y() < bounds.y() + font.lineHeight + 1;
        this.noticeScrollTicks = hovered ? this.noticeScrollTicks + 1 : 0;
        TextScroll.drawWithEllipsis(guiGraphics, font, UntrackedCatalogNoticeClientState.line().getString(),
                bounds.x(), bounds.y(), bounds.width(), MUTED_COLOR, hovered, this.noticeScrollTicks, false);
    }

    // 渲染组头行
    private void renderGroupHeader(GuiGraphics guiGraphics, Font font, int leftX, int rowY, GroupHeaderRow header) {
        int bgX = leftX - 4;
        int bgW = JournalLayout.LOG_ENTRY_TEXTURE_WIDTH;
        int bgH = JournalLayout.LOG_GROUP_HEADER_HEIGHT;

        // 绘制暖色背景条（复用详情卡片颜色）
        guiGraphics.fill(bgX, rowY, bgX + bgW, rowY + bgH, JournalLayout.LOG_GROUP_HEADER_BG);
        // 顶部边框线
        guiGraphics.fill(bgX, rowY, bgX + bgW, rowY + 1, JournalLayout.LOG_GROUP_HEADER_BORDER);

        // 组名文本
        int textX = leftX + 2;
        if (this.batchSelectionMode) {
            boolean allSelected = selectedPerGroup.getOrDefault(header.groupName, 0) == header.entries.size();
            renderCheckbox(guiGraphics, leftX, rowY + 2, allSelected);
            textX += 11;
        }
        Component groupLabel = LogGrouper.groupHeader(
                this.groupMode, header.groupName, header.entries.size());
        guiGraphics.drawString(font, groupLabel, textX, rowY + 3,
                JournalLayout.LOG_GROUP_HEADER_COLOR, false);
    }

    @Override
    public boolean containsMouse(double mouseX, double mouseY) {
        return PagePanel.containsPageBounds(mouseX, mouseY,
                this.layout.rightPageX(), this.layout.rightPageY(),
                this.layout.rightPageRight(), this.layout.rightPageBottom());
    }

    private void toggleGroupSelection(String group, List<LogEntryState> entries) {
        boolean allSelected = selectedPerGroup.getOrDefault(group, 0) == entries.size();
        for (LogEntryState state : entries) {
            if (allSelected) selectedEntryIds.remove(state.entry.entryId());
            else selectedEntryIds.add(state.entry.entryId());
        }
        if (allSelected) selectedPerGroup.remove(group);
        else selectedPerGroup.put(group, entries.size());
    }

    private void toggleEntrySelection(UUID entryId) {
        int change = selectedEntryIds.add(entryId) ? 1 : -1;
        if (change < 0) selectedEntryIds.remove(entryId);
        selectedPerGroup.merge(groupByEntry.get(entryId), change, Integer::sum);
    }

    private void rebuildGroupSelection() {
        selectedPerGroup.clear();
        for (UUID id : selectedEntryIds) {
            selectedPerGroup.merge(groupByEntry.get(id), 1, Integer::sum);
        }
    }

    @Nullable
    public ExcavationLogEntry findEntry(UUID entryId) {
        LogEntryState state = entriesById.get(entryId);
        return state == null ? null : state.entry;
    }

    @Override
    public int pageCount() {
        return this.pagination.pageCount();
    }

    @Override
    public int getPage() {
        return this.pagination.getPage();
    }

    @Override
    public void changePage(int delta) {
        this.pagination.changePage(delta);
        controlsDirty = true;
    }

    @Override
    public void setPage(int page) {
        this.pagination.setPage(page);
        controlsDirty = true;
    }

    // 渲染单个日志条目
    private void renderEntry(GuiGraphics guiGraphics, Font font, int leftX, int rowY,
                             LogEntryState state, UiPointer pointer) {
        boolean hovered = pointer.contains(new UiRect(leftX - 4, rowY,
                JournalLayout.LOG_ENTRY_TEXTURE_WIDTH, JournalLayout.LOG_ROW_HEIGHT));
        boolean selected = this.batchSelectionMode
                ? this.selectedEntryIds.contains(state.entry.entryId())
                : state.entry.entryId().equals(this.selectedEntryId);

        if (!state.wasHovered && hovered) {
            state.scrollTicks = 0;
        }
        state.wasHovered = hovered;
        if (hovered) {
            state.scrollTicks++;
        }

        // 绘制圆角纹理背景：normal/hovered/selected
        int stateIdx = selected ? 2 : (hovered ? 1 : 0);
        int bgX = leftX - 4;
        guiGraphics.blit(ENTRY_TEXTURE, bgX, rowY,
                JournalLayout.LOG_ENTRY_TEXTURE_WIDTH, JournalLayout.LOG_ROW_HEIGHT,
                0, STATE_V[stateIdx],
                JournalLayout.LOG_ENTRY_TEXTURE_WIDTH, JournalLayout.LOG_ENTRY_STATE_HEIGHT,
                JournalLayout.LOG_ENTRY_TEXTURE_WIDTH, JournalLayout.LOG_ENTRY_TEXTURE_HEIGHT);

        // 选中态：左侧绘制 2px 色条，强化选中识别（贴背景左边缘）
        if (selected) {
            int barW = JournalLayout.LOG_LIST_SELECTED_BAR_WIDTH;
            guiGraphics.fill(bgX, rowY + 2, bgX + barW, rowY + JournalLayout.LOG_ROW_HEIGHT - 2,
                    JournalLayout.LOG_LIST_SELECTED_BAR_COLOR);
        }

        // 来源图标（竖直居中）
        var sourceStack = state.entry.lootSource() != null ? state.entry.lootSource().iconItem() : ItemStack.EMPTY;
        int textX = leftX;
        int textWidth = JournalLayout.LOG_ENTRY_TEXT_WIDTH;
        if (this.batchSelectionMode) {
            renderCheckbox(guiGraphics, textX, rowY + (JournalLayout.LOG_ENTRY_STATE_HEIGHT - UiAtlas.ICON_SIZE) / 2, selected);
            textX += 12;
            textWidth -= 12;
        }
        if (!sourceStack.isEmpty()) {
            int iconY = rowY + (JournalLayout.LOG_ROW_HEIGHT - JournalLayout.LOG_ENTRY_ICON_SIZE) / 2;
            int iconX = textX;
            UiRenderLayers.item(guiGraphics, new UiRect(iconX, iconY, 16, 16), local -> {
                local.renderItem(sourceStack, iconX, iconY);
                local.renderItemDecorations(font, sourceStack, iconX, iconY);
            });
            textX += JournalLayout.LOG_ENTRY_ICON_SIZE + JournalLayout.LOG_ENTRY_ICON_GAP;
            textWidth -= JournalLayout.LOG_ENTRY_ICON_SIZE + JournalLayout.LOG_ENTRY_ICON_GAP;
        }

        // 复制坐标按钮：第一行右侧
        int btnX = bgX + JournalLayout.LOG_ENTRY_TEXTURE_WIDTH
                - CopyCoordinateButton.WIDTH - JournalLayout.LOG_ENTRY_COPY_BTN_RIGHT_PAD;
        // 行1：时间（左侧，主色——最高优先级）；文案按语言缓存，不逐帧重解析翻译
        String timeText = entryTimeText(state);
        int timeMaxWidth = Math.max(0, btnX - textX - 4);
        int timeColor = selected ? SELECTED_TEXT_COLOR : JournalLayout.LOG_ENTRY_TIME_COLOR;
        UiTextMetrics.Measured time = hovered
                ? this.metrics.measure(font, timeText)
                : this.metrics.fit(timeText, timeMaxWidth, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, time.text(), time.width(),
                textX, rowY + 3, timeMaxWidth, timeColor, hovered, state.scrollTicks, false);

        // 行2：维度名称 + 坐标（坐标走统一格式化入口）
        String line2 = entryDimensionPosText(state);
        UiTextMetrics.Measured dimensionPos = hovered
                ? this.metrics.measure(font, line2)
                : this.metrics.fit(line2, textWidth, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, dimensionPos.text(), dimensionPos.width(),
                textX, rowY + 14, textWidth, JournalLayout.LOG_ENTRY_DIM_POS_COLOR, hovered, state.scrollTicks, false);

        // 已备注标记：右下角绘制备注铅笔图集图标，悬停时高亮提示可点击编辑（几何与命中盒同一来源）
        if (state.entry.hasNote() && !this.batchSelectionMode) {
            NoteBadge badge = noteBadge(bgX, rowY);
            UiRect hitBounds = badge.hitBounds();
            boolean badgeHovered = pointer.contains(hitBounds);
            if (badgeHovered) {
                guiGraphics.fill(hitBounds.x(), hitBounds.y(), hitBounds.right(),
                        hitBounds.bottom(), JournalLayout.LOG_ENTRY_NOTE_BADGE_BG_HOVER);
            }
            UiAtlas.icon(badgeHovered ? UiAtlas.Icon.NOTE_BADGE_HOVER : UiAtlas.Icon.NOTE_BADGE)
                    .render(guiGraphics, badge.x(), badge.y());
        }
    }

    private static void renderCheckbox(GuiGraphics guiGraphics, int x, int y, boolean checked) {
        UiAtlas.icon(checked ? UiAtlas.Icon.CHECKBOX_CHECKED : UiAtlas.Icon.CHECKBOX_UNCHECKED)
                .render(guiGraphics, x, y);
    }

    public boolean hasVisibleEntries() {
        return !this.displayRows.isEmpty();
    }

    private int computePageCount() {
        return Math.max(1, this.pageRanges.size());
    }

    /**
     * 备注铅笔图标的绘制位置与命中盒——绘制、悬停底色与点击命中共用同一几何来源（R-5）。
     */
    private record NoteBadge(int x, int y, UiRect hitBounds) {
    }

    // 行内备注图标的唯一几何来源：绘制、悬停底色与命中盒都从这里取
    private static NoteBadge noteBadge(int bgX, int rowY) {
        int badgeX = bgX + JournalLayout.LOG_ENTRY_TEXTURE_WIDTH - UiAtlas.ICON_SIZE - 3;
        int badgeY = rowY + JournalLayout.LOG_ENTRY_STATE_HEIGHT - UiAtlas.ICON_SIZE - 2;
        return new NoteBadge(badgeX, badgeY,
                new UiRect(badgeX - 1, badgeY - 1, UiAtlas.ICON_SIZE + 2, UiAtlas.ICON_SIZE + 2));
    }

    // 行文案按语言缓存：entry 数据不可变（位置/时间/维度都是值），同一实例只有语言会变。
    // 实例在 setData 中重建，因此换数据即天然失效。
    private static void syncEntryText(LogEntryState state) {
        Language language = Language.getInstance();
        if (language == state.cachedLanguage && state.timeText != null) {
            return;
        }
        state.cachedLanguage = language;
        state.timeText = JournalFormatHelper.formatGameTime(
                "screen.unsuspiciousblock.archaeology_journal.log_time_short",
                state.entry.createdGameTime(), state.entry.createdDayTime()).getString();
        var pos = state.entry.pos();
        state.dimensionPosText = JournalFormatHelper.formatDimensionName(state.entry.dimensionId())
                + " " + CopyCoordinateButton.formatCoordinates(pos.getX(), pos.getY(), pos.getZ());
    }

    private static String entryTimeText(LogEntryState state) {
        syncEntryText(state);
        return state.timeText;
    }

    private static String entryDimensionPosText(LogEntryState state) {
        syncEntryText(state);
        return state.dimensionPosText;
    }

    private static final class LogEntryState {
        private ExcavationLogEntry entry;
        private long historyRevision;
        private int scrollTicks;
        private boolean wasHovered;
        // 逐帧行文案缓存（语言失效点见 syncEntryText）
        private Language cachedLanguage;
        @Nullable
        private String timeText;
        @Nullable
        private String dimensionPosText;

        private LogEntryState(ExcavationLogEntry entry) {
            this.entry = entry;
        }

        private void update(ExcavationLogEntry entry) {
            this.entry = entry;
            cachedLanguage = null;
        }
    }
}
