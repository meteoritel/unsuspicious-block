package com.meteorite.unsuspiciousblock.client.ui.journal.catalog;

import java.util.Locale;
import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen;
import com.meteorite.unsuspiciousblock.client.ui.support.CatalogSorter;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalSearchQuery;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 目录查询、排序与 kit 控件装配；搜索草稿按防抖窗口提交。
 */
public class CatalogToolbar {
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    // 搜索输入防抖窗口：逐字符提交会重建整份目录投影，200ms 内连打只提交一次
    private static final long SEARCH_DEBOUNCE_MILLIS = 200L;

    // 状态
    private JournalSearchQuery currentSearch = JournalSearchQuery.EMPTY;
    private CatalogSorter.SortOrder currentSortOrder = CatalogSorter.SortOrder.DEFAULT;
    private boolean sortDescending = false;
    private boolean searchExpanded = false;
    private boolean hideLocked = false;
    // 本次展开需要在控件创建后把宿主焦点交给搜索框（点击放大镜、C 键带物品打开）
    private boolean focusSearchOnCreate = false;
    // 已创建但尚未兑现的宿主焦点请求；宿主在鼠标事件尾部或重建后兑现并清理
    private boolean searchFocusRequested = false;
    // 防抖中的搜索草稿；null 表示当前没有未提交输入
    @Nullable
    private String pendingSearchText;
    private long pendingSearchChangedAt;
    private int horizontalOffset;
    private int expandedSearchFieldWidth = JournalLayout.SEARCH_FIELD_WIDTH;

    // widget 引用
    private UiControl sortButton;
    private UiControl sortOrderButton;
    private UiControl modeButton;
    private UiControl hideLockedButton;
    private UiTextInput searchField;

    // 回调
    private final Runnable onContentChanged;
    private final Runnable onLayoutChanged;

    public CatalogToolbar(Runnable onContentChanged, Runnable onLayoutChanged) {
        this.onContentChanged = onContentChanged;
        this.onLayoutChanged = onLayoutChanged;
    }

    // —— 状态访问器 ——

    public CatalogSorter.SortOrder currentSortOrder() {
        return currentSortOrder;
    }

    public boolean sortDescending() {
        return sortDescending;
    }

    public boolean searchExpanded() {
        return searchExpanded;
    }

    public void setCurrentSortOrder(CatalogSorter.SortOrder order) {
        this.currentSortOrder = order;
    }

    public void setSortDescending(boolean descending) {
        this.sortDescending = descending;
    }

    public void setCurrentSearch(JournalSearchQuery search) {
        this.currentSearch = search;
        syncSearchMode();
        // 从快照/外部恢复状态时丢弃尚未提交的草稿，避免旧输入在新状态下迟到生效
        this.pendingSearchText = null;
        if (searchField != null) {
            searchField.setOnValueChanged(null);
            searchField.setValue(search.rawQuery());
            searchField.setOnValueChanged(() -> onSearchChanged(searchField.value()));
        }
    }

    public void setSearchExpanded(boolean expanded) {
        this.searchExpanded = expanded;
        if (!expanded) {
            this.pendingSearchText = null;
            this.searchFocusRequested = false;
        }
    }

    public boolean hideLocked() {
        return hideLocked;
    }

    public void setHideLocked(boolean hideLocked) {
        this.hideLocked = hideLocked;
    }

    public UiTextInput searchField() {
        return searchField;
    }

    public boolean isSearchFocused() {
        return this.searchExpanded && this.searchField != null && this.searchField.isFocused();
    }

    // —— 搜索输入的防抖与焦点请求 ——

    /**
     * 含未提交草稿的当前搜索：宿主在目录动作前一律用它，避免读到防抖窗口内的旧值
     */
    public JournalSearchQuery effectiveSearch() {
        return this.pendingSearchText == null
                ? this.currentSearch : JournalSearchQuery.parse(this.pendingSearchText, currentSearch.range());
    }

    /**
     * 返回模型重建所需的同批查询输入，包含防抖中的有效草稿。
     */
    public CatalogQueryState queryState() {
        return new CatalogQueryState(this.effectiveSearch(), this.currentSortOrder,
                this.sortDescending, this.hideLocked);
    }

    /**
     * 防抖到点才提交搜索输入；由宿主逐帧调用
     */
    public void flushPendingSearchIfDue() {
        if (this.pendingSearchText == null
                || System.currentTimeMillis() - this.pendingSearchChangedAt < SEARCH_DEBOUNCE_MILLIS) {
            return;
        }
        String text = pendingSearchText;
        this.pendingSearchText = null;
        this.currentSearch = JournalSearchQuery.parse(text, currentSearch.range());
        syncSearchMode();
        this.onContentChanged.run();
    }

    /**
     * 是否存在等待宿主兑现的搜索框焦点请求
     */
    public boolean isSearchFocusRequested() {
        return this.searchFocusRequested;
    }

    /**
     * 作废未兑现的焦点请求：模态打开、收起搜索、切页与控件重建后由宿主调用
     */
    public void clearSearchFocusRequest() {
        this.searchFocusRequested = false;
    }

    // —— 事件处理 ——

    /**
     * 搜索框内容变化：只登记草稿，等防抖窗口到点或宿主显式提交
     */
    public void onSearchChanged(String text) {
        this.pendingSearchText = text;
        this.pendingSearchChangedAt = System.currentTimeMillis();
    }

    /**
     * 切换搜索框展开/收起
     */
    public void toggleSearch() {
        this.searchExpanded = !this.searchExpanded;
        if (this.searchExpanded) {
            this.focusSearchOnCreate = true;
        } else {
            this.setCurrentSearch(JournalSearchQuery.EMPTY);
            this.pendingSearchText = null;
            this.searchFocusRequested = false;
        }
        this.onLayoutChanged.run();
    }

    /**
     * 循环切换排序方式
     */
    public void cycleSortOrder() {
        this.currentSortOrder = this.currentSortOrder.next();
        if (this.sortButton != null) {
            UiControls.configureIcon(sortButton, Minecraft.getInstance().font,
                    UiAtlas.icon(sortOrderIcon(currentSortOrder)), sortOrderTooltipLines(currentSortOrder), this::cycleSortOrder);
        }
        this.onContentChanged.run();
    }

    /**
     * 切换正序/倒序
     */
    public void toggleSortDirection() {
        this.sortDescending = !this.sortDescending;
        if (this.sortOrderButton != null) {
            UiControls.configureIcon(sortOrderButton, Minecraft.getInstance().font,
                    UiAtlas.icon(sortDirectionIcon(sortDescending)), sortDirectionTooltipLines(sortDescending), this::toggleSortDirection);
        }
        this.onContentChanged.run();
    }

    /**
     * 切换是否隐藏未解锁条目
     */
    public void toggleHideLocked() {
        this.hideLocked = !this.hideLocked;
        if (this.hideLockedButton != null) {
            UiControls.configureIcon(hideLockedButton, Minecraft.getInstance().font,
                    UiAtlas.icon(hideLockedIcon(hideLocked)), hideLockedTooltipLines(hideLocked), this::toggleHideLocked);
            hideLockedButton.setAccessibleName(hideLockedTooltip(hideLocked));
        }
        this.onContentChanged.run();
    }

    private static UiAtlas.Icon sortOrderIcon(CatalogSorter.SortOrder order) {
        return switch (order) {
            case DEFAULT -> UiAtlas.Icon.SORT_DEFAULT;
            case NAME -> UiAtlas.Icon.SORT_NAME;
            case UNLOCK -> UiAtlas.Icon.SORT_UNLOCK;
            case ITEM_COUNT -> UiAtlas.Icon.SORT_ITEM_COUNT;
            case FAVORITE -> UiAtlas.Icon.SORT_FAVORITE;
            case UPDATE_TIME -> UiAtlas.Icon.SORT_UPDATE_TIME;
        };
    }

    private static UiAtlas.Icon sortDirectionIcon(boolean descending) {
        return descending ? UiAtlas.Icon.ARROW_DOWN : UiAtlas.Icon.ARROW_UP;
    }

    // 眼睛表示正在显示未解锁条目，划线眼睛表示正在隐藏
    private static UiAtlas.Icon hideLockedIcon(boolean hideLocked) {
        return hideLocked ? UiAtlas.Icon.HIDE_LOCKED : UiAtlas.Icon.SHOW_LOCKED;
    }

    // 隐藏未解锁按钮的 tooltip
    private static Component hideLockedTooltip(boolean hideLocked) {
        String key = hideLocked
                ? "screen.unsuspiciousblock.archaeology_journal.hide_locked.on"
                : "screen.unsuspiciousblock.archaeology_journal.hide_locked.off";
        return Component.translatable(key);
    }

    public void setSortingEnabled(boolean enabled) {
        boolean visible = enabled && !this.searchExpanded;
        if (this.sortButton != null) {
            this.sortButton.setEnabled(visible);
            this.sortButton.setVisible(visible);
        }
        if (this.sortOrderButton != null) {
            this.sortOrderButton.setEnabled(visible);
            this.sortOrderButton.setVisible(visible);
        }
    }

    public void setHorizontalOffset(int horizontalOffset) {
        this.horizontalOffset = horizontalOffset;
    }

    public void setExpandedSearchFieldWidth(int expandedSearchFieldWidth) {
        this.expandedSearchFieldWidth = Math.max(1, expandedSearchFieldWidth);
    }

    public void setCategoryHomeMode(boolean categoryHome) {
        setSortingEnabled(!categoryHome);
        if (this.hideLockedButton != null) {
            boolean visible = !categoryHome || searchExpanded;
            this.hideLockedButton.setEnabled(visible);
            this.hideLockedButton.setVisible(visible);
        }
    }

    // —— Widget 创建 ——

    /**
     * 创建所有目录工具栏 widget，通过 adder 回调注册到 Screen。
     *
     * @param screen     ArchaeologyJournalScreen，用于通过 registerWidget 注册 widget
     * @param bookLayout 书页布局
     * @param font       字体
     */
    public void createWidgets(ArchaeologyJournalScreen screen, JournalBookBackground.BookLayout bookLayout, Font font) {
        int toolbarY = bookLayout.leftPageY() + JournalLayout.TOOLBAR_Y;
        int toolbarX = bookLayout.leftPageX()
                + (bookLayout.leftPageWidth() - JournalLayout.CATALOG_TEXTURE_WIDTH) / 2
                + JournalLayout.CATALOG_X_OFFSET + this.horizontalOffset;

        String tooltipBase = "screen.unsuspiciousblock.archaeology_journal.search_tooltip";
        UiControl searchToggleButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(toolbarX, toolbarY, JournalLayout.SEARCH_ICON_SIZE, JournalLayout.SEARCH_ICON_SIZE),
                font, UiAtlas.icon(this.searchExpanded ? UiAtlas.Icon.CLOSE : UiAtlas.Icon.SEARCH),
                searchTooltipLines(tooltipBase), this::toggleSearch);
        searchToggleButton.setLayoutKey("journal/search-toggle");
        screen.registerWidget(searchToggleButton);

        // 排序图标按钮
        int sortOrderX = this.searchExpanded
                ? toolbarX + JournalLayout.SEARCH_ICON_SIZE + this.expandedSearchFieldWidth + JournalLayout.TOOLBAR_GAP
                : toolbarX + JournalLayout.SEARCH_ICON_SIZE + JournalLayout.TOOLBAR_GAP;
        this.sortButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(sortOrderX, toolbarY, JournalLayout.SORT_ICON_SIZE, JournalLayout.SORT_ICON_SIZE),
                font, UiAtlas.icon(sortOrderIcon(this.currentSortOrder)),
                sortOrderTooltipLines(this.currentSortOrder), this::cycleSortOrder);
        screen.registerWidget(this.sortButton);

        // 排序方向按钮
        int sortDirectionX = sortOrderX + JournalLayout.SORT_ICON_SIZE + JournalLayout.TOOLBAR_GAP;
        this.sortOrderButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(sortDirectionX, toolbarY, JournalLayout.SORT_ICON_SIZE, JournalLayout.SORT_ICON_SIZE),
                font, UiAtlas.icon(sortDirectionIcon(this.sortDescending)),
                sortDirectionTooltipLines(this.sortDescending), this::toggleSortDirection);
        screen.registerWidget(this.sortOrderButton);

        // 隐藏未解锁条目按钮
        int iconSize = JournalLayout.SORT_ICON_SIZE;
        int step = iconSize + JournalLayout.TOOLBAR_GAP;
        int searchEnd = toolbarX + JournalLayout.SEARCH_ICON_SIZE + expandedSearchFieldWidth;
        int hideLockedX = searchExpanded ? searchEnd - iconSize : sortDirectionX + step;
        this.hideLockedButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(hideLockedX, toolbarY, JournalLayout.SORT_ICON_SIZE, JournalLayout.SORT_ICON_SIZE),
                font, UiAtlas.icon(hideLockedIcon(this.hideLocked)),
                hideLockedTooltipLines(this.hideLocked), this::toggleHideLocked);

        if (searchField == null) {
            searchField = new UiTextInput(() -> UnsuspiciousUiTheme.PARCHMENT, font,
                    Component.translatable("screen.unsuspiciousblock.archaeology_journal.search_placeholder"))
                    .setMaxLength(256).setValue(currentSearch.rawQuery());
            searchField.setOnValueChanged(() -> onSearchChanged(searchField.value()));
        }
        searchField.setVisible(searchExpanded);
        searchField.setBounds(toolbarX + JournalLayout.SEARCH_ICON_SIZE, toolbarY,
                Math.max(0, expandedSearchFieldWidth - 2 * step), JournalLayout.SEARCH_BAR_HEIGHT);
        searchField.setLayoutKey("journal/search");
        screen.registerWidget(searchField);
        modeButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(hideLockedX - step, toolbarY, iconSize, iconSize), font, null, List.of(), this::cycleRange);
        modeButton.setLayoutKey("journal/search-mode");
        modeButton.setVisible(searchExpanded);
        syncSearchMode();
        screen.registerWidget(modeButton);
        hideLockedButton.setLayoutKey("journal/hide-locked");
        hideLockedButton.setAccessibleName(hideLockedTooltip(hideLocked));
        screen.registerWidget(hideLockedButton);
        searchFocusRequested = focusSearchOnCreate;
        focusSearchOnCreate = false;
    }

    private void cycleRange() {
        var query = effectiveSearch();
        setCurrentSearch(JournalSearchQuery.parse(query.rawQuery(), query.range().next()));
        onContentChanged.run();
    }

    /** 清空查询时保留玩家选择的输入范围。 */
    public void clearSearch() {
        setCurrentSearch(JournalSearchQuery.parse("", currentSearch.range()));
        onContentChanged.run();
    }

    private void syncSearchMode() {
        if (modeButton == null) {
            return;
        }
        var icon = switch (currentSearch.range()) {
            case COMBINED -> UiAtlas.Icon.SEARCH;
            case TABLE -> UiAtlas.Icon.SORT_DEFAULT;
            case ITEM -> UiAtlas.Icon.SORT_ITEM_COUNT;
        };
        String prefix = "screen.unsuspiciousblock.archaeology_journal.search_mode.";
        var name = Component.translatable(prefix + currentSearch.range().name().toLowerCase(Locale.ROOT));
        var hint = Component.translatable(prefix + "hint").withStyle(TooltipBuilder.HINT);
        UiControls.configureIcon(modeButton, Minecraft.getInstance().font, UiAtlas.icon(icon),
                List.of(name, hint), this::cycleRange);
        modeButton.setAccessibleName(name);
    }

    private static List<Component> searchTooltipLines(String tooltipBase) {
        return List.of(
                Component.translatable(tooltipBase).withStyle(TooltipBuilder.TITLE),
                Component.empty(),
                searchRuleLine(tooltipBase, "rule_table"),
                searchRuleLine(tooltipBase, "rule_mod"),
                searchRuleLine(tooltipBase, "rule_type"),
                searchRuleLine(tooltipBase, "rule_item"),
                searchRuleLine(tooltipBase, "rule_tag"),
                Component.empty(),
                Component.translatable(tooltipBase + ".toggle").withStyle(TooltipBuilder.HINT)
        );
    }

    private static Component searchRuleLine(String tooltipBase, String ruleKey) {
        return Component.translatable(tooltipBase + "." + ruleKey + ".syntax").withStyle(TooltipBuilder.ACCENT)
                .append(Component.literal(" - ").withStyle(TooltipBuilder.HINT))
                .append(Component.translatable(tooltipBase + "." + ruleKey + ".description")
                        .withStyle(TooltipBuilder.BODY));
    }

    private static List<Component> sortOrderTooltipLines(CatalogSorter.SortOrder order) {
        return List.of(
                CatalogSorter.sortOrderTooltip(order).copy().withStyle(TooltipBuilder.BODY),
                Component.translatable(KEY_PREFIX + "tooltip.cycle").withStyle(TooltipBuilder.HINT)
        );
    }

    private static List<Component> sortDirectionTooltipLines(boolean descending) {
        return List.of(
                CatalogSorter.sortDirectionTooltip(descending).copy().withStyle(TooltipBuilder.BODY),
                Component.translatable(KEY_PREFIX + "tooltip.toggle").withStyle(TooltipBuilder.HINT)
        );
    }

    private static List<Component> hideLockedTooltipLines(boolean hideLocked) {
        return List.of(
                hideLockedTooltip(hideLocked).copy().withStyle(hideLocked ? TooltipBuilder.ACCENT : TooltipBuilder.BODY),
                Component.translatable(KEY_PREFIX + "tooltip.toggle").withStyle(TooltipBuilder.HINT)
        );
    }

}
