package com.meteorite.unsuspiciousblock.client.ui.screen;

import com.meteorite.meteosuikit.api.control.UiActions;
import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiModal;
import com.meteorite.meteosuikit.api.control.UiModalStack;
import com.meteorite.meteosuikit.api.control.UiProgressBar;
import com.meteorite.meteosuikit.api.control.UiScreen;
import com.meteorite.meteosuikit.api.control.UiWidget;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInputScope;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiNavigationHistory;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiLayer;
import com.meteorite.meteosuikit.api.render.UiLayers;
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.keybind.ModKeyBindings;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.DetailStatus;
import com.meteorite.unsuspiciousblock.client.state.SimulationPreferenceStore;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.journal.JournalReadingState;
import com.meteorite.unsuspiciousblock.client.ui.journal.catalog.CatalogPanel;
import com.meteorite.unsuspiciousblock.client.ui.journal.catalog.CatalogToolbar;
import com.meteorite.unsuspiciousblock.client.ui.journal.catalog.JournalViewModel.RowLocation;
import com.meteorite.unsuspiciousblock.client.ui.journal.catalog.JournalViewModel;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.overlay.LootInvocationOverlay;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.ChildTableEntry;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.GridItem;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.GroupKey;
import com.meteorite.unsuspiciousblock.client.ui.panel.RightPageContainer;
import com.meteorite.unsuspiciousblock.client.ui.panel.WelcomeStatsPanel;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.CatalogSorter;
import com.meteorite.unsuspiciousblock.client.ui.support.ClientLootTableLanguageStore;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalMirror;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalSearchQuery;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalUiPreferencesStore;
import com.meteorite.unsuspiciousblock.client.ui.support.LogGrouper;
import com.meteorite.unsuspiciousblock.client.ui.support.UntrackedCatalogNoticeClientState;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalControls;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Preview;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.DeleteJournalLogPayload;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * 考古笔记主界面。
 */
public class ArchaeologyJournalScreen extends UiScreen {

    private static final String GITHUB_ISSUES_URL =
            "https://github.com/meteoritel/unsuspicious-block/issues";
    private static final String CURSEFORGE_URL =
            "https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block";
    private static final String MODRINTH_URL =
            "https://modrinth.com/mod/unsuspicious-block";
    private static final String HELP_WIKI_URL =
            "https://github.com/meteoritel/unsuspicious-block/wiki";
    private static final int NAVIGATION_HISTORY_CAPACITY = 64;
    // 预览已固定更新时间；同刻记录按摘要的创建时间和 UUID 排序规则取最新。
    private static final Comparator<ExcavationLogEntry> PREVIEW_RECENCY = Comparator
            .comparingLong((ExcavationLogEntry entry) -> entry.created().gameTime())
            .thenComparingLong(entry -> entry.created().dayTime())
            .thenComparing(ExcavationLogEntry::entryId);

    /** 最小画布宽度：书本纹理宽 + 右侧书签实际宽度，不足时由根统一缩放。 */
    @Override
    protected int minimumUiWidth() {
        return JournalLayout.TEXTURE_WIDTH + RightPageContainer.bookmarkWidth(font);
    }

    @Override
    protected int minimumUiHeight() {
        return JournalLayout.TEXTURE_HEIGHT;
    }

    private static final int WELCOME_LINK_BUTTON_SIZE = 20;
    private static final String PAGE_KEY = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int WELCOME_LINK_BUTTON_GAP = 4;

    private final JournalViewModel viewModel;
    private final CatalogToolbar catalogToolbar;
    private final LogToolbar logToolbar;

    private JournalBookBackground.BookLayout bookLayout;
    private CatalogPanel catalogPanel;
    private boolean arrangedCatalogHome;
    private RightPageContainer rightPage;
    private final UiControl emptyAction;
    private UiControl managementTab;
    private int noticeTotal;
    // 笔记业务浮层位于确认对话框下方。
    private final JournalOverlays overlays = new JournalOverlays();
    private WelcomeStatsPanel welcomeStatsPanel;
    private List<UiControl> externalLinkButtons = List.of();
    private int categoryFocusIndex;
    private int restoredCatalogScrollOffset;
    private long displayedLogRevision = -1;
    private long displayedLogEpoch = -1;
    private static final int CATALOG_PROGRESS_HEIGHT = 11;
    private final UiProgressBar catalogProgress =
            new UiProgressBar(JournalPalette.PROGRESS_STYLE, JournalPalette.PROGRESS_FILL_DONE);
    @Nullable
    private final ResourceLocation initialItemSearch;
    private boolean initialItemLocated;
    private final UiChildren<UiWidget> widgets = new UiChildren<>();
    private final List<UiWidget> widgetLayout = new ArrayList<>();
    private boolean preparingContent;
    private final JournalContent content = new JournalContent();
    private final UiInputScope scope = new UiInputScope(content);
    private final UiLayers layers = new UiLayers(new UiLayer(scope,
            (graphics, font, pointer, depth) -> renderBook(graphics, pointer), content));
    private final UiModalStack confirmations = new UiModalStack(() -> UnsuspiciousUiTheme.PARCHMENT);
    private final UiNavigationHistory<UiStateSnapshot> history =
            new UiNavigationHistory<>(NAVIGATION_HISTORY_CAPACITY);
    private long backRevision;

    private record NavigationKey(@Nullable RowLocation row, @Nullable LootInvocationAddress invocation, boolean home,
                                 @Nullable ResourceLocation category, RightPageContainer.Tab tab,
                                 boolean logDetail, @Nullable UUID logEntryId,
                                 @Nullable GroupKey activeItemGroup) {
    }

    private boolean trackNavigation(BooleanSupplier input) {
        UiStateSnapshot before = captureUiState();
        long revision = backRevision;
        boolean consumed = input.getAsBoolean();
        if (revision == backRevision && !navigationKey(before).equals(navigationKey(captureUiState()))) {
            history.push(before);
        }
        return consumed;
    }

    private static NavigationKey navigationKey(UiStateSnapshot state) {
        RightPageContainer.ReadingState reading = state.rightPage();
        return new NavigationKey(state.row(), state.invocation(), state.home(), state.category(), reading.tab(),
                reading.logDetail(), reading.logEntryId(), reading.activeItemGroup());
    }

    private boolean validNavigation(UiStateSnapshot state) {
        if (state.home()) return true;
        if (state.table() == null) {
            return viewModel.categoryViews().stream().anyMatch(category -> category.id().equals(state.category()));
        }
        return ArchaeologyJournalClientState.catalogTables().containsKey(state.table())
                && viewModel.isNavigationTargetValid(state.table());
    }

    // 回退事件的外层输入记录也要跳过，避免把刚离开的页面重新压回历史。
    private void goBack() {
        backRevision++;
        if (!history.back(this::validNavigation, this::restoreUiState)) onClose();
    }

    public ArchaeologyJournalScreen(@Nullable ResourceLocation initialItemSearch) {
        super(Component.translatable("screen.unsuspiciousblock.archaeology_journal.title"));
        this.viewModel = new JournalViewModel();
        this.catalogToolbar = new CatalogToolbar(this::rebuildViewModels, this::rebuildWidgets);
        this.logToolbar = new LogToolbar();
        this.initialItemSearch = initialItemSearch;
        scope.setEscape(this::onClose);
        scope.setNavigationBack(this::goBack);
        Font font = Minecraft.getInstance().font;
        UiRect unlaid = new UiRect(0, 0, 0, 0);
        emptyAction = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, Component.empty(), catalogToolbar::clearSearch);
        emptyAction.setLayoutKey("journal/empty-action");
        emptyAction.setVisible(false);
        installModalStack(confirmations);
    }

    @Override
    protected void init() {
        super.init();
        if (JournalClientConnection.supportsJournal()) ArchaeologyJournalClientState.retryReading();
        displayedLogRevision = -1;
        if (resumeStateEpoch != JournalClientConnection.epoch()) resumeState = null;
        this.bookLayout = currentBookLayout();
        this.overlays.setBounds(viewport().logicalWidth(), viewport().logicalHeight());
        this.rightPage = new RightPageContainer(this.bookLayout, this.overlays, scope, inputRouter());
        this.welcomeStatsPanel = new WelcomeStatsPanel(this.bookLayout, this.viewModel::canOpenFromWelcome,
                this::openWelcomeRecord, this::locateWelcomeItem);

        // 恢复上次关闭时持久化的 UI 状态
        restorePersistedUiState();

        if (this.initialItemSearch != null && resumeState == null) {
            JournalSearchQuery search = JournalSearchQuery.forItemId(this.initialItemSearch);
            this.catalogToolbar.setCurrentSearch(search);
            this.catalogToolbar.setSearchExpanded(true);
            this.viewModel.applyCatalogState(this.catalogToolbar.queryState());
        }

        this.viewModel.initRevisions();
        this.viewModel.restoreDirectoryState(
                JournalUiPreferencesStore.isLastDirectoryHome(),
                JournalUiPreferencesStore.getLastDirectoryCategory(),
                JournalUiPreferencesStore.getExpandedDirectoryTables());
        this.categoryFocusIndex = JournalUiPreferencesStore.getLastCategoryFocus();
        this.restoredCatalogScrollOffset = JournalUiPreferencesStore.getLastDirectoryPage();
        this.viewModel.applyCatalogState(this.catalogToolbar.queryState());
        this.viewModel.rebuildViewModels();
        positionWidgets(restoredCatalogScrollOffset, true);
        displayedGrid = null;
        updateItemGridPanel();
        if (resumeState != null) {
            restoreUiState(resumeState);
            restorePendingReading();
        } else if (initialItemSearch == null) {
            pendingReading = new PendingReading(JournalUiPreferencesStore.readingState(), null);
            restorePendingReading();
        }
    }

    // 从 ClientState 恢复跨打开/关闭的 UI 状态
    private void restorePersistedUiState() {
        // 恢复目录工具栏状态
        CatalogSorter.SortOrder savedCatalogSortOrder = JournalUiPreferencesStore.getLastCatalogSortOrder();
        if (savedCatalogSortOrder != null) {
            this.catalogToolbar.setCurrentSortOrder(savedCatalogSortOrder);
        }
        this.catalogToolbar.setSortDescending(JournalUiPreferencesStore.getLastCatalogSortDescending());
        this.catalogToolbar.setHideLocked(JournalUiPreferencesStore.getLastCatalogHideLocked());

        // 恢复日志工具栏状态
        this.logToolbar.setSortDescending(JournalUiPreferencesStore.getLastLogSortDescending());
        LogGrouper.GroupMode savedLogGroupMode = JournalUiPreferencesStore.getLastLogGroupMode();
        if (savedLogGroupMode != null) {
            this.logToolbar.setGroupMode(savedLogGroupMode);
        }
    }

    @Override
    public void removed() {
        JournalClientConnection.scenario().viewInvocation(null, null);
        resumeState = captureUiState();
        resumeStateEpoch = JournalClientConnection.epoch();
        JournalUiPreferencesStore.rememberReadingState(pendingReading != null ? pendingReading.state()
                : new JournalReadingState(resumeState.table(), resumeState.invocation(), resumeState.rightPage()));
        this.overlays.close();
        SimulationPreferenceStore.flush();
        JournalUiPreferencesStore.rememberDirectoryState(this.viewModel.isCategoryHomeMode(),
                this.viewModel.selectedCategory(), this.viewModel.expandedRoots(),
                this.catalogPanel != null ? this.catalogPanel.getScrollOffset() : 0, this.categoryFocusIndex);
        // 持久化目录工具栏状态
        JournalUiPreferencesStore.setLastCatalogSortOrder(this.catalogToolbar.currentSortOrder());
        JournalUiPreferencesStore.setLastCatalogSortDescending(this.catalogToolbar.sortDescending());
        JournalUiPreferencesStore.setLastCatalogHideLocked(this.catalogToolbar.hideLocked());
        this.catalogToolbar.setCurrentSearch(JournalSearchQuery.EMPTY);
        this.catalogToolbar.setSearchExpanded(false);
        // 持久化日志工具栏状态
        JournalUiPreferencesStore.setLastLogSortDescending(this.logToolbar.sortDescending());
        JournalUiPreferencesStore.setLastLogGroupMode(this.logToolbar.groupMode());
        JournalUiPreferencesStore.flushIfDirty();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected UiInputScope inputScope() {
        List<UiLayer> overlayLayers = overlays.layers();
        return overlayLayers.isEmpty() ? scope : overlayLayers.getLast().scope();
    }

    @Override
    protected void prepareUi() {
        if (rightPage == null) return;
        preparingContent = true;
        try {
            prepareContent();
        } finally {
            preparingContent = false;
        }
        publishMembers();
    }

    private void prepareContent() {
        JournalBookBackground.BookLayout nextLayout = currentBookLayout();
        if (!nextLayout.equals(bookLayout)) {
            this.bookLayout = nextLayout;
            rightPage.applyLayout(nextLayout);
            welcomeStatsPanel.applyLayout(nextLayout);
        }
        var navigationTarget = rightPage.consumeNavigationTarget();
        if (navigationTarget != null) chooseChildInvocation(navigationTarget);
        refreshAndSync();
        if (viewModel.isCategoryHome()) {
            welcomeStatsPanel.prepareUi(font);
        }
        rightPage.prepareUi();
        overlays.prepare(font);
        syncButtonState();
    }

    @Override
    protected void invalidateUiResources() {
        if (catalogPanel != null) catalogPanel.invalidateResources();
        if (rightPage != null) {
            rightPage.invalidateResources();
            rebuildViewModels();
        }
        overlays.invalidateResources();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        pendingReading = null;
        return trackNavigation(() -> {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE && !hasActiveModal() && overlays.dismissOnEscape(inputScope())) return true;
            if (super.keyPressed(keyCode, scanCode, modifiers)) return true;
            if (catalogToolbar.isSearchFocused()) return false;
            if (this.minecraft != null && this.minecraft.options.keyInventory.matches(keyCode, scanCode)) {
                onClose();
                return true;
            }
            return false;
        });
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        return trackNavigation(() -> super.keyReleased(keyCode, scanCode, modifiers));
    }

    // 分类首页按网格导航；目录列表使用上下选择、左右展开折叠，Page Up/Down 跨越一个视口。
    private boolean handleCatalogNavigation(int keyCode) {
        if (this.catalogPanel == null) return false;
        if (this.viewModel.isCategoryHome()) return handleCategoryNavigation(keyCode);
        if (this.viewModel.tableViews().isEmpty()) return false;
        return switch (keyCode) {
            case GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_W -> moveCatalogSelection(-1);
            case GLFW.GLFW_KEY_DOWN, GLFW.GLFW_KEY_S -> moveCatalogSelection(1);
            case GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_A -> {
                setCurrentExpansion(false);
                yield true;
            }
            case GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_KEY_D -> {
                setCurrentExpansion(true);
                yield true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                updateItemGridPanel();
                yield true;
            }
            case GLFW.GLFW_KEY_PAGE_UP -> moveCatalogViewport(-1);
            case GLFW.GLFW_KEY_PAGE_DOWN -> moveCatalogViewport(1);
            default -> false;
        };
    }

    private boolean handleCategoryNavigation(int keyCode) {
        int count = this.viewModel.categoryViews().size();
        if (count == 0) return false;
        int target = this.categoryFocusIndex;
        switch (keyCode) {
            case GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_A -> target--;
            case GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_KEY_D -> target++;
            case GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_W -> target -= 2;
            case GLFW.GLFW_KEY_DOWN, GLFW.GLFW_KEY_S -> target += 2;
            case GLFW.GLFW_KEY_PAGE_UP -> target -= this.catalogPanel.visibleItemCount();
            case GLFW.GLFW_KEY_PAGE_DOWN -> target += this.catalogPanel.visibleItemCount();
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                enterFocusedCategory();
                return true;
            }
            default -> {
                return false;
            }
        }
        this.categoryFocusIndex = Mth.clamp(target, 0, count - 1);
        this.catalogPanel.ensureIndexVisibleSmoothly(this.categoryFocusIndex);
        syncButtonState();
        return true;
    }

    private void enterFocusedCategory() {
        if (this.categoryFocusIndex < 0 || this.categoryFocusIndex >= this.viewModel.categoryViews().size()) return;
        this.viewModel.enterCategory(this.viewModel.categoryViews().get(this.categoryFocusIndex).id());
        rebuildWidgets();
    }

    private void setCurrentExpansion(boolean expanded) {
        int index = this.viewModel.selectedIndex();
        if (!this.viewModel.rowHasChildren(index) || this.viewModel.rowExpanded(index) == expanded) return;
        this.viewModel.toggleExpanded(index);
        rebuildViewModels();
    }

    private boolean moveCatalogSelection(int delta) {
        int currentIndex = this.viewModel.selectedIndex();
        setSelectedIndex(currentIndex < 0 ? 0 : currentIndex + delta);
        return true;
    }

    private boolean moveCatalogViewport(int delta) {
        int currentIndex = Math.max(0, this.viewModel.selectedIndex());
        int targetIndex = currentIndex + delta * this.catalogPanel.visibleItemCount();
        setSelectedIndex(targetIndex);
        return true;
    }

    /** 当前视口下的书本几何；书签宽度随语言变化，因此每次重算都带上最新宽度。 */
    private JournalBookBackground.BookLayout currentBookLayout() {
        return JournalBookBackground.compute(viewport().logicalWidth(), viewport().logicalHeight(),
                RightPageContainer.bookmarkWidth(font));
    }

    @Override
    protected void repositionElements() {
        JournalBookBackground.BookLayout nextLayout = currentBookLayout();
        this.overlays.setBounds(viewport().logicalWidth(), viewport().logicalHeight());
        if (nextLayout.equals(bookLayout)) return;
        this.bookLayout = nextLayout;
        this.rightPage.applyLayout(nextLayout);
        this.welcomeStatsPanel.applyLayout(nextLayout);
        positionWidgets(catalogPanel.getScrollOffset(), false);
        syncButtonState();
    }

    private void restoreUiState(UiStateSnapshot snapshot) {
        this.logToolbar.setSortDescending(snapshot.logSortDescending());
        this.logToolbar.setGroupMode(snapshot.groupMode());
        this.catalogToolbar.setCurrentSortOrder(snapshot.catalogSortOrder());
        this.catalogToolbar.setSortDescending(snapshot.catalogSortDescending());
        this.catalogToolbar.setCurrentSearch(snapshot.catalogSearch());
        this.catalogToolbar.setSearchExpanded(snapshot.catalogSearchExpanded());
        this.catalogToolbar.setHideLocked(snapshot.catalogHideLocked());
        this.viewModel.applyCatalogState(this.catalogToolbar.queryState());
        this.viewModel.restoreDirectoryState(snapshot.home(), snapshot.category(), snapshot.expanded());
        this.viewModel.rebuildViewModels();
        if (snapshot.row() != null) {
            int row = viewModel.findRow(snapshot.row());
            if (row < 0) row = viewModel.findNavigationRow(snapshot.table());
            if (row >= 0) viewModel.setSelectedIndex(row);
            viewModel.selectChildInvocation(snapshot.invocation());
        }

        positionWidgets(snapshot.catalogScrollOffset(), true);
        updateItemGridPanel();
        if (snapshot.table() != null && snapshot.rightPage().tab() == RightPageContainer.Tab.LOG
                && Objects.equals(snapshot.table(), viewModel.selectedTableId())) {
            pendingReading = new PendingReading(
                    new JournalReadingState(snapshot.table(), snapshot.invocation(), snapshot.rightPage()), null);
            rightPage.setActiveTab(RightPageContainer.Tab.LOG);
            refreshLogHistory();
            restorePendingReading();
        } else {
            restoreRightPage(snapshot.table(), snapshot.rightPage());
        }
        this.categoryFocusIndex = snapshot.categoryFocusIndex();
        if (this.catalogPanel != null) {
            this.catalogPanel.setScrollOffset(snapshot.catalogScrollOffset());
        }
        this.syncButtonState();
        if (snapshot.gridFocus() != null && hasSelectedTable() && Objects.equals(snapshot.table(), viewModel.selectedTableId())) {
            rightPage.restoreGridFocus(snapshot.gridFocus());
        }
    }

    @Override
    public void renderBackground(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    protected void renderUi(GuiGraphics guiGraphics, double mouseX, double mouseY, float partialTick) {
        List<UiLayer> topLayers = new ArrayList<>(overlays.layers());
        topLayers.addAll(confirmations.layers());
        layers.setOverlays(topLayers);
        layers.render(guiGraphics, font, mouseX, mouseY);
    }

    private void renderBook(GuiGraphics guiGraphics, UiPointer pointer) {
        JournalBookBackground.render(guiGraphics, this.bookLayout);
        renderCatalogArea(guiGraphics, pointer);
        if (!directoryReady()) {
            String key = !JournalClientConnection.supportsJournal() ? "incompatible"
                    : ArchaeologyJournalClientState.catalogCapacityExceeded() ? "catalog_capacity"
                    : ArchaeologyJournalClientState.readingFailed() ? "data_unavailable" : "welcome.loading";
            renderPageText(guiGraphics, Component.translatable(PAGE_KEY + key), bookLayout.rightPageX(),
                    bookLayout.rightPageY() + 90, bookLayout.rightPageWidth());
        } else if (viewModel.isCategoryHome()) {
            welcomeStatsPanel.render(guiGraphics, font, pointer);
        } else if (!hasSelectedTable()) {
            renderEmptyCategoryPage(guiGraphics);
        } else {
            rightPage.render(guiGraphics, font, pointer);
        }
        if (hasSelectedTable()) rightPage.renderControls(guiGraphics, font, pointer);
        for (UiWidget widget : widgets) if (widget.isVisible()) widget.render(guiGraphics, font, pointer);
        if (!UntrackedCatalogNoticeClientState.isEmpty()) {
            UiRect tab = managementTab.bounds();
            UiAtlas.icon(UiAtlas.Icon.NOTE_BADGE_HOVER).render(guiGraphics, tab.x(), tab.y());
        }
        UiTooltipPresenter.renderResolved(guiGraphics, font, pointer, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    // 检测服务端数据变更并按需刷新
    private void refreshAndSync() {
        // 搜索输入防抖：到点才提交一次，避免逐字符重建整份目录投影
        this.catalogToolbar.flushPendingSearchIfDue();
        JournalViewModel.Refresh refresh = this.viewModel.refreshIfNeeded();
        if (refresh == JournalViewModel.Refresh.CONTENT) {
            this.viewModel.applyCatalogState(this.catalogToolbar.queryState());
            this.viewModel.rebuildViewModels();
            syncCatalogProjection(false);
            this.updateItemGridPanel();
            restorePendingReading();
        } else if (refresh == JournalViewModel.Refresh.ORDER) {
            this.viewModel.reorderRows();
            syncCatalogProjection(false);
            updateItemGridPanel();
        } else if (refresh == JournalViewModel.Refresh.RIGHT_PAGE) {
            updateItemGridPanel();
        }
        refreshLogHistory();
    }

    private void refreshLogHistory() {
        JournalMirror mirror = JournalClientConnection.log();
        ResourceLocation table = hasSelectedTable() && rightPage.getActiveTab() == RightPageContainer.Tab.LOG
                ? viewModel.selectedTableId() : null;
        mirror.select(table);
        long epoch = JournalClientConnection.epoch();
        if (displayedLogEpoch == epoch && displayedLogRevision == mirror.detailRevision()) return;
        displayedLogEpoch = epoch;
        displayedLogRevision = mirror.detailRevision();
        rightPage.setLogHistory(mirror.status(), mirror.history());
        restorePendingReading();
        syncButtonState();
    }

    // 渲染左侧目录区域（滚动目录、解锁进度、空状态）
    private void renderCatalogArea(GuiGraphics guiGraphics, UiPointer pointer) {
        if (this.catalogPanel != null) {
            this.catalogPanel.render(guiGraphics, this.font, this.viewModel.selectedIndex(), pointer);
        }

        if (!directoryReady()) return;
        if (viewModel.totalTableCount() > 0 || viewModel.showingSearchResults()) {
            renderCatalogProgress(guiGraphics);
        }
        if (emptyCatalog()) {
            var reason = viewModel.emptyReason();
            String key = switch (reason) {
                case NO_MATCH -> "empty.no_match";
                case FILTERED -> "empty.filtered";
                case CATEGORY -> "category.no_discovered_entries";
            };
            int y = bookLayout.leftPageY() + 88;
            if (reason == JournalViewModel.EmptyReason.CATEGORY) {
                UiAtlas.UNKNOWN_ITEM.render(guiGraphics, bookLayout.leftPageX() + bookLayout.leftPageWidth() / 2 - 8, y - 24);
            }
            renderPageText(guiGraphics, Component.translatable(PAGE_KEY + key),
                    bookLayout.leftPageX(), y, bookLayout.leftPageWidth());
        }
    }

    private static boolean directoryReady() {
        return JournalClientConnection.supportsJournal() && !ArchaeologyJournalClientState.readingFailed()
                && ArchaeologyJournalClientState.isReadingReady();
    }

    private boolean emptyCatalog() {
        return viewModel.isCategoryHome() ? viewModel.categoriesFilteredOut() : viewModel.isEmpty();
    }

    private void renderPageText(GuiGraphics graphics, Component message, int x, int y, int width) {
        for (var line : font.split(message, width - 24)) {
            if (y + font.lineHeight > bookLayout.rightPageBottom() - 14) break;
            graphics.drawString(font, line, x + (width - font.width(line)) / 2, y,
                    UnsuspiciousUiTheme.PARCHMENT.textScheme().label(), false);
            y += font.lineHeight + 2;
        }
    }

    private void renderCatalogProgress(GuiGraphics graphics) {
        int unlocked = this.viewModel.displayedUnlockedTableCount();
        int total = this.viewModel.displayedTableCount();
        int x = this.bookLayout.leftPageX()
                + (this.bookLayout.leftPageWidth() - JournalLayout.CATALOG_TEXTURE_WIDTH) / 2
                + JournalLayout.CATALOG_X_OFFSET;
        int y = this.bookLayout.leftPageY() + JournalLayout.CATALOG_SUMMARY_Y - 1;
        int width = JournalLayout.CATALOG_TEXTURE_WIDTH;
        if (viewModel.showingSearchResults()) {
            var matched = Component.translatable(PAGE_KEY + "search_matches", viewModel.tableViews().size());
            graphics.drawString(font, matched, x + (width - font.width(matched)) / 2, y + 1,
                    JournalPalette.PROGRESS_TEXT, false);
            return;
        }
        Component label = Component.translatable(PAGE_KEY + "unlocked_tables", unlocked, total);
        double progress = total > 0 ? (double) unlocked / total : 0.0;
        catalogProgress.render(graphics, new UiRect(x, y, width, CATALOG_PROGRESS_HEIGHT),
                progress, false, Util.getMillis(), font, label, JournalPalette.PROGRESS_TEXT,
                total > 0 && unlocked >= total);
    }

    private void renderEmptyCategoryPage(GuiGraphics graphics) {
        if (viewModel.isEmpty() && viewModel.emptyReason() != JournalViewModel.EmptyReason.CATEGORY) return;
        int x = bookLayout.rightPageX();
        int width = bookLayout.rightPageWidth();
        var category = viewModel.showingSearchResults() ? null : viewModel.selectedCategoryView();
        if (category == null) {
            renderPageText(graphics, Component.translatable(PAGE_KEY + "category.locked"),
                    x, bookLayout.rightPageY() + 88, width);
            return;
        }
        int top = bookLayout.rightPageY() + 50;
        new UiIcon.Item(category.icon()).render(graphics, x + width / 2 - 8, top);
        var name = TextScroll.trimToWidth(font, category.name().getString(), width - 24, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, name, x + (width - font.width(name)) / 2, top + 24,
                UnsuspiciousUiTheme.PARCHMENT.textScheme().title(), false);
        int ruleY = top + 32 + font.lineHeight;
        graphics.fill(x + 24, ruleY, x + width - 24, ruleY + 1, JournalPalette.SEPARATOR);
        var hint = category.description().getString().isBlank()
                ? Component.translatable(PAGE_KEY + "category.locked") : category.description();
        renderPageText(graphics, hint, x, ruleY + 10, width);
    }

    private UiPointerHit catalogTooltip(UiPointerHit hit) {
        int index = hit.rowIndex(catalogPanel);
        if (viewModel.isCategoryHome() && index >= 0 && index < viewModel.categoryViews().size()) {
            var category = viewModel.categoryViews().get(index);
            List<Component> lines = List.of(
                    category.name().copy().withStyle(TooltipBuilder.TITLE),
                    category.description().copy().withStyle(TooltipBuilder.LABEL)
            );
            return hit.withTextTooltip(lines, catalogPanel.bounds());
        }
        if (index < 0 || index >= viewModel.tableViews().size() || !viewModel.tableViews().get(index).unlocked()) return hit;
        if (!viewModel.rowIsChild(index)) return hit;
        List<Component> parents = viewModel.rowReferencingParentNames(index);
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable("screen.unsuspiciousblock.archaeology_journal.child_references", parents.size())
                .withStyle(TooltipBuilder.TITLE));
        for (Component name : parents) {
            lines.add(Component.literal("• ").withStyle(TooltipBuilder.HINT)
                    .append(name.copy().withStyle(TooltipBuilder.BODY)));
        }
        lines.add(Component.translatable("screen.unsuspiciousblock.archaeology_journal.child_probability_short")
                .withStyle(TooltipBuilder.LABEL));
        return hit.withTextTooltip(lines, catalogPanel.bounds());
    }

    private @Nullable UiStateSnapshot resumeState;
    private long resumeStateEpoch;
    private @Nullable PendingReading pendingReading;

    private record PendingReading(JournalReadingState state, @Nullable Preview logPreview, long epoch) {
        private PendingReading(JournalReadingState state, @Nullable Preview logPreview) {
            this(state, logPreview, JournalClientConnection.epoch());
        }
    }

    private void restorePendingReading() {
        PendingReading pending = pendingReading;
        if (pending == null) return;
        if (pending.epoch() != JournalClientConnection.epoch()) {
            pendingReading = null;
            return;
        }
        if (!ArchaeologyJournalClientState.isReadingReady()) return;
        JournalReadingState target = pending.state();
        ResourceLocation table = target.table();
        Preview logPreview = pending.logPreview();
        UUID entryId = null;
        if (table == null) {
            viewModel.showCategoryHome();
            rebuildViewModels();
        } else if (viewModel.isNavigationTargetValid(table) || logPreview != null && viewModel.hasCatalogTable(table)) {
            if (!table.equals(viewModel.selectedTableId())) {
                int row = viewModel.findNavigationRow(table);
                if (row < 0 && catalogToolbar.effectiveSearch().isEmpty() && viewModel.prepareNavigationTo(table)) {
                    viewModel.rebuildViewModels();
                    row = viewModel.findNavigationRow(table);
                }
                if (row >= 0) viewModel.setSelectedIndex(row);
                syncCatalogProjection(true);
            }
            if (table.equals(viewModel.selectedTableId())) {
                viewModel.selectChildInvocation(target.invocation());
                updateItemGridPanel();
            }
            if (table.equals(viewModel.selectedTableId()) && target.rightPage().tab() == RightPageContainer.Tab.LOG) {
                rightPage.setActiveTab(RightPageContainer.Tab.LOG);
                JournalMirror mirror = JournalClientConnection.log();
                if (!mirror.isDisplaying(table) || mirror.status() == JournalMirror.Status.LOADING) return;
                if (logPreview != null && mirror.status() == JournalMirror.Status.READY) {
                    entryId = findPreviewEntryId(logPreview, mirror.history());
                }
            }
        }
        pendingReading = null;
        restoreRightPage(table, target.rightPage());
        if (entryId != null) rightPage.restoreLogSelection(entryId, true);
        syncButtonState();
    }

    private static @Nullable UUID findPreviewEntryId(Preview preview, List<ExcavationLogEntry> history) {
        return history.stream()
                .filter(entry -> entry.lastUpdated().equals(preview.updated()))
                .filter(entry -> entry.tableStack() == null || entry.tableStack().isEmpty()
                        || preview.tableId().equals(entry.tableStack().getFirst()))
                .filter(entry -> preview.loot().equals(entry.actualLoot().isEmpty() ? entry.expectedLoot() : entry.actualLoot()))
                .max(PREVIEW_RECENCY)
                .map(ExcavationLogEntry::entryId)
                .orElse(null);
    }

    private void restoreRightPage(@Nullable ResourceLocation table, RightPageContainer.ReadingState reading) {
        if (Objects.equals(table, viewModel.selectedTableId())) rightPage.restoreReadingState(reading);
        else rightPage.restoreReadingState(new RightPageContainer.ReadingState(reading.tab(),
                JournalReadingState.PagePositions.empty(), null, false, null, false, List.of(), reading.conditionOffsets()));
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        pendingReading = null;
        return trackNavigation(() -> super.mouseClicked(x, y, button));
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return trackNavigation(() -> super.mouseReleased(x, y, button));
    }

    // 书页内容与控件共用根命中；页内业务由当前页容器处理。
    private final class JournalContent implements UiInputContainer {
        private final UiChildren<UiInputTarget> members = new UiChildren<>();

        private void syncMembers() {
            List<UiInputTarget> next = new ArrayList<>();
            if (catalogPanel != null) next.add(catalogPanel);
            if (directoryReady() && viewModel.isCategoryHome() && welcomeStatsPanel != null) next.add(welcomeStatsPanel);
            else if (hasSelectedTable()) next.add(rightPage);
            next.add(widgets);
            inputRouter().replaceChildren(scope, members, next);
            members.setTabOrder(widgets, -1);
        }

        @Override
        public UiChildren<UiInputTarget> inputChildren() {
            return members;
        }

        @Override
        public UiPointerHit hitTest(double x, double y) {
            UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
            if (hit == null) {
                return null;
            }
            if (catalogPanel != null && hit.owns(catalogPanel)) {
                hit = catalogTooltip(hit);
            }
            return JournalRichTooltip.attachText(hit, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
        }

        @Override
        public boolean mousePressed(UiInputContext context) {
            boolean consumed = UiInputContainer.super.mousePressed(context);
            if (consumed && context.hits(rightPage)) {
                var target = rightPage.consumeNavigationTarget();
                if (target != null) chooseChildInvocation(target);
                syncButtonState();
            }
            return consumed;
        }

        @Override
        public boolean charTyped(char value, int modifiers) {
            pendingReading = null;
            return UiInputContainer.super.charTyped(value, modifiers);
        }

        @Override
        public boolean mouseScrolled(UiInputContext context, double sx, double sy) {
            if (UiInputContainer.super.mouseScrolled(context, sx, sy)) return true;
            if (!context.hits(rightPage)) return false;
            rightPage.handleScroll(sy);
            syncButtonState();
            return true;
        }
    }

    private void activateCatalog(CatalogPanel.ClickResult click, boolean shift) {
        int index = click.index();
        if (index < 0) return;
        if (viewModel.isCategoryHome()) {
            categoryFocusIndex = index;
            enterFocusedCategory();
        } else if (click.toggleExpansion()) {
            viewModel.setSelectedIndex(index);
            viewModel.toggleExpanded(index);
            rebuildViewModels();
        } else if (shift) {
            JournalUiPreferencesStore.toggleFavorite(viewModel.tableViews().get(index).id());
            rebuildViewModels();
        } else setSelectedIndex(index);
    }

    @Override
    protected void rebuildWidgets() {
        int previousCatalogScrollOffset = this.catalogPanel != null
                ? this.catalogPanel.getScrollOffset() : this.restoredCatalogScrollOffset;
        // 同步目录投影后统一提交视图，保留跨模式的目录偏移。
        this.rebuildViewModels(false);
        positionWidgets(previousCatalogScrollOffset, true);
        this.syncButtonState();
    }

    private void positionWidgets(int previousCatalogScrollOffset, boolean updateCatalogProjection) {
        widgetLayout.clear();

        // 右页 chrome 由容器统一持有，根只注册实际控件。
        this.rightPage.chromeControls().forEach(this::registerWidget);

        // 目录工具栏
        boolean categoryHomeMode = this.viewModel.isCategoryHomeMode();
        this.arrangedCatalogHome = categoryHomeMode;
        boolean showDirectoryBack = !categoryHomeMode;
        int toolbarOffset = categoryHomeMode ? 5 : 18;
        int searchRightEdge = categoryHomeMode
                ? CatalogPanel.CATEGORY_GRID_WIDTH
                : JournalLayout.CATALOG_TEXTURE_WIDTH - toolbarOffset;
        this.catalogToolbar.setHorizontalOffset(toolbarOffset);
        this.catalogToolbar.setExpandedSearchFieldWidth(searchRightEdge - JournalLayout.SEARCH_ICON_SIZE);
        this.catalogToolbar.createWidgets(this, this.bookLayout, this.font, categoryHomeMode);

        if (showDirectoryBack) {
            int backX = this.bookLayout.leftPageX()
                    + (this.bookLayout.leftPageWidth() - JournalLayout.CATALOG_TEXTURE_WIDTH) / 2
                    + JournalLayout.CATALOG_X_OFFSET;
            int backY = this.bookLayout.leftPageY() + JournalLayout.TOOLBAR_Y;
            Component backLabel = Component.translatable("screen.unsuspiciousblock.archaeology_journal.category.back");
            var directoryBack = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                    new UiRect(backX, backY, JournalLayout.SEARCH_ICON_SIZE, JournalLayout.SEARCH_ICON_SIZE),
                    font, UiAtlas.icon(UiAtlas.Icon.BACK), List.of(backLabel.copy().withStyle(TooltipBuilder.BODY)), () -> {
                        ResourceLocation current = this.viewModel.selectedCategory();
                        if (current != null) {
                            for (int index = 0; index < this.viewModel.categoryViews().size(); index++) {
                                if (this.viewModel.categoryViews().get(index).id().equals(current)) {
                                    this.categoryFocusIndex = index;
                                    break;
                                }
                            }
                        }
                        this.viewModel.showCategoryHome();
                        rebuildWidgets();
                    });
            directoryBack.setLayoutKey("journal/directory-back");
            this.registerWidget(directoryBack);
        }

        boolean isNewCatalogPanel = this.catalogPanel == null;
        if (isNewCatalogPanel) this.catalogPanel = new CatalogPanel(this.bookLayout);
        else this.catalogPanel.applyLayout(this.bookLayout);
        this.catalogPanel.setNavigation(this::handleCatalogNavigation);
        this.catalogPanel.setOnActivate(this::activateCatalog);
        CatalogPanel.Mode previousMode = catalogPanel.mode();
        if (updateCatalogProjection) publishCatalogProjection(true);
        if (isNewCatalogPanel || previousMode != catalogPanel.mode()) {
            catalogPanel.setScrollOffset(previousCatalogScrollOffset);
            catalogPanel.ensureIndexVisible(viewModel.isCategoryHome() ? categoryFocusIndex : viewModel.selectedIndex());
        }
        this.restoredCatalogScrollOffset = 0;

        // 日志工具栏
        this.logToolbar.createWidgets(this, this.bookLayout, this.rightPage.getLogPanel(),
                this::openLogRetentionConfig, this::toggleBatchSelection, this::confirmDeleteSelectedEntries,
                this::confirmClearCurrentTableLogs, this::confirmClearAllLogs);

        // 日志详情页返回按钮（kit 控件）
        this.rightPage.getLogDetailPanel().createBackButton(this::registerWidget,
                () -> this.rightPage.restoreLogSelection(null, false));

        // 日志详情页备注编辑按钮（kit 控件）
        this.rightPage.getLogDetailPanel().createNoteButton(this::registerWidget, this::openNoteEditor);

        // 日志详情页删除按钮（kit 控件）
        this.rightPage.getLogDetailPanel().createDeleteButton(this::registerWidget, this::confirmDeleteCurrentEntry);

        int sideTabX = Math.max(0, this.bookLayout.bookX()
                - JournalLayout.SIDE_TAB_WIDTH + JournalLayout.SIDE_TAB_OVERLAP);
        int managementY = this.bookLayout.bookY() + JournalLayout.SIDE_TAB_Y_OFFSET;
        Component managementLabel = Component.translatable("screen.unsuspiciousblock.loot_table_management.open");
        managementTab = JournalControls.sideTab(sideTabX, managementY,
                JournalLayout.SIDE_TAB_WIDTH, JournalLayout.SIDE_TAB_HEIGHT,
                UiAtlas.SideTabKind.MANAGEMENT, UiAtlas.Icon.GEAR, List.of(managementLabel), this::openManagement);
        managementTab.setLayoutKey("journal/management");
        noticeTotal = -1;
        this.registerWidget(managementTab);
        syncUntrackedNotice();
        int helpY = managementY + JournalLayout.SIDE_TAB_HEIGHT + JournalLayout.SIDE_TAB_GAP;
        this.registerWidget(JournalControls.sideTab(
                sideTabX, helpY,
                JournalLayout.SIDE_TAB_WIDTH, JournalLayout.SIDE_TAB_HEIGHT,
                UiAtlas.SideTabKind.HELP, UiAtlas.Icon.HELP_CREAM,
                buildHelpTooltipLines(),
                () -> confirmExternalLink(HELP_WIKI_URL)
        ));

        createExternalLinkButtons();

        registerWidget(emptyAction);

        // 日志列表页备注图标点击回调：直接打开备注编辑界面，无需进入详情页
        this.rightPage.getLogPanel().setNoteClickHandler(this::openNoteEditorForEntry);

        inputRouter().replaceChildren(scope, widgets, widgetLayout);
        if (!preparingContent) {
            publishMembers();
        }
    }

    private void createExternalLinkButtons() {
        int buttonY = this.bookLayout.rightPageBottom() - WELCOME_LINK_BUTTON_SIZE - 8;
        int right = this.bookLayout.rightPageRight() - 10;
        List<UiControl> buttons = new ArrayList<>(3);
        buttons.add(createExternalLinkButton(right - WELCOME_LINK_BUTTON_SIZE, buttonY,
                UiAtlas.EXTERNAL_MODRINTH, MODRINTH_URL,
                "screen.unsuspiciousblock.archaeology_journal.welcome.link.modrinth"));
        right -= WELCOME_LINK_BUTTON_SIZE + WELCOME_LINK_BUTTON_GAP;
        buttons.add(createExternalLinkButton(right - WELCOME_LINK_BUTTON_SIZE, buttonY,
                UiAtlas.EXTERNAL_CURSEFORGE, CURSEFORGE_URL,
                "screen.unsuspiciousblock.archaeology_journal.welcome.link.curseforge"));
        right -= WELCOME_LINK_BUTTON_SIZE + WELCOME_LINK_BUTTON_GAP;
        buttons.add(createExternalLinkButton(right - WELCOME_LINK_BUTTON_SIZE, buttonY,
                UiAtlas.EXTERNAL_GITHUB, GITHUB_ISSUES_URL,
                "screen.unsuspiciousblock.archaeology_journal.welcome.link.github_issues"));
        this.externalLinkButtons = List.copyOf(buttons);
    }

    private UiControl createExternalLinkButton(int x, int y, UiIcon icon,
                                               String url, String tooltipKey) {
        Component label = Component.translatable(tooltipKey);
        UiControl button = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(x, y, WELCOME_LINK_BUTTON_SIZE, WELCOME_LINK_BUTTON_SIZE),
                font, icon, List.of(label.copy().withStyle(TooltipBuilder.BODY),
                        Component.translatable("chat.link.open").withStyle(TooltipBuilder.HINT)), () -> confirmExternalLink(url));
        return registerWidget(button);
    }

    // 侧边帮助标签的使用说明；分条目排版并交代幸运/条件角标含义。
    private static List<Component> buildHelpTooltipLines() {
        String tooltipBase = "screen.unsuspiciousblock.archaeology_journal.help_tooltip";
        Component separator = Component.translatable("screen.unsuspiciousblock.archaeology_journal.help_tooltip.separator")
                .withStyle(TooltipBuilder.HINT);
        var lines = new ArrayList<Component>(List.of(
                Component.translatable(tooltipBase + ".title").withStyle(TooltipBuilder.TITLE),
                Component.empty(),
                Component.translatable(tooltipBase + ".favorite.label").withStyle(TooltipBuilder.ACCENT)
                        .append(separator.copy())
                        .append(Component.translatable(tooltipBase + ".favorite").withStyle(TooltipBuilder.BODY)),
                Component.translatable(tooltipBase + ".probability.label").withStyle(TooltipBuilder.ACCENT)
                        .append(separator.copy())
                        .append(Component.translatable(tooltipBase + ".probability.summary").withStyle(TooltipBuilder.BODY)),
                Component.translatable(tooltipBase + ".badge.label").withStyle(TooltipBuilder.ACCENT)
                        .append(separator.copy())
                        .append(Component.translatable(tooltipBase + ".badge").withStyle(TooltipBuilder.BODY)),
                Component.translatable(tooltipBase + ".sort.label").withStyle(TooltipBuilder.ACCENT)
                        .append(separator.copy())
                        .append(Component.translatable(tooltipBase + ".sort").withStyle(TooltipBuilder.BODY)),
                Component.empty()));
        lines.addAll(CatalogToolbar.searchHelp());
        Component lookupBody = ModKeyBindings.JOURNAL_OPEN.isUnbound()
                ? Component.translatable(tooltipBase + ".lookup.unbound").withStyle(TooltipBuilder.BODY)
                : Component.translatable(tooltipBase + ".lookup",
                        ModKeyBindings.JOURNAL_OPEN.getTranslatedKeyMessage().copy().withStyle(TooltipBuilder.ACCENT))
                        .withStyle(TooltipBuilder.BODY);
        lines.add(Component.translatable(tooltipBase + ".lookup.label").withStyle(TooltipBuilder.ACCENT)
                .append(separator.copy())
                .append(lookupBody));
        lines.add(Component.translatable(tooltipBase + ".wiki").withStyle(TooltipBuilder.HINT));
        return lines;
    }

    private void rebuildViewModels() {
        rebuildViewModels(true);
    }

    // 控件重建统一提交目录投影，普通数据刷新直接同步现有面板。
    private void rebuildViewModels(boolean syncCatalogPanel) {
        // 同步目录工具栏状态到 ViewModel（含防抖窗口内尚未提交的搜索草稿）
        this.viewModel.applyCatalogState(this.catalogToolbar.queryState());
        this.viewModel.rebuildViewModels();
        if (syncCatalogPanel) syncCatalogProjection(true);
        updateItemGridPanel();
        syncButtonState();
    }

    private void syncCatalogProjection(boolean revealSelection) {
        if (catalogPanel == null) return;
        if (arrangedCatalogHome != viewModel.isCategoryHomeMode()) {
            positionWidgets(catalogPanel.getScrollOffset(), true);
        } else {
            publishCatalogProjection(revealSelection);
        }
    }

    private void publishCatalogProjection(boolean revealSelection) {
        if (viewModel.isCategoryHome()) catalogPanel.setCategories(viewModel.categoryViews());
        else catalogPanel.setEntries(viewModel.selectedCategory(), viewModel.buildCatalogEntries());
        if (revealSelection) {
            catalogPanel.ensureIndexVisible(viewModel.isCategoryHome() ? categoryFocusIndex : viewModel.selectedIndex());
        }
    }

    private void publishMembers() {
        content.syncMembers();
        applySearchFocusRequest();
    }

    private void applySearchFocusRequest() {
        if (!catalogToolbar.isSearchFocusRequested()) return;
        catalogToolbar.clearSearchFocusRequest();
        if (catalogToolbar.searchExpanded()) {
            scope.refreshFocus();
            scope.focus().focusOn(catalogToolbar.searchField());
        }
    }

    @Override
    protected void setInitialFocus() {
        if (initialItemSearch != null && catalogToolbar.searchExpanded()) {
            scope.refreshFocus();
            scope.focus().focusOn(catalogToolbar.searchField());
        }
    }

    private @Nullable JournalViewModel.BuildGridResult displayedGrid;

    private void updateItemGridPanel() {
        ResourceLocation table = viewModel.selectedTableId();
        var session = JournalClientConnection.scenario();
        if (table != null && viewModel.isNavigationTargetValid(table)) {
            var row = viewModel.selectedLocation();
            var address = viewModel.selectedInvocation();
            if (address == null && row != null && !row.parentPath().isEmpty()) {
                session.viewTreeInvocation(row.table(), row.parentPath());
            } else {
                session.viewInvocation(table, address);
            }
        } else {
            session.viewInvocation(null, null);
        }
        JournalViewModel.BuildGridResult result = this.viewModel.buildGridItems();
        if (result == displayedGrid) return;
        displayedGrid = result;
        if (result == null) {
            this.rightPage.setTable(null, List.of(), List.of(), Map.of(), List.of(), 0, 0, true, DetailStatus.NONE);
        } else {
            DetailStatus detailStatus = session.detailStatus(result.tableId());
            this.rightPage.setTable(result.tableId(), result.gridItems(), result.childTables(), result.sourceGroups(), result.introItems(),
                    result.parsedCount(), result.totalCount(), result.candidatesComplete(), detailStatus);
            if (detailStatus == DetailStatus.READY && initialItemSearch != null && !initialItemLocated) {
                for (var entry : result.gridItems()) {
                    if (entry instanceof GridItem item && initialItemSearch.equals(item.id())) {
                        this.rightPage.locateGridTarget("item", item.signature().toStoredKey());
                        initialItemLocated = true;
                        break;
                    }
                }
            }

        }
    }

    private void chooseChildInvocation(ChildTableEntry child) {
        if (child.calls().size() == 1) {
            navigateToChildTable(child.calls().getFirst());
            return;
        }
        var choices = new ArrayList<LootInvocationOverlay.Choice>();
        for (int index = 0; index < child.calls().size(); index++) {
            var call = child.calls().get(index);
            choices.add(new LootInvocationOverlay.Choice("invocation:child:" + (index + 1),
                    call, child.callProbabilities().get(call.address())));
        }
        overlays.open(new LootInvocationOverlay(overlays, child.displayName(), choices, this::navigateToChildTable));
    }

    private void openWelcomeRecord(Preview preview) {
        if (!openWelcomeTable(preview.tableId())) return;
        rightPage.setActiveTab(RightPageContainer.Tab.LOG);
        pendingReading = new PendingReading(new JournalReadingState(preview.tableId(), viewModel.selectedInvocation(),
                rightPage.captureReadingState()), preview);
        refreshLogHistory();
    }

    private void locateWelcomeItem(ResourceLocation tableId, LootResultSignature signature) {
        if (openWelcomeTable(tableId)) rightPage.locateGridItem(signature);
    }

    private boolean openWelcomeTable(ResourceLocation tableId) {
        if (!viewModel.canOpenFromWelcome(tableId) || !viewModel.prepareNavigationTo(tableId)) return false;
        catalogToolbar.setCurrentSearch(JournalSearchQuery.EMPTY);
        catalogToolbar.setSearchExpanded(false);
        viewModel.applyCatalogState(catalogToolbar.queryState());
        viewModel.rebuildViewModels();
        int row = viewModel.findNavigationRow(tableId);
        if (row < 0) return false;
        viewModel.setSelectedIndex(row);
        syncCatalogProjection(true);
        updateItemGridPanel();
        syncButtonState();
        return true;
    }

    private void navigateToChildTable(LootInvocationRef ref) {
        if (JournalClientConnection.scenario().rebind(ref.address()) == null) return;
        ResourceLocation tableId = ref.address().tableId();
        RowLocation target = viewModel.prepareNavigationToChild(tableId);
        if (target == null) return;
        this.catalogToolbar.setCurrentSearch(JournalSearchQuery.EMPTY);
        if (catalogToolbar.hideLocked() && target.parentPath().stream().anyMatch(id -> !viewModel.isNavigationTargetValid(id))) {
            catalogToolbar.setHideLocked(false);
        }
        this.catalogToolbar.setSearchExpanded(false);
        this.rebuildWidgets();
        int targetRow = this.viewModel.findRow(target);
        if (targetRow < 0 && viewModel.prepareNavigationTo(tableId)) {
            rebuildWidgets();
            targetRow = viewModel.findNavigationRow(tableId);
        }
        if (targetRow >= 0) {
            viewModel.setSelectedIndex(targetRow);
            selectChildInvocation(ref);
            catalogPanel.ensureIndexVisibleSmoothly(targetRow);
        }
    }

    private void selectChildInvocation(LootInvocationRef ref) {
        if (JournalClientConnection.scenario().rebind(ref.address()) == null) return;
        viewModel.selectChildInvocation(ref.address());
        updateItemGridPanel();
        syncButtonState();
    }

    private void setSelectedIndex(int index) {
        if (this.viewModel.tableViews().isEmpty()) {
            this.viewModel.setSelectedIndex(-1);
            return;
        }
        this.viewModel.setSelectedIndex(Mth.clamp(index, 0, this.viewModel.tableViews().size() - 1));
        if (this.catalogPanel != null) {
            this.catalogPanel.ensureIndexVisibleSmoothly(this.viewModel.selectedIndex());
        }
        updateItemGridPanel();
        syncButtonState();
        var row = viewModel.selectedLocation();
        if (row != null && viewModel.isNavigationTargetValid(row.table())) {
            var calls = viewModel.treeCalls(row);
            if (calls.size() > 1) {
                var choices = new ArrayList<LootInvocationOverlay.Choice>();
                for (int call = 0; call < calls.size(); call++) {
                    choices.add(new LootInvocationOverlay.Choice("invocation:child:" + (call + 1), calls.get(call), null));
                }
                overlays.open(new LootInvocationOverlay(overlays, ClientLootTableLanguageStore.displayName(row.table()),
                        choices, this::selectChildInvocation));
            }
        }
    }

    public <T extends UiWidget> T registerWidget(T widget) {
        widgetLayout.add(widget);
        return widget;
    }

    private void syncButtonState() {
        boolean empty = directoryReady() && emptyCatalog();
        var reason = empty ? viewModel.emptyReason() : JournalViewModel.EmptyReason.CATEGORY;
        boolean actionable = reason != JournalViewModel.EmptyReason.CATEGORY;
        applyButtonState(emptyAction, actionable, actionable);
        if (actionable) {
            boolean filtered = reason == JournalViewModel.EmptyReason.FILTERED;
            String key = filtered ? "empty.show" : "empty.clear";
            var label = Component.translatable("screen.unsuspiciousblock.archaeology_journal." + key);
            boolean home = viewModel.isCategoryHome();
            int x = home ? bookLayout.leftPageX() : bookLayout.rightPageX();
            int width = home ? bookLayout.leftPageWidth() : bookLayout.rightPageWidth();
            emptyAction.setBounds(x + 16, bookLayout.rightPageY() + (home ? 120 : 94), width - 32, 18);
            emptyAction.configure(font, label, null, List.of(), filtered
                    ? catalogToolbar::toggleHideLocked : catalogToolbar::clearSearch);
            emptyAction.setAccessibleName(label);
        }

        boolean showRightPageTabs = hasSelectedTable();
        this.rightPage.setChromeAvailable(showRightPageTabs);

        boolean showExternalLinks = directoryReady() && viewModel.isCategoryHome();
        for (UiControl button : this.externalLinkButtons) {
            applyButtonState(button, showExternalLinks, showExternalLinks);
        }

        JournalMirror mirror = JournalClientConnection.log();
        var logs = rightPage.getLogPanel();
        boolean logReady = logs.hasLoadedHistory();
        boolean canEdit = logReady && !JournalClientConnection.isEditPending();
        logs.setNoteEditingAvailable(canEdit);
        ResourceLocation table = viewModel.selectedTableId();
        boolean showRetention = table != null && (mirror.summary(table) != null || viewModel.hasCatalogTable(table));
        logToolbar.syncVisibility(isLogListMode() && logReady, showRetention, logs.hasVisibleEntries(),
                mirror.totals().count() > 0, canEdit, logs.isBatchSelectionMode(), logs.getSelectedEntryCount());

        // 日志详情页返回/备注按钮可见性
        boolean isLogDetailMode = hasSelectedTable() && this.rightPage.isShowingLogDetail()
                && this.rightPage.getActiveTab() == RightPageContainer.Tab.LOG;
        applyButtonState(this.rightPage.getLogDetailPanel().getBackButton(), isLogDetailMode, isLogDetailMode);
        applyButtonState(this.rightPage.getLogDetailPanel().getNoteButton(), isLogDetailMode,
                isLogDetailMode && canEdit);
        applyButtonState(this.rightPage.getLogDetailPanel().getDeleteButton(), isLogDetailMode,
                isLogDetailMode && canEdit);
        syncUntrackedNotice();
    }

    private void openManagement() {
        Objects.requireNonNull(minecraft).setScreen(new LootTableManagementScreen(this));
    }

    private void syncUntrackedNotice() {
        boolean present = !UntrackedCatalogNoticeClientState.isEmpty();
        if (managementTab != null && noticeTotal != UntrackedCatalogNoticeClientState.total()) {
            noticeTotal = UntrackedCatalogNoticeClientState.total();
            var name = Component.translatable("screen.unsuspiciousblock.loot_table_management.open");
            List<Component> lines = new ArrayList<>();
            lines.add(name.copy().withStyle(TooltipBuilder.BODY));
            if (present) {
                lines.add(UntrackedCatalogNoticeClientState.line().copy().withStyle(TooltipBuilder.HINT));
                name.append(" · ").append(UntrackedCatalogNoticeClientState.line());
            }
            UiControls.configureIcon(managementTab, font, null, lines, this::openManagement);
            managementTab.setAccessibleName(name);
        }
    }

    private static void applyButtonState(@Nullable UiControl btn, boolean visible, boolean active) {
        if (btn != null) {
            btn.setVisible(visible);
            btn.setEnabled(active);
        }
    }

    // 日志控件统一使用这组状态判断，避免创建、同步和 tooltip 各自维护显示条件。
    private boolean hasSelectedTable() {
        var table = viewModel.selectedTable();
        return directoryReady() && !viewModel.isCategoryHome() && table != null && table.unlocked();
    }

    private boolean isLogListMode() {
        return hasSelectedTable() && this.rightPage != null
                && this.rightPage.getActiveTab() == RightPageContainer.Tab.LOG
                && !this.rightPage.isShowingLogDetail();
    }

    // 打开备注编辑子界面：取出当前详情页的 entry + tableId
    private void openNoteEditor() {
        var detail = this.rightPage.getLogDetailPanel();
        var entry = detail.getEntry();
        var tableId = detail.getTableId();
        if (entry == null || tableId == null) {
            return;
        }
        Objects.requireNonNull(this.minecraft, "minecraft must not be null while screen is active")
                .setScreen(new JournalLogNoteEditScreen(this, tableId, entry.entryId(), entry.note()));
    }

    // 从日志列表页备注图标直接打开编辑界面（不经过详情页）
    private void openNoteEditorForEntry(ExcavationLogEntry entry) {
        if (JournalClientConnection.isEditPending()) return;
        ResourceLocation tableId = this.viewModel.selectedTableId();
        if (tableId == null) {
            return;
        }
        Objects.requireNonNull(this.minecraft, "minecraft must not be null while screen is active")
                .setScreen(new JournalLogNoteEditScreen(this, tableId, entry.entryId(), entry.note()));
    }

    private void openLogRetentionConfig() {
        ResourceLocation tableId = this.viewModel.selectedTableId();
        if (tableId == null) {
            return;
        }
        var history = JournalClientConnection.log().summary(tableId);
        int retentionLimit = history != null
                ? history.retention()
                : JournalClientConnection.log().totals().limit();
        int entryCount = history != null ? history.count() : 0;
        Objects.requireNonNull(this.minecraft, "minecraft must not be null while screen is active")
                .setScreen(new JournalLogRetentionScreen(this, tableId, retentionLimit, entryCount));
    }

    private void toggleBatchSelection() {
        var logPanel = this.rightPage.getLogPanel();
        logPanel.setBatchSelectionMode(!logPanel.isBatchSelectionMode());
        this.rightPage.restoreLogSelection(null, false);
        syncButtonState();
    }

    private void confirmDeleteSelectedEntries() {
        ResourceLocation tableId = this.viewModel.selectedTableId();
        List<UUID> selectedEntryIds = this.rightPage.getLogPanel().getSelectedEntryIds();
        if (tableId == null || selectedEntryIds.isEmpty()) {
            return;
        }
        openDeleteConfirmation(
                Component.translatable(
                        "screen.unsuspiciousblock.archaeology_journal.log_delete.batch_title"),
                Component.translatable(
                        "screen.unsuspiciousblock.archaeology_journal.log_delete.batch_message",
                        selectedEntryIds.size()),
                () -> JournalClientConnection.delete(DeleteJournalLogPayload.batch(tableId, selectedEntryIds)));
    }

    // 二次确认后删除当前表中的单条日志
    private void confirmDeleteCurrentEntry() {
        var detail = this.rightPage.getLogDetailPanel();
        ExcavationLogEntry entry = detail.getEntry();
        ResourceLocation tableId = detail.getTableId();
        if (entry == null || tableId == null) {
            return;
        }
        openDeleteConfirmation(
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.entry_title"),
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.entry_message"),
                () -> JournalClientConnection.delete(List.of(DeleteJournalLogPayload.entry(tableId, entry.entryId()))));
    }

    // 二次确认后清空当前战利品表的全部日志历史
    private void confirmClearCurrentTableLogs() {
        ResourceLocation tableId = this.viewModel.selectedTableId();
        if (tableId == null) {
            return;
        }
        var history = JournalClientConnection.log().summary(tableId);
        int count = history != null ? history.count() : 0;
        openDeleteConfirmation(
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.table_title"),
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.table_message",
                        tableId.toString(), count),
                () -> JournalClientConnection.delete(List.of(DeleteJournalLogPayload.table(tableId))));
    }

    // 二次确认后清空当前玩家的全部日志历史
    private void confirmClearAllLogs() {
        int count = JournalClientConnection.log().totals().count();
        openDeleteConfirmation(
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.all_title"),
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.all_message", count),
                () -> JournalClientConnection.delete(List.of(DeleteJournalLogPayload.all())));
    }

    private void openDeleteConfirmation(Component title, Component message, Runnable confirmedAction) {
        confirmations.push(UiModal.create(() -> UnsuspiciousUiTheme.PARCHMENT, font).title(title).message(message)
                .confirm(Component.translatable("gui.yes"), confirmedAction::run)
                .cancel(Component.translatable("gui.cancel")));
    }

    private void confirmExternalLink(String url) {
        confirmations.push(UiModal.create(() -> UnsuspiciousUiTheme.PARCHMENT, font)
                .title(Component.translatable("chat.link.confirm"))
                .message(Component.literal(url))
                .confirm(Component.translatable("chat.link.open"), () -> Util.getPlatform().openUri(url))
                .confirm(Component.translatable("chat.copy"), () -> UiActions.copyToClipboard(url))
                .cancel(Component.translatable("gui.cancel")));
    }

    private UiStateSnapshot captureUiState() {
        ResourceLocation table = this.viewModel.selectedTableId();
        var ref = JournalClientConnection.scenario().visibleInvocation();
        var invocation = ref != null && ref.address().tableId().equals(table)
                ? ref.address() : viewModel.selectedInvocation();
        return new UiStateSnapshot(
                this.rightPage != null ? this.rightPage.captureReadingState() : RightPageContainer.ReadingState.empty(),
                this.catalogPanel != null ? this.catalogPanel.getScrollOffset() : 0,
                this.logToolbar.sortDescending(),
                this.logToolbar.groupMode(),
                this.catalogToolbar.currentSortOrder(),
                this.catalogToolbar.sortDescending(),
                this.catalogToolbar.effectiveSearch(),
                this.catalogToolbar.searchExpanded(),
                this.catalogToolbar.hideLocked(),
                viewModel.selectedLocation(),
                invocation,
                this.viewModel.isCategoryHomeMode(),
                this.viewModel.selectedCategory(),
                this.viewModel.expandedRoots(),
                rightPage == null ? null : rightPage.focusedGridKey(),
                this.categoryFocusIndex
        );
    }

    /** JEI 仅读取已提交的书页，在上层遮挡或指针捕获期间隐藏底层原料。 */
    public Optional<ItemStack> getHoveredItemStack(double mouseX, double mouseY) {
        if (!hasCommittedLayout() || activeInputScope() != scope || !scope.isActive()
                || scope.interaction().pointerTarget() != null) {
            return Optional.empty();
        }
        UiPointerHit hit = inspectPointerHit(mouseX, mouseY);
        if (hit == null) {
            return Optional.empty();
        }
        for (UiPointerHit.Row row : hit.rows()) {
            if (row.key() instanceof ItemStack stack && !stack.isEmpty()) {
                return Optional.of(stack);
            }
        }
        return Optional.empty();
    }

    /**
     * 历史回退、布局重建和子页返回共用同一份阅读快照。
     */
    private record UiStateSnapshot(
            RightPageContainer.ReadingState rightPage,
            int catalogScrollOffset,
            boolean logSortDescending,
            LogGrouper.GroupMode groupMode,
            CatalogSorter.SortOrder catalogSortOrder,
            boolean catalogSortDescending,
            JournalSearchQuery catalogSearch,
            boolean catalogSearchExpanded,
            boolean catalogHideLocked,
            @Nullable RowLocation row,
            @Nullable LootInvocationAddress invocation,
            boolean home,
            @Nullable ResourceLocation category,
            Set<ResourceLocation> expanded,
            @Nullable String gridFocus,
            int categoryFocusIndex
    ) {
        private @Nullable ResourceLocation table() {
            return row == null ? null : row.table();
        }
    }

}
