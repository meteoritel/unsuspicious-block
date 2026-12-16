package com.meteorite.unsuspiciousblock.client.ui.screen;

import com.meteorite.meteosuikit.api.control.UiActions;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;

import com.meteorite.meteosuikit.api.layout.UiFormLayout;
import com.meteorite.meteosuikit.api.layout.UiLinearLayout;
import com.meteorite.meteosuikit.api.text.TextMeasurer;
import net.minecraft.client.gui.Font;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiFormBody;
import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiModal;
import com.meteorite.meteosuikit.api.control.UiModalStack;
import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.control.UiThemedScreen;
import com.meteorite.meteosuikit.api.control.UiWidgetRow;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInputScope;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.control.UiWidget;
import com.meteorite.meteosuikit.api.style.UiThemeContext;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.support.ClientLootTableLanguageStore;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState.EditReply;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState.EditRequest;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState.TrackingResult;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingRules.TableEdit;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.Application;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.EditResult;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateTrackedLootTablePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootTableManagementPayload;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 战利品追踪管理；业务树和草稿归宿主，列表、输入与确认统一使用 kit。
 */
public final class LootTableManagementScreen extends UiThemedScreen {
    private static final int SCREEN_MARGIN = 6;
    private static final int MAX_PANEL_WIDTH = 520;
    private static final int MAX_PANEL_HEIGHT = 310;
    private static final int INNER_MARGIN = 10;
    private static final int COLUMN_GAP = 10;
    private static final int ROW_HEIGHT = 20;
    private static final int INDENT_WIDTH = 10;
    private static final int ROW_ICON_WIDTH = UiAtlas.ICON_SIZE + 1;
    private static final int ROW_ICON_TOP = (ROW_HEIGHT - UiAtlas.ICON_SIZE) / 2;
    private static final long DOUBLE_CLICK_MS = 250L;
    private static final String PREFIX = "screen.unsuspiciousblock.loot_table_management.";
    private final Screen parent;
    private final UiChildren<UiInputTarget> content = new UiChildren<>();
    private final UiInputScope scope = new UiInputScope(new UiInputContainer() {
        @Override
        public UiChildren<UiInputTarget> inputChildren() {
            return content;
        }

        /** 让数据行的表 ID 随指针命中结果进入统一的提示管线。 */
        @Override
        public @Nullable UiPointerHit hitTest(double x, double y) {
            UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
            if (hit == null) return null;
            for (UiPointerHit.Row row : hit.rows()) {
                if (row.owner() == list && row.key() instanceof TreeRow treeRow && treeRow.entry() != null) {
                    Component id = Component.literal(treeRow.entry().tableId().toString());
                    return hit.withTextTooltip(List.of(id), row.bounds());
                }
            }
            return hit;
        }

        @Override
        public boolean mousePressed(UiInputContext context) {
            for (UiPointerHit.Row hit : context.hit().rows()) {
                if (hit.owner() != list) continue;
                if (context.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
                pressTreeRow(hit, context.pointerX());
                return true;
            }
            lastFolderClick = null;
            return UiInputContainer.super.mousePressed(context);
        }
    });
    private final UiControlGroup controls = new UiControlGroup();
    private final UiControlGroup detailControls = new UiControlGroup();
    private final UiFormBody details;
    private final DetailSummary summary = new DetailSummary();
    private boolean detailsAssembled;
    private final UiModalStack modals = new UiModalStack(theme());
    private final UiListView<TreeRow> list;
    private final UiTextInput searchBox;
    private final LootTableNameEditor names;
    private final UiControl filterButton;
    private final UiWidgetRow searchRow = new UiWidgetRow(4, UiWidgetRow.Alignment.START);
    private UiControl backButton;
    private UiControl applyButton;
    private UiControl clearOverride;
    private UiControl copyId;
    private UiControl editRules;
    private UiControl editNames;
    private UiControl importButton;
    private final List<SyncLootTableManagementPayload.Entry> filteredEntries = new ArrayList<>();
    private final Set<String> ambiguousNames = new HashSet<>();
    private int pendingCount;
    private final List<TreeRow> visibleRows = new ArrayList<>();
    private final Set<String> expandedPaths = new HashSet<>();
    private @Nullable FolderClick lastFolderClick;
    private Filter filter = Filter.ALL;
    private boolean requested;
    private boolean rebuildingRows;
    private boolean namesOpen;
    private boolean flatResults;
    private long observedRevision = -1L;
    private @Nullable ResourceLocation selectedTableId;
    private @Nullable EditRequest<TrackingResult> pendingTrackingRequest;
    private @Nullable TrackingDraft trackingDraft;
    private @Nullable Component trackingStatus;

    public LootTableManagementScreen(Screen parent) {
        super(Component.translatable(PREFIX + "title"), new UiThemeContext<>(UnsuspiciousUiTheme.PARCHMENT));
        this.parent = parent;
        var font = Minecraft.getInstance().font;
        searchBox = new UiTextInput(theme(), font, Component.translatable(PREFIX + "search"));
        searchBox.setOnValueChanged(this::rebuildTree);
        names = new LootTableNameEditor(theme(), modals,
                () -> {
                    var entry = selectedEntry();
                    return entry == null ? null : entry.tableId();
                }, () -> height);
        list = new UiListView<>(theme(), (graphics, rowFont, row, index, rect, selected, hovered, focused) -> {
            int x = treeRowX(rect.x(), row);
            if (row.expandable()) {
                UiAtlas.icon(row.expanded() ? UiAtlas.Icon.TREE_EXPANDED : UiAtlas.Icon.TREE_COLLAPSED)
                        .render(graphics, x, rect.y() + ROW_ICON_TOP);
                x += ROW_ICON_WIDTH;
            }
            if (row.entry() != null) {
                UiAtlas.icon(row.entry().isCollected() ? UiAtlas.Icon.CHECK : UiAtlas.Icon.CLOSE)
                        .render(graphics, x, rect.y() + ROW_ICON_TOP);
                x += ROW_ICON_WIDTH;
            }
            int available = Math.max(0, rect.right() - x);
            boolean showId = row.entry() != null && (ambiguousNames.contains(row.label())
                    || !searchBox.value().isBlank() && row.entry().tableId().toString()
                            .contains(searchBox.value().strip().toLowerCase(Locale.ROOT)));
            int labelY = showId ? rect.y() + 1 : rect.y() + 6;
            graphics.drawString(rowFont, TextScroll.trimToWidth(rowFont, row.label(), available, TextScroll.DEFAULT_ELLIPSIS),
                    x, labelY, theme().get().textScheme().body(), false);
            if (showId) {
                graphics.drawString(rowFont, TextScroll.trimToWidth(rowFont, row.entry().tableId().toString(), available, TextScroll.DEFAULT_ELLIPSIS),
                        x, labelY + rowFont.lineHeight, theme().get().textScheme().hint(), false);
            }
        });
        list.setRowHeight(ROW_HEIGHT);
        list.setLayoutKey("management/tables");
        list.setItemKey(TreeRow::key);
        list.setOnSelectionChanged(index -> {
            if (rebuildingRows) return;
            TreeRow row = list.selectedItem();
            if (row != null && row.entry() != null) selectedTableId = row.entry().tableId();
            names.populateName();
            syncControls();
        });
        list.setOnActivate(row -> {
            if (row.expandable()) toggleExpanded(row);
        });
        details = new UiFormBody(theme(), TextMeasurer.of(font));
        filterButton = UiControls.button(theme(), UiControlRole.SECONDARY, new UiRect(0, 0, 0, 0),
                font, filterLabel(filter), this::chooseFilter);
        searchRow.add(searchBox, UiLinearLayout.Child.remain());
        searchRow.add(filterButton, UiLinearLayout.Child.fixed(72));
        content.addAll(List.of(searchRow, list, details, controls));
        scope.setEscape(this::onClose);
        scope.focus().setListener((previous, current) -> details.reveal(current));
        installModalStack(modals);
    }

    @Override
    protected void init() {
        controls.setTheme(theme());
        detailControls.setTheme(theme());
        controls.beginUpdate();
        detailControls.beginUpdate();
        configureControls();
        controls.endUpdate();
        detailControls.endUpdate();
        if (!detailsAssembled) {
            detailsAssembled = true;
            details.add(Component.empty(), summary, summary, List.of());
            details.add(Component.empty(), copyId, 20);
            details.add(Component.empty(), editRules, 20);
            details.add(Component.empty(), applyButton, 20);
            details.add(Component.empty(), clearOverride, 20);
            details.add(Component.empty(), editNames, 20);
            names.install(details);
        }
        if (!requested && Minecraft.getInstance().level != null) {
            requested = true;
            LootTableManagementClientState.requestSnapshot();
        }
        names.reopenDraft();
        refreshSnapshot();
        syncControls();
    }

    private void configureControls() {
        copyId = detailControls.obtain("copy-table-id");
        copyId.configure(font, Component.translatable(PREFIX + "copy_id"), null, List.of(), () -> {
            var entry = selectedEntry();
            if (entry == null) return;
            UiActions.copyToClipboard(entry.tableId().toString());
            UiActions.showActionBar(Component.translatable(PREFIX + "copied_id"));
        });
        editRules = detailControls.obtain("rules");
        applyButton = detailControls.obtain("tracking", UiControlRole.PRIMARY);
        editNames = detailControls.obtain("names");
        clearOverride = detailControls.obtain("clear-override");
        clearOverride.configure(font, Component.translatable(PREFIX + "clear_override"), null, List.of(),
                () -> submitTracking(TableEdit.CLEAR));
        importButton = controls.obtain("import");
        importButton.configure(font, Component.translatable(PREFIX + "import_json"), null, List.of(), names::importJson);
        backButton = controls.obtain("back");
        configureBackButton();
        editNames.configure(font, Component.translatable(PREFIX + "edit_names"), null, List.of(),
                () -> showNameEditor(true));
        for (UiControl control : List.of(copyId, editRules, applyButton, clearOverride, importButton, backButton, editNames)) {
            control.setFocusable(true);
        }
    }

    private void configureBackButton() {
        Component label = Component.translatable(namesOpen ? PREFIX + "show_tracking" : "gui.back");
        backButton.configure(font, label, null, List.of(), this::onClose);
    }

    private void chooseFilter() {
        UiListView<Filter> filters = new UiListView<>(theme(),
                (graphics, font, item, index, bounds, selected, hovered, focused) ->
                        graphics.drawString(font, filterLabel(item), bounds.x(), bounds.y() + 5,
                                theme().get().textScheme().body(), false));
        filters.setItems(List.of(Filter.values())).setSelectedIndex(filter.ordinal());
        modals.push(UiModal.create(theme(), font).title(Component.translatable(PREFIX + "filter.title"))
                .contentWidget(filters, 112)
                .confirm(Component.translatable("gui.done"), () -> {
                    Filter selected = filters.selectedItem();
                    if (selected == null) return;
                    filter = selected;
                    rebuildTree();
                }).cancel(Component.translatable("gui.cancel")));
    }

    @Override
    protected UiInputScope inputScope() {
        return scope;
    }

    @Override
    protected void prepareUi() {
        refreshSnapshot();
        syncControls();
    }

    @Override
    protected void invalidateUiResources() {
        names.invalidateResources();
        rebuildTree();
    }

    @Override
    protected void layoutUi() {
        int left = panelLeft();
        int top = panelTop();
        int detailsX = left + INNER_MARGIN + listWidth() + COLUMN_GAP;
        details.setBounds(detailsX + 3, top + 30, Math.max(0, detailsWidth() - 6), Math.max(0, panelHeight() - 70));
        int backY = top + panelHeight() - 28;
        int searchWidth = listWidth();
        searchRow.add(filterButton, UiLinearLayout.Child.fixed(Math.clamp(searchWidth - 4, 0, 72)));
        searchRow.setBounds(left + INNER_MARGIN, top + 29, searchWidth, 20);
        int actionWidth = Math.max(0, (detailsWidth() - 5) / 2);
        importButton.setBounds(detailsX, backY, actionWidth, 20);
        backButton.setBounds(detailsX + actionWidth + 5, backY, actionWidth, 20);
        syncListGeometry();
    }

    @Override
    protected void renderThemedBackground(GuiGraphics graphics, double x, double y, float delta) { }

    private void syncControls() {
        if (applyButton == null) return;
        var entry = selectedEntry();
        boolean canEditTable = entry != null && canEditTracking();
        boolean isRootCandidate = entry != null && entry.match().isRootCandidate();
        applyButton.setEnabled(canEditTable);
        applyButton.configure(font, Component.translatable(PREFIX
                + (isRootCandidate ? "exclude_root" : "include_root")), null, List.of(),
                () -> submitTracking(isRootCandidate ? TableEdit.EXCLUDE : TableEdit.INCLUDE));
        detailControls.obtain("tracking", isRootCandidate ? UiControlRole.SECONDARY : UiControlRole.PRIMARY);
        clearOverride.setEnabled(canEditTable && entry.hasExactOverride());
        var config = LootTableManagementClientState.configuration();
        List<Component> version = config == null ? List.of() : List.of(LootTrackingConfigScreen.applicationMessage(config));
        editRules.configure(font, Component.translatable(PREFIX + "world_rules"), null, version,
                () -> Minecraft.getInstance().setScreen(new LootTrackingConfigScreen(this)));
        editRules.setEnabled(pendingTrackingRequest == null);
        editRules.setVisible(!namesOpen);
        copyId.setVisible(!namesOpen && entry != null);
        boolean showChanges = !namesOpen && config != null && config.canEdit() && config.isWritable();
        applyButton.setVisible(showChanges);
        clearOverride.setVisible(showChanges && entry != null && entry.hasExactOverride());
        editNames.setVisible(!namesOpen);
        names.refreshControls(namesOpen);
        importButton.setVisible(namesOpen && LootTableManagementClientState.canEdit());
        importButton.setEnabled(names.canImport());
        summary.refresh();
    }

    @Override
    public void removed() {
        lastFolderClick = null;
        if (pendingTrackingRequest != null) pendingTrackingRequest.close();
        pendingTrackingRequest = null;
        trackingDraft = null;
        names.preserveDraft();
        if (requested) {
            LootTableManagementClientState.closeSnapshot();
            requested = false;
        }
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (!modals.isEmpty()) {
            modals.closeTop();
            return;
        }
        if (namesOpen) {
            showNameEditor(false);
            return;
        }
        names.requestClose(() -> Minecraft.getInstance().setScreen(parent));
    }

    private void showNameEditor(boolean open) {
        namesOpen = open;
        configureBackButton();
        syncControls();
        details.setOffset(0);
    }

    @Override
    protected void renderThemedUi(GuiGraphics graphics, double x, double y, float delta) {
        int left = panelLeft();
        int top = panelTop();
        int pWidth = panelWidth();
        int pHeight = panelHeight();

        // 羊皮纸档案台大底板
        ScenarioUi.renderPage(graphics, new UiRect(left, top, pWidth, pHeight));
        graphics.fill(left + 8, top + 23, left + pWidth - 8, top + 24, JournalPalette.SEPARATOR);
        graphics.fill(left + 8, top + pHeight - 34, left + pWidth - 8, top + pHeight - 33, JournalPalette.SEPARATOR);

        // 右侧表单区域轻量卡片衬底
        int detailsX = left + INNER_MARGIN + listWidth() + COLUMN_GAP;
        JournalPalette.drawStatPill(graphics, detailsX - 3, top + 27, detailsWidth() + 6, pHeight - 64, false);

        graphics.drawCenteredString(font, title, width / 2, top + 8, theme().get().textScheme().title());
        UiPointer pointer = scope.pointer(x, y).resolve(content);
        list.render(graphics, font, pointer);
        searchRow.render(graphics, font, pointer);
        details.render(graphics, font, pointer);
        controls.render(graphics, font, pointer);
        UiTooltipPresenter.renderActive(graphics, font, scope, x, y, theme().get());
        modals.render(graphics, font, UiPointer.at(x, y));
    }

    private void syncListGeometry() {
        list.setBounds(panelLeft() + INNER_MARGIN, panelTop() + 55,
                listWidth(), Math.max(0, panelHeight() - 88));
    }

    private int panelWidth() {
        return Math.clamp(width - SCREEN_MARGIN * 2, 0, MAX_PANEL_WIDTH);
    }

    private int panelHeight() {
        return Math.clamp(height - SCREEN_MARGIN * 2, 0, MAX_PANEL_HEIGHT);
    }

    private int panelLeft() {
        return (width - panelWidth()) / 2;
    }

    private int panelTop() {
        return (height - panelHeight()) / 2;
    }

    private int detailsWidth() {
        return Math.max(0, (panelWidth() - INNER_MARGIN * 2 - COLUMN_GAP) * 42 / 100);
    }

    private int listWidth() {
        return Math.max(0, panelWidth() - INNER_MARGIN * 2 - COLUMN_GAP - detailsWidth());
    }

    record DetailLine(Component text, int color) {
    }

    private final class DetailSummary implements UiWidget, UiFormLayout.Control {
        private UiRect bounds = new UiRect(0, 0, 0, 0);
        private List<DetailLine> content = List.of();
        private List<DetailLine> wrapped = List.of();

        private void refresh() {
            List<DetailLine> next = new ArrayList<>();
            var selected = selectedEntry();
            if (selected != null) {
                next.add(new DetailLine(Component.literal(displayName(selected.tableId())), theme().get().textScheme().title()));
                next.add(new DetailLine(Component.literal(selected.tableId().toString()), theme().get().textScheme().label()));
                String match = selected.match().name().toLowerCase(Locale.ROOT);
                String catalog = selected.isCatalogRoot() ? "root" : selected.isCollected() ? "child"
                        : selected.foldedHosts().isEmpty() ? "absent" : "folded";
                next.add(new DetailLine(Component.translatable(PREFIX + "catalog." + catalog),
                        selected.isCollected() ? theme().get().textScheme().positive() : theme().get().textScheme().hint()));
                next.add(new DetailLine(Component.translatable(PREFIX + "match." + match), theme().get().textScheme().label()));
                selected.parents().forEach(id -> next.add(new DetailLine(
                        Component.translatable(PREFIX + "parent", displayName(id)), theme().get().textScheme().label())));
                selected.foldedHosts().forEach(id -> next.add(new DetailLine(
                        Component.translatable(PREFIX + "folded_host", displayName(id)), theme().get().textScheme().label())));
                if (!selected.selectors().isEmpty()) {
                    next.add(new DetailLine(Component.literal(String.join(", ", selected.selectors())),
                            theme().get().textScheme().hint()));
                }
            }
            if (selected == null) {
                next.add(new DetailLine(Component.translatable(PREFIX + "details"), theme().get().textScheme().title()));
            }
            if (namesOpen) next.addAll(names.summary());
            var config = LootTableManagementClientState.configuration();
            if (config != null && !config.canEdit()) {
                next.add(new DetailLine(Component.translatable("unsuspiciousblock.config.loot_tracking.read_only"),
                        theme().get().textScheme().hint()));
            }
            if (config != null && config.application() != Application.APPLIED) {
                String key = config.application() == Application.PENDING ? "catalog.pending" : "catalog.failed";
                next.add(new DetailLine(Component.translatable(PREFIX + key), theme().get().textScheme().accent()));
            }
            if (trackingStatus != null) next.add(new DetailLine(trackingStatus, theme().get().textScheme().accent()));
            if (next.equals(content)) return;
            content = List.copyOf(next);
            details.invalidateLayout();
        }

        @Override
        public int preferredWidth(int width) {
            return width;
        }

        @Override
        public int measureHeight(int width) {
            TextMeasurer text = TextMeasurer.of(Minecraft.getInstance().font);
            List<DetailLine> result = new ArrayList<>();
            for (DetailLine line : content)
                for (Component fragment : text.wrap(line.text(), width))
                    result.add(new DetailLine(fragment, line.color()));
            wrapped = List.copyOf(result);
            return wrapped.size() * (text.lineHeight() + 3);
        }

        @Override
        public UiRect bounds() {
            return bounds;
        }

        @Override
        public void setBounds(int x, int y, int width, int height) {
            bounds = new UiRect(x, y, width, height);
        }

        @Override
        public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
            int y = bounds.y();
            for (DetailLine line : wrapped) {
                graphics.drawString(font, line.text(), bounds.x(), y, line.color(), false);
                y += font.lineHeight + 3;
            }
        }
    }

    private void refreshSnapshot() {
        names.receiveResults();
        var reply = pendingTrackingRequest == null ? null : pendingTrackingRequest.poll();
        if (reply != null) {
            TrackingDraft draft = trackingDraft;
            pendingTrackingRequest = null;
            trackingDraft = null;
            switch (reply) {
                case EditReply.Failed(var reason) -> trackingStatus = LootTrackingConfigScreen.resultMessage(reason);
                case EditReply.Finished(var result) -> {
                    trackingStatus = LootTrackingConfigScreen.resultMessage(result.status());
                    if (result.preview() != null && draft != null) {
                        LootTrackingPreviewDialog.open(modals, theme(), font, height, result.preview(), () -> {
                            pendingTrackingRequest = LootTableManagementClientState.submit(
                                    draft.revision(), draft.resourceRevision(), draft.edit());
                            trackingStatus = LootTrackingConfigScreen.resultMessage(EditResult.SAVED);
                        });
                    }
                }
            }
        }
        long revision = LootTableManagementClientState.revision();
        if (revision != this.observedRevision) {
            this.observedRevision = revision;
            pendingCount = (int) LootTableManagementClientState.entries().stream().filter(Filter.PENDING::matches).count();
            rebuildTree();
        }
    }

    private void rebuildTree() {
        TreeRow selectedRow = list.selectedItem();
        String selectedKey = selectedRow != null && selectedRow.entry() == null ? selectedRow.key() : null;
        String query = searchBox.value().trim().toLowerCase(Locale.ROOT);
        boolean flat = filter == Filter.RECENT || filter == Filter.PENDING || !query.isEmpty();
        if (!flat && flatResults && selectedTableId != null) expandPathTo(selectedTableId);
        flatResults = flat;
        filterButton.configure(font, filterLabel(filter), null, List.of(), this::chooseFilter);
        filteredEntries.clear();
        ambiguousNames.clear();
        Set<String> namesSeen = new HashSet<>();
        visibleRows.clear();
        for (var entry : entriesForCurrentFilter()) {
            if (!filter.matches(entry) || !matchesQuery(entry, query)) continue;
            filteredEntries.add(entry);
            String name = displayName(entry.tableId());
            if (!namesSeen.add(name)) ambiguousNames.add(name);
        }
        if (flat) {
            if (filter != Filter.RECENT) {
                filteredEntries.sort(Comparator.comparing(entry -> displayName(entry.tableId()),
                        String.CASE_INSENSITIVE_ORDER));
            }
            for (var entry : filteredEntries) {
                visibleRows.add(new TreeRow(displayName(entry.tableId()), entry.tableId().toString(),
                        0, false, false, entry));
            }
        } else {
            Map<String, TreeNode> namespaces = new LinkedHashMap<>();
            for (var entry : filteredEntries) {
                ResourceLocation id = entry.tableId();
                TreeNode node = namespaces.computeIfAbsent(id.getNamespace(), namespace ->
                        new TreeNode(namespace, "namespace:" + namespace));
                StringBuilder path = new StringBuilder(id.getNamespace()).append(':');
                String[] segments = id.getPath().split("/", -1);
                for (int index = 0; index < segments.length; index++) {
                    if (index > 0) path.append('/');
                    String segment = segments[index];
                    path.append(segment);
                    String key = path.toString();
                    node = node.children.computeIfAbsent(segment, ignored -> new TreeNode(segment, key));
                }
                node.entry = entry;
            }
            for (TreeNode namespace : namespaces.values()) flattenNode(namespace, 0);
        }
        String empty = !LootTableManagementClientState.indexReady() ? "loading" : !query.isEmpty() ? "empty_search"
                : filter == Filter.RECENT ? "empty_recent" : filter == Filter.PENDING ? "empty_pending" : "empty";
        list.setEmptyMessage(Component.translatable(PREFIX + empty));
        syncListGeometry();
        rebuildingRows = true;
        list.setItems(visibleRows);
        int selectedIndex = -1;
        for (int index = 0; index < visibleRows.size(); index++) {
            TreeRow row = visibleRows.get(index);
            if (selectedKey != null ? selectedKey.equals(row.key())
                    : row.entry() != null && row.entry().tableId().equals(selectedTableId)) {
                selectedIndex = index;
                break;
            }
        }
        list.setSelectedIndex(selectedIndex);
        rebuildingRows = false;
        names.populateName();
        syncControls();
    }

    private void expandPathTo(ResourceLocation id) {
        expandedPaths.add("namespace:" + id.getNamespace());
        for (int slash = id.getPath().indexOf('/'); slash >= 0; slash = id.getPath().indexOf('/', slash + 1)) {
            expandedPaths.add(id.getNamespace() + ":" + id.getPath().substring(0, slash));
        }
    }

    private void flattenNode(TreeNode node, int depth) {
        boolean expandable = !node.children.isEmpty();
        boolean expanded = expandable && expandedPaths.contains(node.key);
        String label = node.entry == null ? node.label : displayName(node.entry.tableId());
        visibleRows.add(new TreeRow(label, node.key, depth, expandable, expanded, node.entry));
        if (expanded) {
            node.children.values().stream()
                    .sorted(Comparator.comparing((TreeNode child) -> child.children.isEmpty()))
                    .forEach(child -> flattenNode(child, depth + 1));
        }
    }

    private boolean matchesQuery(SyncLootTableManagementPayload.Entry entry, String query) {
        return query.isEmpty() || entry.tableId().toString().contains(query)
                || displayName(entry.tableId()).toLowerCase(Locale.ROOT).contains(query);
    }

    private static String displayName(ResourceLocation id) {
        return ClientLootTableLanguageStore.displayName(id).getString();
    }

    private static int treeRowX(int contentX, TreeRow row) {
        return contentX + row.depth() * INDENT_WIDTH;
    }

    private void pressTreeRow(UiPointerHit.Row hit, double mouseX) {
        TreeRow row = visibleRows.get(hit.index());
        list.setSelectedIndex(hit.index());
        if (!row.expandable()) {
            lastFolderClick = null;
            return;
        }
        int iconX = treeRowX(hit.bounds().x() + theme().get().selectMarkerWidth(), row);
        boolean isTriangleClick = mouseX >= iconX && mouseX < iconX + ROW_ICON_WIDTH;
        long now = Util.getMillis();
        boolean isDoubleClick = lastFolderClick != null && row.key().equals(lastFolderClick.key())
                && now - lastFolderClick.time() <= DOUBLE_CLICK_MS;
        if (isTriangleClick || isDoubleClick) {
            toggleExpanded(row);
        } else {
            lastFolderClick = new FolderClick(row.key(), now);
        }
    }

    private void toggleExpanded(TreeRow row) {
        lastFolderClick = null;
        if (row.expanded()) this.expandedPaths.remove(row.key());
        else this.expandedPaths.add(row.key());
        rebuildTree();
    }

    private boolean canEditTracking() {
        var config = LootTableManagementClientState.configuration();
        return config != null && config.canEdit() && config.isWritable() && pendingTrackingRequest == null;
    }

    private void submitTracking(TableEdit edit) {
        SyncLootTableManagementPayload.Entry entry = selectedEntry();
        var config = LootTableManagementClientState.configuration();
        if (entry == null || config == null || !canEditTracking()) return;
        var draft = new UpdateTrackedLootTablePayload.Single(entry.tableId(), edit);
        trackingDraft = new TrackingDraft(config.revision(), config.resourceRevision(), draft);
        pendingTrackingRequest = LootTableManagementClientState.requestPreview(
                config.revision(), config.resourceRevision(), draft);
        trackingStatus = Component.translatable(LootTrackingPreviewDialog.KEY + "previewing");
    }

    @Nullable
    private SyncLootTableManagementPayload.Entry selectedEntry() {
        TreeRow row = list.selectedItem();
        return row == null ? null : row.entry();
    }

    private record TrackingDraft(long revision, long resourceRevision, UpdateTrackedLootTablePayload.Single edit) {}

    private record FolderClick(String key, long time) {}

    private List<SyncLootTableManagementPayload.Entry> entriesForCurrentFilter() {
        if (this.filter != Filter.RECENT) {
            return LootTableManagementClientState.entries();
        }
        Map<ResourceLocation, SyncLootTableManagementPayload.Entry> entriesById = new LinkedHashMap<>();
        LootTableManagementClientState.entries().forEach(entry -> entriesById.put(entry.tableId(), entry));
        List<SyncLootTableManagementPayload.Entry> result = new ArrayList<>();
        for (SyncLootTableManagementPayload.RecentEntry recent
                : LootTableManagementClientState.recentEntries().stream()
                        .sorted(Comparator.comparingLong(SyncLootTableManagementPayload.RecentEntry::encounterOrder).reversed())
                        .toList()) {
            SyncLootTableManagementPayload.Entry entry = entriesById.get(recent.tableId());
            if (entry != null) {
                result.add(entry);
            }
        }
        return result;
    }

    /**
     * 按命名空间与路径构建的业务目录节点。
     */
    private static final class TreeNode {
        private final String label;
        private final String key;
        private final LinkedHashMap<String, TreeNode> children = new LinkedHashMap<>();
        @Nullable
        private SyncLootTableManagementPayload.Entry entry;

        private TreeNode(String label, String key) {
            this.label = label;
            this.key = key;
        }
    }

    /**
     * 管理目录的可见行投影。
     */
    private record TreeRow(String label, String key, int depth, boolean expandable,
                           boolean expanded, @Nullable SyncLootTableManagementPayload.Entry entry) {
    }

    /**
     * 管理页筛选语义。
     */
    private Component filterLabel(Filter value) {
        return value == Filter.PENDING ? Component.translatable(value.key, pendingCount) : value.label();
    }

    private enum Filter {
        ALL("screen.unsuspiciousblock.loot_table_management.filter.all"),
        TRACKED("screen.unsuspiciousblock.loot_table_management.filter.tracked"),
        UNTRACKED("screen.unsuspiciousblock.loot_table_management.filter.untracked"),
        PENDING("screen.unsuspiciousblock.loot_table_management.filter.pending"),
        RECENT("screen.unsuspiciousblock.loot_table_management.filter.recent");

        private final String key;

        Filter(String key) {
            this.key = key;
        }

        private Component label() {
            return Component.translatable(this.key);
        }

        private boolean matches(SyncLootTableManagementPayload.Entry entry) {
            return switch (this) {
                case ALL, RECENT -> true;
                case TRACKED -> entry.isCollected();
                case UNTRACKED -> !entry.isCollected();
                case PENDING -> entry.match().isRootCandidate() && !entry.isCollected();
            };
        }
    }
}
