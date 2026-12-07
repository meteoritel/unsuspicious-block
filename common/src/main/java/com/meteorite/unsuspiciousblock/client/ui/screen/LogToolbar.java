package com.meteorite.unsuspiciousblock.client.ui.screen;

import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.unsuspiciousblock.client.ui.journal.catalog.CatalogToolbar;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import com.meteorite.unsuspiciousblock.client.ui.panel.LogPanel;
import com.meteorite.unsuspiciousblock.client.ui.support.LogGrouper;
import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * 日志工具栏管理器。
 * <p>
 * 管理日志页面的排序方向/分组 widget 组及状态，
 * 与 {@link CatalogToolbar} 遵循相同的设计模式。
 */
public class LogToolbar {
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    // 状态
    private boolean sortDescending = true;
    private LogGrouper.GroupMode groupMode = LogGrouper.GroupMode.TIME;

    // widget 引用
    private UiControl sortDirBtn;
    private UiControl groupBtn;
    private UiControl batchSelectBtn;
    private UiControl executeBatchBtn;
    private Runnable onToggleBatch = () -> {
    };
    private UiControl clearAllBtn;
    private UiControl clearTableBtn;
    private UiControl retentionBtn;

    public LogToolbar() {
    }

    // —— 状态访问器 ——

    public boolean sortDescending() {
        return sortDescending;
    }

    public void setSortDescending(boolean descending) {
        this.sortDescending = descending;
    }

    public LogGrouper.GroupMode groupMode() {
        return groupMode;
    }

    public void setGroupMode(LogGrouper.GroupMode mode) {
        this.groupMode = mode;

    }

    // —— 事件处理 ——

    /**
     * 切换日志排序方向
     */
    public void toggleSortDirection(LogPanel logPanel) {
        this.sortDescending = !this.sortDescending;
        logPanel.setView(sortDescending, groupMode);
        if (this.sortDirBtn != null) {
            UiControls.configureIcon(sortDirBtn, Minecraft.getInstance().font,
                    UiAtlas.icon(sortDirectionIcon(sortDescending)), sortDirectionTooltipLines(sortDescending), () -> toggleSortDirection(logPanel));
        }
    }

    /**
     * 循环切换分组方式
     */
    public void cycleGroupMode(LogPanel logPanel) {
        this.groupMode = this.groupMode.next();
        logPanel.setView(sortDescending, groupMode);
        if (this.groupBtn != null) {
            UiControls.configureIcon(groupBtn, Minecraft.getInstance().font,
                    UiAtlas.icon(groupModeIcon(groupMode)), groupModeTooltipLines(groupMode), () -> cycleGroupMode(logPanel));
        }
    }

    // —— 图标 / tooltip —— 排序方向专用，从原 LogSorter 内联

    public static UiAtlas.Icon sortDirectionIcon(boolean descending) {
        return descending ? UiAtlas.Icon.ARROW_DOWN : UiAtlas.Icon.ARROW_UP;
    }

    public static Component sortDirectionTooltip(boolean descending) {
        String key = descending
                ? "screen.unsuspiciousblock.archaeology_journal.sort.descending"
                : "screen.unsuspiciousblock.archaeology_journal.sort.ascending";
        return Component.translatable(key);
    }

    // 将日志分组方式映射到对应的图集图标
    public static UiAtlas.Icon groupModeIcon(LogGrouper.GroupMode mode) {
        return switch (mode) {
            case TIME -> UiAtlas.Icon.CLOCK;
            case DIMENSION -> UiAtlas.Icon.DIMENSION;
            case BIOME -> UiAtlas.Icon.BIOME;
            case NOTED -> UiAtlas.Icon.PENCIL;
        };
    }

    // —— Widget 创建 ——

    /**
     * 在 Screen 上创建日志工具栏 widget。
     * visible 由 {@link #syncVisibility} 控制。
     */
    public void createWidgets(ArchaeologyJournalScreen screen, JournalBookBackground.BookLayout bookLayout,
                              LogPanel logPanel,
                              Runnable onOpenRetention, Runnable onToggleBatch, Runnable onExecuteBatch,
                              Runnable onClearTable, Runnable onClearAll) {
        Font font = Minecraft.getInstance().font;
        logPanel.setView(sortDescending, groupMode);
        this.onToggleBatch = onToggleBatch;
        int logToolbarY = bookLayout.rightPageY() + JournalLayout.LOG_LIST_LABEL_Y
                + (JournalLayout.LOG_SORT_ICON_SIZE - JournalLayout.SEARCH_QUICK_BAR_HEIGHT) / 2;
        int logToolbarLeftX = bookLayout.rightPageX() + 8;
        int logToolbarRightX = bookLayout.rightPageX() + bookLayout.rightPageWidth() - 8;

        // 排序方向按钮（最右侧）
        this.sortDirBtn = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(logToolbarRightX - JournalLayout.LOG_SORT_ICON_SIZE, logToolbarY,
                        JournalLayout.LOG_SORT_ICON_SIZE, JournalLayout.LOG_SORT_ICON_SIZE),
                font, UiAtlas.icon(sortDirectionIcon(this.sortDescending)),
                sortDirectionTooltipLines(this.sortDescending), () -> toggleSortDirection(logPanel));
        registerToolbarButton(screen, this.sortDirBtn);

        // 分组按钮
        int logGroupX = logToolbarRightX - JournalLayout.LOG_SORT_ICON_SIZE - JournalLayout.LOG_TOOLBAR_GAP
                - JournalLayout.LOG_GROUP_ICON_SIZE;
        this.groupBtn = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(logGroupX, logToolbarY, JournalLayout.LOG_GROUP_ICON_SIZE, JournalLayout.LOG_GROUP_ICON_SIZE),
                font, UiAtlas.icon(groupModeIcon(this.groupMode)),
                groupModeTooltipLines(this.groupMode), () -> cycleGroupMode(logPanel));
        registerToolbarButton(screen, this.groupBtn);

        // 清空操作与右侧视图设置排成一行。
        int clearAllX = logGroupX - JournalLayout.LOG_TOOLBAR_GAP - JournalLayout.LOG_GROUP_ICON_SIZE;
        this.clearAllBtn = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(clearAllX, logToolbarY, JournalLayout.LOG_GROUP_ICON_SIZE, JournalLayout.LOG_GROUP_ICON_SIZE),
                font, UiAtlas.icon(UiAtlas.Icon.TRASH_FULL),
                destructiveTooltipLines("screen.unsuspiciousblock.archaeology_journal.log_delete.all_tooltip"), onClearAll::run);
        registerToolbarButton(screen, clearAllBtn);

        int clearTableX = clearAllX - JournalLayout.LOG_TOOLBAR_GAP - JournalLayout.LOG_GROUP_ICON_SIZE;
        this.clearTableBtn = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(clearTableX, logToolbarY, JournalLayout.LOG_GROUP_ICON_SIZE, JournalLayout.LOG_GROUP_ICON_SIZE),
                font, UiAtlas.icon(UiAtlas.Icon.TRASH_EMPTY),
                destructiveTooltipLines("screen.unsuspiciousblock.archaeology_journal.log_delete.table_tooltip"), onClearTable::run);
        clearTableBtn.setLayoutKey("journal/log-clear-table");
        registerToolbarButton(screen, clearTableBtn);

        // 保留配置、批量选择、执行三个固定槽位，批量模式切换时布局不会跳动。
        int executeBatchX = logToolbarLeftX
                + (JournalLayout.LOG_GROUP_ICON_SIZE + JournalLayout.LOG_TOOLBAR_GAP) * 2;
        this.executeBatchBtn = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(executeBatchX, logToolbarY, JournalLayout.LOG_GROUP_ICON_SIZE, JournalLayout.LOG_GROUP_ICON_SIZE),
                font, UiAtlas.icon(UiAtlas.Icon.CHECK),
                destructiveTooltipLines("screen.unsuspiciousblock.archaeology_journal.log_delete.execute_batch_tooltip"), onExecuteBatch::run);
        registerToolbarButton(screen, this.executeBatchBtn);

        int batchSelectX = logToolbarLeftX + JournalLayout.LOG_GROUP_ICON_SIZE
                + JournalLayout.LOG_TOOLBAR_GAP;
        this.batchSelectBtn = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(batchSelectX, logToolbarY, JournalLayout.LOG_GROUP_ICON_SIZE, JournalLayout.LOG_GROUP_ICON_SIZE),
                font, UiAtlas.icon(UiAtlas.Icon.SQUARE),
                batchSelectTooltipLines(logPanel.isBatchSelectionMode()), onToggleBatch::run);
        registerToolbarButton(screen, this.batchSelectBtn);

        this.retentionBtn = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(logToolbarLeftX, logToolbarY, JournalLayout.LOG_GROUP_ICON_SIZE, JournalLayout.LOG_GROUP_ICON_SIZE),
                font, UiAtlas.icon(UiAtlas.Icon.GEAR),
                List.of(Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_retention.open_tooltip")
                        .withStyle(TooltipBuilder.BODY)), onOpenRetention::run);
        registerToolbarButton(screen, retentionBtn);
    }

    private static List<Component> sortDirectionTooltipLines(boolean descending) {
        return List.of(
                sortDirectionTooltip(descending).copy().withStyle(TooltipBuilder.BODY),
                Component.translatable(KEY_PREFIX + "tooltip.toggle").withStyle(TooltipBuilder.HINT)
        );
    }

    private static List<Component> groupModeTooltipLines(LogGrouper.GroupMode mode) {
        return List.of(
                LogGrouper.groupModeTooltip(mode).copy().withStyle(TooltipBuilder.BODY),
                Component.translatable(KEY_PREFIX + "tooltip.cycle").withStyle(TooltipBuilder.HINT)
        );
    }

    private static List<Component> batchSelectTooltipLines(boolean batchSelectionMode) {
        String key = batchSelectionMode
                ? "screen.unsuspiciousblock.archaeology_journal.log_delete.batch_exit_tooltip"
                : "screen.unsuspiciousblock.archaeology_journal.log_delete.batch_tooltip";
        return List.of(
                Component.translatable(key).withStyle(TooltipBuilder.BODY),
                Component.translatable(KEY_PREFIX + "tooltip.toggle").withStyle(TooltipBuilder.HINT)
        );
    }

    private static List<Component> destructiveTooltipLines(String key) {
        return List.of(Component.translatable(key).withStyle(TooltipBuilder.NEGATIVE));
    }

    // 所有日志工具栏按钮均从隐藏状态注册，只允许 syncVisibility 决定是否显示。
    private void registerToolbarButton(ArchaeologyJournalScreen screen, UiControl button) {
        button.setVisible(false);
        screen.registerWidget(button);
    }

    /**
     * 同步日志工具栏 widget 可见性
     */
    public void syncVisibility(boolean listReady, boolean tableEditable, boolean hasEntries, boolean hasAnyLogs,
                               boolean canEdit, boolean batchSelectionMode, int selectedEntryCount) {
        if (sortDirBtn == null) return;
        boolean showEntries = listReady && hasEntries;
        sortDirBtn.setVisible(showEntries);
        groupBtn.setVisible(showEntries);
        retentionBtn.setVisible(listReady && tableEditable);
        retentionBtn.setEnabled(canEdit);
        clearTableBtn.setVisible(showEntries);
        clearTableBtn.setEnabled(canEdit);
        clearAllBtn.setVisible(listReady && hasAnyLogs);
        clearAllBtn.setEnabled(canEdit);
        batchSelectBtn.setVisible(listReady && (hasEntries || batchSelectionMode));
        if (batchSelectBtn.isSelected() != batchSelectionMode) {
            batchSelectBtn.setSelected(batchSelectionMode);
            UiControls.configureIcon(batchSelectBtn, Minecraft.getInstance().font,
                    UiAtlas.icon(batchSelectionMode ? UiAtlas.Icon.GROUP : UiAtlas.Icon.SQUARE), batchSelectTooltipLines(batchSelectionMode), onToggleBatch::run);
        }
        executeBatchBtn.setVisible(showEntries && batchSelectionMode);
        executeBatchBtn.setEnabled(canEdit && selectedEntryCount > 0);
    }

}
