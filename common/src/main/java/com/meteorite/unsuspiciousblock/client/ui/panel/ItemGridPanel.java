package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiPaginationState;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiGridMetrics;
import com.meteorite.meteosuikit.api.render.UiPixelShapes;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.meteosuikit.api.text.UiTextMetrics;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalTooltipBuilder;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.ScenarioAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ConfirmedRemoval;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.DeclaredChance;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 右侧物品网格面板 —— 渲染物品图标、名称、概率与数量角标，补充信息通过 tooltip 展示
 */
public final class ItemGridPanel implements PagePanel, UiInputContainer {
    private static final UiGridMetrics GRID = new UiGridMetrics(JournalLayout.GRID_CELLS_PER_ROW,
            JournalLayout.GRID_CELL_WIDTH, JournalLayout.GRID_CELL_HEIGHT, JournalLayout.GRID_COLUMN_GAP, 0);
    private static final String TAG_BACK_TOOLTIP = "screen.unsuspiciousblock.archaeology_journal.tag_group_back_tooltip";
    private final UiControlGroup controls = new UiControlGroup();
    private boolean controlsDirty = true;
    private Runnable onNavigate = () -> {
    };
    private Consumer<SimulationAssistTarget> onRecommend = target -> {
    };
    private static final String SOURCE_ACTION = "source:";
    private final Map<String, UiControl> visibleActions = new LinkedHashMap<>();
    private Consumer<String> focusModifier;
    private Consumer<TooltipData> onInspectItem = data -> {
    };

    public void setActions(Runnable navigate, Consumer<SimulationAssistTarget> recommend,
                           Consumer<String> focusModifier, Consumer<TooltipData> inspectItem) {
        this.focusModifier = focusModifier;
        onNavigate = navigate;
        onRecommend = recommend;
        onInspectItem = inspectItem;
    }

    /** 网格单格实际渲染后的只读快照，供外部诊断工具与探针读取真实显示文本与概率。 */
    public record VisibleCellSnapshot(int index, String key, boolean unlocked,
                                      @Nullable String renderedName, @Nullable String renderedProbability) {
    }

    /** 返回当前页实际装配单元格的只读渲染快照，按网格序排列。 */
    public List<VisibleCellSnapshot> visibleCellSnapshots() {
        List<VisibleCellSnapshot> result = new ArrayList<>(visibleCells.size());
        for (GridCell cell : visibleCells) {
            boolean unlocked = switch (cell.content()) {
                case GroupBack ignored -> true;
                case GridGroup group -> group.unlocked();
                case ChildTableEntry child -> child.unlocked();
                case GridItem ignored -> true;
                case Hidden ignored -> false;
            };
            result.add(new VisibleCellSnapshot(
                    cell.index(),
                    cell.key(),
                    unlocked,
                    displayNameTextCache.get(cell.content()),
                    probabilityTextCache.get(cell.content())
            ));
        }
        return List.copyOf(result);
    }

    /** 按已存储签名键查找当前表中已解锁物品的完整展示数据（未解锁时返回 {@code null}，遵守防剧透契约）。 */
    public @Nullable TooltipData findItemTooltipData(String storedSignatureKey) {
        for (Discovery entry : items) {
            if (entry instanceof GridItem item && item.signature().toStoredKey().equals(storedSignatureKey)) {
                return tooltipData(item, item.stack(), null);
            }
        }
        return null;
    }

    @Override
    public UiChildren<UiControl> inputChildren() {
        return controls.inputChildren();
    }

    @Override
    public void prepareUi() {
        if (!controlsDirty) {
            return;
        }
        controlsDirty = false;
        controls.beginUpdate();
        visibleActions.clear();
        for (GridCell cell : visibleCells) {
            switch (cell.content()) {
                case GroupBack ignored -> configureNavigation(cell, Component.translatable(TAG_BACK_TOOLTIP),
                        () -> openGroupFromStart(null));
                case GridGroup group -> {
                    if (group.unlocked()) {
                        configureNavigation(cell, groupTitle(group.id()),
                                () -> openGroupFromStart(group.id()));
                        configureSourceBadge(cell);
                    }
                }
                case ChildTableEntry child -> {
                    if (child.unlocked()) {
                        if (!child.calls().isEmpty()) {
                            configureNavigation(cell, child.displayName(), () -> navigationTarget = child);
                        }
                        configureSourceBadge(cell);
                        if (!child.adjustmentHints().isEmpty()) {
                            configureRecommendation(cell, "recommend:" + child.tableId(), child.displayName(),
                                    () -> onRecommend.accept(SimulationAssistTarget.childTable(child.tableId())));
                        }
                    }
                }
                case Hidden ignored -> { }
                case GridItem item -> {
                    TooltipData data = tooltipData(item, item.stack(), activeSourceGroup());
                    if (JournalTooltipBuilder.hasLightboxDetail(data)) {
                        configureHotspot(cell.key(), cell.bounds(), item.displayName(), () -> onInspectItem.accept(data));
                    }
                    configureSourceBadge(cell);
                    if (recommendable(item)) {
                        String storedKey = item.signature().toStoredKey();
                        configureRecommendation(cell, "recommend:item:" + storedKey, item.displayName(),
                                () -> onRecommend.accept(SimulationAssistTarget.item(storedKey)));
                    }
                }
            }
        }
        controls.endUpdate();
        // 每格的主动作和角标连续访问，再进入下一格。
        int tabIndex = 0;
        for (UiControl action : visibleActions.values()) {
            controls.inputChildren().setTabOrder(action, tabIndex++);
        }
    }

    private void configureNavigation(GridCell cell, Component label, Runnable select) {
        configureHotspot(cell.key(), cell.bounds(), label, () -> {
            select.run();
            rebuildVisibleCells();
            resetHoverState();
            onNavigate.run();
        });
    }

    private void configureSourceBadge(GridCell cell) {
        var badge = cell.badge();
        if (badge != null) {
            configureHotspot(SOURCE_ACTION + cell.key(), sourceBounds(cell), badge.label(),
                    () -> focusModifier.accept(badge.primaryOwner()));
        }
    }

    private void configureRecommendation(GridCell cell, String key, Component target, Runnable recommend) {
        var label = Component.translatable("screen.unsuspiciousblock.archaeology_journal.tooltip.recommend_desc", target);
        configureHotspot(key, recommendationBounds(cell), label, recommend);
    }

    private void configureHotspot(String key, UiRect bounds, Component label, Runnable action) {
        UiControl control = controls.obtain(key);
        visibleActions.put(key, control);
        control.setLayoutKey(key);
        control.setBounds(bounds.x(), bounds.y(), bounds.width(), bounds.height());
        UiControls.configureIcon(control, Minecraft.getInstance().font, null, List.of(label), action::run);
        control.setAccessibleName(label);
    }

    @Nullable String focusedKey() {
        for (var entry : visibleActions.entrySet()) {
            if (entry.getValue().isFocusVisible()) return entry.getKey();
        }
        return null;
    }

    void restoreFocus(String key) {
        var control = visibleActions.get(key);
        if (control == null && key.startsWith(SOURCE_ACTION)) {
            control = visibleActions.get(key.substring(SOURCE_ACTION.length()));
        }
        if (control != null) control.focusState().request();
    }

    public void renderControls(GuiGraphics graphics, Font font, UiPointer pointer) {
        controls.render(graphics, font, pointer);
    }

    @Override
    public UiPointerHit hitTest(double x, double y) {
        GridCell cell = cellAt(x, y);
        if (cell == null) return null;
        UiPointerHit hit = controls.hitTest(x, y);
        if (hit == null) hit = UiPointerHit.leaf(this, x, y);
        ItemStack stack = cell.content() instanceof GridItem item
                ? item.stack() : ItemStack.EMPTY;
        Object identity = stack.isEmpty() ? cell.key() : stack;
        hit = hit.within(this).withRow(this, cell.index(), identity, cell.bounds());
        var badge = cell.badge();
        if (badge != null && sourceBounds(cell).contains(x, y)) {
            var tip = UiRichTooltipSpec.builder().line(badge.label().copy().withStyle(TooltipBuilder.TITLE));
            return JournalRichTooltip.attach(hit, tip.build(), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
        }
        return switch (cell.content()) {
            case Hidden ignored -> JournalRichTooltip.attach(hit, UiRichTooltipSpec.builder()
                    .line(undiscovered().copy().withStyle(TooltipBuilder.LABEL)).build(),
                    UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
            case GridItem item -> {
                if (recommendable(item) && recommendationBounds(cell).contains(x, y)) {
                    Component name = item.displayName() != null ? item.displayName() : stack.getHoverName();
                    yield JournalRichTooltip.attach(hit, JournalTooltipBuilder.buildRecommendRich(name),
                            UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
                }
                yield JournalRichTooltip.attach(hit,
                        JournalTooltipBuilder.buildRich(tooltipData(item, stack, activeSourceGroup())),
                        UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
            }
            case GroupBack back -> JournalRichTooltip.attach(hit, backTooltip(back.id()),
                    UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
            case GridGroup group -> JournalRichTooltip.attach(hit, groupTooltip(group),
                    UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
            case ChildTableEntry child -> JournalRichTooltip.attach(hit,
                    childTableTooltipSpec(child, recommendationBounds(cell).contains(x, y)),
                    UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
        };
    }

    /**
     * 网格内容按业务类型区分，返回入口保留所属 tag。
     */
    private sealed interface GridContent permits Discovery, GridGroup, ChildTableEntry, GroupBack {
    }

    /**
     * tag 成员页的返回入口。
     */
    private record GroupBack(GroupKey id) implements GridContent {
    }

    /**
     * 几何、业务身份及内容来自同一个单元投影。
     */
    private record SourceBadge(List<String> owners, @Nullable ConfirmedRemoval removal) {
        private static final String LIST_SEPARATOR_KEY =
                "screen.unsuspiciousblock.archaeology_journal.function.param.list_separator";

        static @Nullable SourceBadge of(GridContent content) {
            return switch (content) {
                case GridItem item when item.removal() != null ->
                        new SourceBadge(List.of(item.removal().ownerModId()), item.removal());
                case GridItem item when item.probability().primaryReading() instanceof Probability.Excluded(var owners) ->
                        new SourceBadge(owners, null);
                case GridGroup group when group.unlocked() && group.probability() != null
                        && group.probability().primaryReading() instanceof Probability.Excluded(var owners) -> {
                    List<String> resolved = !owners.isEmpty() ? owners
                            : group.id().kind() == GroupKind.SOURCE ? List.of(group.id().value()) : List.of();
                    yield new SourceBadge(resolved, null);
                }
                case ChildTableEntry child when child.unlocked()
                        && child.probability().primaryReading() instanceof Probability.Excluded(var owners) ->
                        new SourceBadge(owners, null);
                default -> null;
            };
        }

        @Nullable String primaryOwner() {
            return owners.isEmpty() ? null : owners.getFirst();
        }

        Component label() {
            if (owners.isEmpty()) return ScenarioSession.text("scope.excluded_overview");
            Component separator = Component.translatable(LIST_SEPARATOR_KEY);
            MutableComponent names = LootReadableFormat.modDisplayName(owners.getFirst()).copy();
            for (int index = 1; index < owners.size(); index++) {
                names.append(separator).append(LootReadableFormat.modDisplayName(owners.get(index)));
            }
            return ScenarioSession.text(removal == null ? "scope.locate_excluded" : "scope.locate_removal", names);
        }

        void render(GuiGraphics graphics, UiRect cell) {
            graphics.fill(cell.x(), cell.y(), cell.right(), cell.bottom(), JournalPalette.DIM_MASK);
            var icon = removal == null ? UiAtlas.Icon.HIDE_LOCKED : UiAtlas.Icon.DISABLED;
            UiAtlas.icon(icon).render(graphics, cell.x() + CORNER_BADGE_INSET, cell.y() + CORNER_BADGE_INSET);
        }
    }

    private record GridCell(int index, UiRect bounds, GridContent content, @Nullable SourceBadge badge) {
        String key() {
            return switch (content) {
                case GroupBack back -> "back:" + back.id();
                case GridGroup group -> "group:" + group.id();
                case ChildTableEntry child -> "table:" + child.tableId();
                case Hidden ignored -> "hidden:" + index;
                case GridItem item -> "item:" + item.signature().toStoredKey();
            };
        }
    }

    private List<GridContent> orderedTopLevelContents() {
        List<GridContent> allContents = new ArrayList<>(groupView.size() + childTables.size() + directItems.size());
        allContents.addAll(groupView);
        allContents.addAll(childTables);
        allContents.addAll(directItems);
        return allContents;
    }

    private void rebuildVisibleCells() {
        List<GridContent> pageContents = new ArrayList<>();
        if (activeGroup != null) {
            GridGroup group = groups.get(activeGroup);
            pageContents.add(new GroupBack(activeGroup));
            if (group != null) {
                int from = getPage() * GROUP_MEMBERS_PER_PAGE;
                int to = Math.min(group.members().size(), from + GROUP_MEMBERS_PER_PAGE);
                pageContents.addAll(group.members().subList(from, to));
            }
        } else {
            List<GridContent> allContents = orderedTopLevelContents();
            int from = getPage() * JournalLayout.GRID_ITEMS_PER_PAGE;
            int to = Math.min(allContents.size(), from + JournalLayout.GRID_ITEMS_PER_PAGE);
            pageContents.addAll(allContents.subList(from, to));
        }
        List<GridCell> cells = new ArrayList<>(pageContents.size());
        for (int index = 0; index < pageContents.size(); index++) {
            var content = pageContents.get(index);
            cells.add(new GridCell(index, cellBounds(index), content, SourceBadge.of(content)));
        }
        visibleCells = List.copyOf(cells);
    }

    private UiRect cellBounds(int index) {
        UiRect r = GRID.cellBounds(index);
        return new UiRect(layout.rightPageX() + JournalLayout.GRID_LEFT_PAD + r.x(),
                layout.rightPageY() + JournalLayout.GRID_TOP + r.y(), r.width(), r.height());
    }

    private @Nullable GridCell cellAt(double x, double y) {
        int index = GRID.indexAt(x - layout.rightPageX() - JournalLayout.GRID_LEFT_PAD,
                y - layout.rightPageY() - JournalLayout.GRID_TOP, visibleCells.size());
        return index < 0 ? null : visibleCells.get(index);
    }

    private static UiRect sourceBounds(GridCell cell) {
        return new UiRect(cell.bounds().x() + 1, cell.bounds().y() + 1, 12, 12);
    }

    private static UiRect recommendationBounds(GridCell cell) {
        UiRect r = cell.bounds();
        return new UiRect(r.right() - 13, r.y() + 1, 12, 13);
    }

    private void openGroupFromStart(@Nullable GroupKey tag) {
        activeGroup = tag;
        pagination.reset();
    }

    private static final int ICON_SIZE = 18;            // 略放大的物品图标尺寸
    private static final int ICON_TOP = 3;              // 图标距格子顶部偏移
    private static final int NAME_Y_OFFSET = 25;        // 物品名文字 y 偏移
    private static final int PROB_Y_OFFSET = 37;        // 概率文字 y 偏移
    private static final int CORNER_BADGE_INSET = 2;
    private static final int CORNER_BADGE_GAP = 2;
    // 物品名/数量角标颜色
    private static final int NAME_COLOR = JournalTextColors.NAME;
    private static final int PENDING_COLOR = JournalTextColors.PROB_UNKNOWN;
    private static final int BADGE_COLOR_NORMAL = JournalPalette.ITEM_COUNT_NORMAL;
    private static final int BADGE_COLOR_ABBR = JournalPalette.ITEM_COUNT_ABBR;
    private static final int TAG_GROUP_TEXT_COLOR = JournalTextColors.COLLECTION;
    private static final int GROUP_MEMBERS_PER_PAGE = JournalLayout.GRID_ITEMS_PER_PAGE - 1;

    private final List<Discovery> items = new ArrayList<>();
    private final List<Discovery> directItems = new ArrayList<>();
    private final List<ChildTableEntry> childTables = new ArrayList<>();
    private final LinkedHashMap<GroupKey, GridGroup> groups = new LinkedHashMap<>();
    private JournalBookBackground.BookLayout layout;
    private final UiPaginationState pagination = new UiPaginationState(this::computePageCount);
    @Nullable
    private GroupKey activeGroup;
    @Nullable
    private ChildTableEntry navigationTarget;
    // 每个可视格子的滚动文字状态（物品名走马灯），按 visualIndex 索引
    private final int[] slotScrollTicks = new int[JournalLayout.GRID_ITEMS_PER_PAGE];
    private final boolean[] slotWasHovered = new boolean[JournalLayout.GRID_ITEMS_PER_PAGE];
    // 绘制用的不可变条目视图：在 rebuildGroups 中随数据重建，逐帧只读，不再每帧 List.copyOf。
    private List<GridGroup> groupView = List.of();
    private List<GridCell> visibleCells = List.of();
    private String locatedKind = "", locatedTarget = "";
    // 逐帧格子文案缓存：GridItem / ChildTableEntry 都是不可变数据，同一实例的文案只取决于语言资源实例。
    // 失效点：setTable（换表数据）或语言资源实例变化（整表重算）。
    private final Map<Object, String> probabilityTextCache = new IdentityHashMap<>();
    private final Map<Object, String> displayNameTextCache = new IdentityHashMap<>();
    // 已测宽度缓存：与文案缓存同一失效事件（语言/字体实例、setTable）
    private final UiTextMetrics metrics = new UiTextMetrics();
    private Language cachedLanguage;

    /** 资源重载后丢弃依赖当前字体或语言的文本度量。 */
    public void invalidateResources() {
        cachedLanguage = null;
        metrics.clear();
    }

    public void applyLayout(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT_HOTSPOTS);
        rebuildVisibleCells();
        controlsDirty = true;
    }

    public ItemGridPanel(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT_HOTSPOTS);
        pagination.reset();
    }

    // 设置当前展示的战利品表数据
    public void setTable(List<Discovery> items, List<ChildTableEntry> childTables,
                         Map<String, Probability> sourceGroups) {
        this.items.clear();
        this.items.addAll(items);
        this.childTables.clear();
        this.childTables.addAll(childTables);
        this.navigationTarget = null;
        this.probabilityTextCache.clear();
        this.displayNameTextCache.clear();
        this.metrics.clear();
        rebuildGroups(sourceGroups);
        if (this.activeGroup != null && (this.groups.get(this.activeGroup) == null
                || !this.groups.get(this.activeGroup).unlocked())) {
            this.activeGroup = null;
        }
        rebuildVisibleCells();
        resetHoverState();
    }

    private int computePageCount() {
        if (this.activeGroup != null) {
            GridGroup group = this.groups.get(this.activeGroup);
            int memberCount = group != null ? group.members().size() : 0;
            return Math.max(1, (memberCount + GROUP_MEMBERS_PER_PAGE - 1)
                    / GROUP_MEMBERS_PER_PAGE);
        }
        int entryCount = this.groups.size() + this.childTables.size() + this.directItems.size();
        return Math.max(1, (entryCount + JournalLayout.GRID_ITEMS_PER_PAGE - 1)
                / JournalLayout.GRID_ITEMS_PER_PAGE);
    }

    public int pageCount() {
        return pagination.pageCount();
    }

    public int getPage() {
        return pagination.getPage();
    }

    public boolean locateTarget(String kind, String target) {
        locatedKind = kind;
        locatedTarget = target;
        List<GridContent> ordered = orderedTopLevelContents();
        int index = -1;
        switch (kind) {
            case "tag" -> {
                ResourceLocation tag = ResourceLocation.tryParse(target);
                if (tag != null) {
                    GroupKey wanted = GroupKey.tag(tag);
                    for (int position = 0; position < ordered.size(); position++) {
                        if (ordered.get(position) instanceof GridGroup group && group.id().equals(wanted)) {
                            index = position;
                            break;
                        }
                    }
                }
            }
            case "source" -> {
                GroupKey wanted = GroupKey.source(target);
                for (int position = 0; position < ordered.size(); position++) {
                    if (ordered.get(position) instanceof GridGroup group && group.id().equals(wanted)) {
                        index = position;
                        break;
                    }
                }
            }
            case "table" -> {
                for (int position = 0; position < ordered.size(); position++) {
                    if (ordered.get(position) instanceof ChildTableEntry child
                            && child.tableId().toString().equals(target)) {
                        index = position;
                        break;
                    }
                }
            }
            default -> {
                for (int position = 0; position < ordered.size(); position++) {
                    if (ordered.get(position) instanceof GridItem item
                            && item.signature().toStoredKey().equals(target)) {
                        index = position;
                        break;
                    }
                }
                if (index < 0) {
                    for (var entry : groups.entrySet()) {
                        var members = entry.getValue().members();
                        for (int position = 0; position < members.size(); position++) {
                            if (!(members.get(position) instanceof GridItem item)
                                    || !item.signature().toStoredKey().equals(target)) continue;
                            if (!entry.getValue().unlocked()) return false;
                            showPage(entry.getKey(), position / GROUP_MEMBERS_PER_PAGE);
                            return true;
                        }
                    }
                }
            }
        }
        if (index < 0) return false;
        showPage(null, index / JournalLayout.GRID_ITEMS_PER_PAGE);
        return true;
    }

    public void changePage(int delta) {
        if (pagination.changePage(delta)) {
            rebuildVisibleCells();
            resetHoverState();
        }
    }

    public void resetPage() {
        pagination.reset();
        this.activeGroup = null;
        rebuildVisibleCells();
        resetHoverState();
    }

    // 直接设置页码（resize 后恢复用）
    public void setPage(int page) {
        showPage(activeGroup, page);
    }

    private void showPage(@Nullable GroupKey tag, int page) {
        boolean tagChanged = !Objects.equals(activeGroup, tag);
        activeGroup = tag;
        boolean pageChanged = pagination.setPage(page);
        rebuildVisibleCells();
        if (tagChanged || pageChanged) {
            resetHoverState();
        }
    }

    @Nullable
    public GroupKey getActiveGroup() {
        return this.activeGroup;
    }

    public void setActiveGroup(@Nullable GroupKey tagId) {
        this.activeGroup = tagId != null && this.groups.containsKey(tagId)
                && this.groups.get(tagId).unlocked() ? tagId : null;
        pagination.getPage();
        rebuildVisibleCells();
        resetHoverState();
    }

    public boolean containsMouse(double mouseX, double mouseY) {
        return PagePanel.containsPageBounds(mouseX, mouseY,
                layout.rightPageX(), layout.rightPageY(),
                layout.rightPageRight(), layout.rightPageBottom());
    }

    // 渲染物品网格（仅图标，不含进度/页码）
    public void render(GuiGraphics guiGraphics, Font font, UiPointer pointer) {
        refreshTextCacheLanguage();
        if (this.items.isEmpty() && this.childTables.isEmpty()) {
            int leftX = layout.rightPageX() + JournalLayout.GRID_LEFT_PAD;
            guiGraphics.drawString(font, Component.translatable("screen.unsuspiciousblock.archaeology_journal.empty_entries"),
                    leftX, layout.rightPageY() + JournalLayout.GRID_TOP, UnsuspiciousUiTheme.PARCHMENT.textScheme().label(), false);
            return;
        }

        // 网格区域
        int gridWidth = JournalLayout.GRID_CELLS_PER_ROW * JournalLayout.GRID_CELL_WIDTH
                + JournalLayout.GRID_COLUMN_GAP;
        int gridX = layout.rightPageX() + JournalLayout.GRID_LEFT_PAD;
        int gridY = layout.rightPageY() + JournalLayout.GRID_TOP;

        for (GridCell cell : visibleCells) {
            int visualIndex = cell.index();
            int cellX = cell.bounds().x();
            int cellY = cell.bounds().y();
            boolean hovered = pointer.contains(cell.bounds());
            updateHoverState(visualIndex, hovered);
            switch (cell.content()) {
                case GroupBack back -> renderGroupBackCell(guiGraphics, font, cellX, cellY,
                        hovered, back.id(), slotScrollTicks[visualIndex]);
                case GridGroup group -> {
                    renderGridGroupCell(guiGraphics, font, cellX, cellY, group,
                            hovered, slotScrollTicks[visualIndex]);
                    String kind = group.id().kind() == GroupKind.TAG ? "tag" : "source";
                    renderLocation(guiGraphics, cellX, cellY, kind, group.id().value());
                }
                case ChildTableEntry child -> {
                    renderChildTableCell(guiGraphics, font, cellX, cellY, child,
                            hovered, slotScrollTicks[visualIndex]);
                    renderLocation(guiGraphics, cellX, cellY, "table", child.tableId().toString());
                }
                case Hidden ignored -> renderHidden(guiGraphics, font, cellX, cellY, undiscovered());
                case GridItem item -> {
                    renderItemCell(guiGraphics, font, cellX, cellY, item,
                            hovered, slotScrollTicks[visualIndex]);
                    renderLocation(guiGraphics, cellX, cellY, "item", item.signature().toStoredKey());
                }
            }
            if (cell.badge() != null) {
                cell.badge().render(guiGraphics, cell.bounds());
            }
            if (cell.content() instanceof GridItem item && item.focus() == Focus.MATCH
                    || cell.content() instanceof GridGroup group && group.hasHighlightedMember()) {
                UiPixelShapes.drawRoundedOutline(guiGraphics, new UiRect(cellX + 1, cellY + 1,
                        JournalLayout.GRID_CELL_WIDTH - 2, JournalLayout.GRID_CELL_HEIGHT - 3),
                        UnsuspiciousUiTheme.PARCHMENT.textScheme().accent());
            }
        }
        int visibleEntryCount = visibleCells.size();

        // 行间分隔线
        int visibleRows = (visibleEntryCount + JournalLayout.GRID_CELLS_PER_ROW - 1)
                / JournalLayout.GRID_CELLS_PER_ROW;
        for (int r = 1; r < visibleRows; r++) {
            int sepY = gridY + r * JournalLayout.GRID_CELL_HEIGHT;
            guiGraphics.fill(gridX, sepY, gridX + gridWidth, sepY + 1, JournalLayout.GRID_SEPARATOR_COLOR);
        }
    }

    private void renderLocation(GuiGraphics graphics, int cellX, int cellY, String kind, String target) {
        if (!locatedKind.equals(kind) || !locatedTarget.equals(target)) return;
        UiPixelShapes.drawRoundedOutline(graphics,
                new UiRect(cellX + 1, cellY + 1, JournalLayout.GRID_CELL_WIDTH - 2, JournalLayout.GRID_CELL_HEIGHT - 3),
                UnsuspiciousUiTheme.PARCHMENT.textScheme().accent());
    }

    private void updateHoverState(int visualIndex, boolean hovered) {
        if (!slotWasHovered[visualIndex] && hovered) {
            slotScrollTicks[visualIndex] = 0;
        }
        slotWasHovered[visualIndex] = hovered;
        if (hovered) {
            slotScrollTicks[visualIndex]++;
        }
    }

    private void renderGridGroupCell(GuiGraphics guiGraphics, Font font, int cellX, int cellY,
                                    GridGroup group, boolean hovered, int scrollTicks) {
        int cellW = JournalLayout.GRID_CELL_WIDTH;
        int cellH = JournalLayout.GRID_CELL_HEIGHT;
        UiRect cardRect = new UiRect(cellX + 1, cellY + 1, cellW - 2, cellH - 3);
        (hovered ? ScenarioAtlas.COLLECTION_HOVER : ScenarioAtlas.COLLECTION).render(guiGraphics, cardRect);

        if (!group.unlocked()) {
            renderHidden(guiGraphics, font, cellX, cellY,
                    Component.translatable("screen.unsuspiciousblock.archaeology_journal.collection_locked"));
            return;
        }

        if (group.probability() == null || !(group.probability().primaryReading() instanceof Probability.Excluded)) {
            UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE).render(guiGraphics, cardRect.x() + 2, cardRect.y() + 2);
        }
        renderTagPreview(guiGraphics, group, cellX + cellW / 2, cellY + ICON_TOP);
        UiTextMetrics.Measured groupName = hovered
                ? this.metrics.measure(font, groupTitle(group.id()).getString())
                : this.metrics.fit(groupTitle(group.id()).getString(), cellW - 8, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, groupName.text(), groupName.width(),
                cellX + 4, cellY + NAME_Y_OFFSET, cellW - 8,
                TAG_GROUP_TEXT_COLOR, hovered, scrollTicks, true);

        Probability probability = group.probability();
        if (probability == null) {
            Component progress = groupProgress(group);
            int progressWidth = this.metrics.measure(font, progress.getString()).width();
            guiGraphics.drawString(font, progress, cellX + (cellW - progressWidth) / 2,
                    cellY + PROB_Y_OFFSET, TAG_GROUP_TEXT_COLOR, false);
        } else {
            drawCellLabel(guiGraphics, font, probabilityText(group, probability), cellX, cellY + PROB_Y_OFFSET,
                    JournalProbability.color(probability));
        }
    }

    private void renderTagPreview(GuiGraphics guiGraphics, GridGroup group, int centerX, int iconY) {
        renderPreviewStacks(guiGraphics, group.previewStacks(), centerX, iconY);
    }

    private void renderChildTableCell(GuiGraphics guiGraphics, Font font, int cellX, int cellY,
                                      ChildTableEntry child, boolean hovered, int scrollTicks) {
        int cellW = JournalLayout.GRID_CELL_WIDTH;
        int cellH = JournalLayout.GRID_CELL_HEIGHT;
        UiRect cardRect = new UiRect(cellX + 1, cellY + 1, cellW - 2, cellH - 3);
        (hovered ? ScenarioAtlas.COLLECTION_HOVER : ScenarioAtlas.COLLECTION).render(guiGraphics, cardRect);
        if (!child.unlocked()) {
            renderHidden(guiGraphics, font, cellX, cellY,
                    Component.translatable("screen.unsuspiciousblock.archaeology_journal.collection_locked"));
            return;
        }
        if (!(child.probability().primaryReading() instanceof Probability.Excluded)) {
            UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE).render(guiGraphics, cardRect.x() + 2, cardRect.y() + 2);
        }
        renderPreviewStacks(guiGraphics, child.previewItems(), cellX + cellW / 2, cellY + ICON_TOP);
        if (child.luckAffected()) {
            UiAtlas.LUCK_ICON.render(guiGraphics, luckBadgeX(cellX, cellW, !child.adjustmentHints().isEmpty()), cellY + CORNER_BADGE_INSET + 1);
        }
        if (!child.adjustmentHints().isEmpty()) {
            UiAtlas.icon(UiAtlas.Icon.RECOMMEND).render(guiGraphics, cellX + cellW - 13, cellY + 3);
        }
        String childNameLabel = displayNameText(child, child.displayName());
        UiTextMetrics.Measured childName = hovered
                ? this.metrics.measure(font, childNameLabel)
                : this.metrics.fit(childNameLabel, cellW - 8, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, childName.text(), childName.width(),
                cellX + 4, cellY + NAME_Y_OFFSET, cellW - 8,
                TAG_GROUP_TEXT_COLOR, hovered, scrollTicks, true);
        drawCellLabel(guiGraphics, font, probabilityText(child, child.probability()), cellX, cellY + PROB_Y_OFFSET,
                JournalProbability.color(child.probability()));
    }

    private void renderPreviewStacks(GuiGraphics guiGraphics, List<ItemStack> stacks, int centerX, int iconY) {
        if (stacks.isEmpty()) {
            UiAtlas.UNKNOWN_ITEM.renderScaled(guiGraphics,
                    new UiRect(centerX - ICON_SIZE / 2, iconY, ICON_SIZE, ICON_SIZE),
                    () -> UnsuspiciousUiTheme.PARCHMENT);
            return;
        }
        int totalWidth = ICON_SIZE + (stacks.size() - 1) * 8;
        int startX = centerX - totalWidth / 2;
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack stack = stacks.get(i);
            int iconX = startX + i * 8;
            UiRenderLayers.item(guiGraphics, new UiRect(iconX, iconY, ICON_SIZE, ICON_SIZE), local -> {
                local.pose().pushPose();
                try {
                    local.pose().translate(iconX, iconY, 0);
                    local.pose().scale(ICON_SIZE / 16f, ICON_SIZE / 16f, 1);
                    local.renderItem(stack, 0, 0);
                } finally {
                    local.pose().popPose();
                }
            });
        }
    }

    // 未解锁合集与普通未发现物品共用未知图标；在首个成员被发现前不透露名称与概率。
    private static Component undiscovered() {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.undiscovered");
    }

    private void renderHidden(GuiGraphics graphics, Font font, int cellX, int cellY, Component label) {
        int cellW = JournalLayout.GRID_CELL_WIDTH;
        UiAtlas.UNKNOWN_ITEM.renderScaled(graphics, new UiRect(cellX + (cellW - ICON_SIZE) / 2,
                cellY + ICON_TOP, ICON_SIZE, ICON_SIZE), () -> UnsuspiciousUiTheme.PARCHMENT);
        drawCellLabel(graphics, font, label.getString(), cellX, cellY + NAME_Y_OFFSET, PENDING_COLOR);
    }

    // 数值与范围标记需同时可见，超宽时按可用宽度等比缩放。
    private void drawCellLabel(GuiGraphics graphics, Font font, String label, int cellX, int y, int color) {
        int width = metrics.measure(font, label).width();
        int cellWidth = JournalLayout.GRID_CELL_WIDTH;
        int available = cellWidth - 4;
        if (width <= available) {
            graphics.drawString(font, label, cellX + (cellWidth - width) / 2, y, color, false);
            return;
        }
        float scale = (float) available / width;
        graphics.pose().pushPose();
        graphics.pose().translate(cellX + cellWidth / 2f, y + font.lineHeight * (1f - scale) / 2, 0);
        graphics.pose().scale(scale, scale, 1f);
        graphics.drawString(font, label, -width / 2, 0, color, false);
        graphics.pose().popPose();
    }

    private void renderGroupBackCell(GuiGraphics guiGraphics, Font font, int cellX, int cellY,
                                   boolean hovered, GroupKey id, int scrollTicks) {
        int cellW = JournalLayout.GRID_CELL_WIDTH;
        int cellH = JournalLayout.GRID_CELL_HEIGHT;
        UiRect cardRect = new UiRect(cellX + 1, cellY + 1, cellW - 2, cellH - 3);
        (hovered ? ScenarioAtlas.CARD_HOVER : UiAtlas.STAT_PILL_SUBTLE).render(guiGraphics, cardRect);
        UiAtlas.icon(UiAtlas.Icon.BACK).render(guiGraphics,
                cellX + (cellW - UiAtlas.ICON_SIZE) / 2, cellY + ICON_TOP + 4);
        UiTextMetrics.Measured groupText = hovered
                ? this.metrics.measure(font, groupTitle(id).getString())
                : this.metrics.fit(groupTitle(id).getString(), cellW - 8, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, groupText.text(), groupText.width(),
                cellX + 4, cellY + NAME_Y_OFFSET, cellW - 8,
                NAME_COLOR, hovered, scrollTicks, true);
        Component back = Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.tag_group_back");
        int backWidth = this.metrics.measure(font, back.getString()).width();
        guiGraphics.drawString(font, back, cellX + (cellW - backWidth) / 2,
                cellY + PROB_Y_OFFSET, UnsuspiciousUiTheme.PARCHMENT.textScheme().label(), false);
    }

    private void renderItemCell(GuiGraphics guiGraphics, Font font, int cellX, int cellY,
                                GridItem item, boolean hovered, int scrollTicks) {
        int cellW = JournalLayout.GRID_CELL_WIDTH;
        int cellH = JournalLayout.GRID_CELL_HEIGHT;
        int iconX = cellX + (cellW - ICON_SIZE) / 2;
        int iconY = cellY + ICON_TOP;

        // 单元格背景（留出底部分隔线呼吸边距）
        if (hovered) {
            guiGraphics.fill(cellX + 1, cellY + 1, cellX + cellW - 1, cellY + cellH - 2, JournalPalette.CARD_SUBTLE_HOVER);
        }

        ItemStack stack = item.stack();
        UiRenderLayers.item(guiGraphics, new UiRect(iconX, iconY, ICON_SIZE, ICON_SIZE), local -> {
            local.pose().pushPose();
            try {
                local.pose().translate(iconX, iconY, 0);
                local.pose().scale(ICON_SIZE / 16f, ICON_SIZE / 16f, 1);
                local.renderItem(stack, 0, 0);
                local.renderItemDecorations(font, stack, 0, 0, "");
            } finally {
                local.pose().popPose();
            }
        });

        // 数量角标（图标右下角；大数模糊化为 1.2K/1.2M 等）
        if (item.count() > 0) {
            String countText = formatCountBadge(item.count());
            int badgeColor = item.count() >= 1000 ? BADGE_COLOR_ABBR : BADGE_COLOR_NORMAL;
            int badgeX = iconX + ICON_SIZE - this.metrics.measure(font, countText).width();
            int badgeY = iconY + ICON_SIZE - font.lineHeight + 1;
            UiRenderLayers.draw(guiGraphics, UiRenderLayers.FOREGROUND,
                    () -> guiGraphics.drawString(font, countText, badgeX, badgeY, badgeColor, true));
        }
        boolean hasRecommendationBadge = recommendable(item);
        if (hasRecommendationBadge) {
            UiAtlas.icon(UiAtlas.Icon.RECOMMEND)
                    .render(guiGraphics, cellX + cellW - 12, cellY + 2);
        }
        if (item.acquisitionPaths().stream().anyMatch(LootAcquisitionPath::luckAffected)) {
            UiAtlas.LUCK_ICON.render(guiGraphics, luckBadgeX(cellX, cellW, hasRecommendationBadge),
                    cellY + CORNER_BADGE_INSET);
        }

        // 物品名（悬停时走马灯滚动，与 intro/Catalog 风格一致；非悬停时居中静态）
        int nameMaxWidth = cellW - 6;
        String nameLabel = displayNameText(item, item.displayName());
        UiTextMetrics.Measured name = hovered
                ? this.metrics.measure(font, nameLabel)
                : this.metrics.fit(nameLabel, nameMaxWidth, font);
        TextScroll.drawWithEllipsis(guiGraphics, font, name.text(), name.width(),
                cellX + 3, cellY + NAME_Y_OFFSET, nameMaxWidth,
                NAME_COLOR, hovered, scrollTicks, true);

        String label = probabilityTextCache.computeIfAbsent(item, ignored -> item.reading().label().getString());
        drawCellLabel(guiGraphics, font, label, cellX, cellY + PROB_Y_OFFSET, JournalProbability.color(item.reading().evidence()));
    }

    // 格式化数量为角标文本：<1000 原样，1K+ 用 1.2K/1.2M/1.2B 简写
    private static String formatCountBadge(int count) {
        if (count < 1000) return Integer.toString(count);
        if (count < 1_000_000) return formatOneDecimal(count / 1000.0) + "K";
        if (count < 1_000_000_000) return formatOneDecimal(count / 1_000_000.0) + "M";
        return formatOneDecimal(count / 1_000_000_000.0) + "B";
    }

    private static boolean recommendable(GridItem item) {
        return item.signature().similarInjectionSource() == null
                && !item.unavailable() && !item.adjustmentHints().isEmpty();
    }

    private static int luckBadgeX(int cellX, int cellWidth, boolean hasRecommendationBadge) {
        int rightInset = CORNER_BADGE_INSET;
        if (hasRecommendationBadge) {
            rightInset += UiAtlas.ICON_SIZE + CORNER_BADGE_GAP;
        }
        return cellX + cellWidth - UiAtlas.ICON_SIZE - rightInset;
    }

    // 保留 1 位小数，去除整数的 .0 后缀
    private static String formatOneDecimal(double v) {
        String s = String.format(Locale.ROOT, "%.1f", v);
        if (s.endsWith(".0")) {
            s = s.substring(0, s.length() - 2);
        }
        return s;
    }

    private @Nullable String activeSourceGroup() {
        return activeGroup != null && activeGroup.kind() == GroupKind.SOURCE ? activeGroup.value() : null;
    }

    private static TooltipData tooltipData(GridItem item, ItemStack stack,
                                           @Nullable String activeSourceGroup) {
        return new TooltipData(stack, item.tooltipHint(), item.count(), item.probability(), item.identityProbability(),
                item.acquisitionPaths(),
                item.injected(), true, item.declaredChances(), recommendable(item) ? item.adjustmentHints() : List.of(), item.displayName(),
                item.signature(), activeSourceGroup, item.removal());
    }

    @Nullable
    public ChildTableEntry consumeNavigationTarget() {
        ChildTableEntry target = this.navigationTarget;
        this.navigationTarget = null;
        return target;
    }

    private static UiRichTooltipSpec groupTooltip(GridGroup group) {
        if (!group.unlocked()) {
            return UiRichTooltipSpec.builder()
                    .line(Component.translatable("screen.unsuspiciousblock.archaeology_journal.collection_locked")
                            .withStyle(TooltipBuilder.LABEL))
                    .build();
        }
        if (group.id().kind() == GroupKind.TAG) {
            return JournalTooltipBuilder.buildTagRich(ResourceLocation.parse(group.id().value()));
        }
        return JournalTooltipBuilder.buildSourceGroupRich(group.id().value(), groupTitle(group.id()),
                group.probability(), groupProgress(group));
    }

    private static UiRichTooltipSpec childTableTooltipSpec(ChildTableEntry child, boolean recommendationHovered) {
        if (!child.unlocked()) {
            return UiRichTooltipSpec.builder()
                    .line(Component.translatable("screen.unsuspiciousblock.archaeology_journal.collection_locked")
                            .withStyle(TooltipBuilder.LABEL))
                    .build();
        }
        if (recommendationHovered && !child.adjustmentHints().isEmpty()) {
            return JournalTooltipBuilder.buildRecommendRich(child.displayName());
        }
        return JournalTooltipBuilder.buildChildTableRich(child.displayName(), child.tableId(), child.probability(),
                child.conditions(), child.luckAffected(), child.adjustmentHints());
    }

    private void rebuildGroups(Map<String, Probability> sourceGroups) {
        this.directItems.clear();
        this.groups.clear();
        Map<GroupKey, List<Discovery>> groupedItems = new LinkedHashMap<>();
        for (Discovery item : items) {
            if (item.placement().direct()) {
                directItems.add(item);
            }
            for (GroupKey group : item.placement().groups()) {
                groupedItems.computeIfAbsent(group, ignored -> new ArrayList<>()).add(item);
            }
        }
        sourceGroups.keySet().stream().sorted().forEach(source -> {
            GroupKey key = GroupKey.source(source);
            var members = groupedItems.get(key);
            if (members != null) addGroup(key, List.copyOf(members), sourceGroups.get(source));
        });
        groupedItems.forEach((key, members) -> {
            if (key.kind() == GroupKind.TAG) addGroup(key, List.copyOf(members), null);
        });
        this.groupView = List.copyOf(this.groups.values());
    }

    private void addGroup(GroupKey key, List<Discovery> members, @Nullable Probability probability) {
        var discovered = members.stream().filter(GridItem.class::isInstance).map(GridItem.class::cast).toList();
        this.groups.put(key, new GridGroup(key, members, !discovered.isEmpty(), probability, discovered.size(),
                discovered.stream().anyMatch(item -> item.focus() == Focus.MATCH),
                discovered.stream().limit(3).map(GridItem::stack).toList()));
    }

    private static Component groupTitle(GroupKey key) {
        return switch (key.kind()) {
            case TAG -> JournalTooltipBuilder.localizedTagName(ResourceLocation.parse(key.value()));
            case SOURCE -> LootReadableFormat.modDisplayName(key.value());
        };
    }

    private static Component groupProgress(GridGroup group) {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.tag_group_progress_short",
                group.discoveredCount(), group.members().size());
    }

    private static UiRichTooltipSpec backTooltip(GroupKey key) {
        String advancedId = key.kind() == GroupKind.TAG ? "#" + key.value() : key.value();
        return JournalTooltipBuilder.buildGroupBackRich(groupTitle(key), advancedId);
    }

    // 语言资源实例变化时丢弃逐帧文案缓存：文字随语言变，几何与数据不随。
    private void refreshTextCacheLanguage() {
        Language language = Language.getInstance();
        if (language != this.cachedLanguage) {
            this.cachedLanguage = language;
            this.probabilityTextCache.clear();
            this.displayNameTextCache.clear();
        }
    }

    // 概率文案按数据实例缓存：实例字段（概率/声明触发率/不确定性等级）不可变，只随语言变化。
    private String probabilityText(Object key, Probability probability) {
        return this.probabilityTextCache.computeIfAbsent(key,
                ignored -> JournalProbability.card(probability).getString());
    }

    // 名称文案按数据实例缓存：Component 的解析结果只随语言变化。
    private String displayNameText(Object key, Component name) {
        return this.displayNameTextCache.computeIfAbsent(key, ignored -> name.getString());
    }

    private void resetHoverState() {
        controlsDirty = true;
        Arrays.fill(this.slotScrollTicks, 0);
        Arrays.fill(this.slotWasHovered, false);
    }

    /** 物品标签和注入来源共享页内导航，各自拥有稳定标识。 */
    public record GroupKey(GroupKind kind, String value) {
        public static GroupKey tag(ResourceLocation tag) { return new GroupKey(GroupKind.TAG, tag.toString()); }
        public static GroupKey source(String namespace) { return new GroupKey(GroupKind.SOURCE, namespace); }
    }

    /** 网格组的两类来源。 */
    public enum GroupKind { TAG, SOURCE }

    /** 按当前玩家进度派生的分组内容。 */
    private record GridGroup(GroupKey id, List<Discovery> members, boolean unlocked, @Nullable Probability probability,
                            int discoveredCount, boolean hasHighlightedMember,
                            List<ItemStack> previewStacks) implements GridContent {
    }

    /**
     * 子表导航入口展示数据。
     */
    public record ChildTableEntry(ResourceLocation tableId, Component displayName, boolean unlocked,
                                  Probability probability,
                                  List<LootConditionInfo> conditions,
                                  List<ItemStack> previewItems,
                                  boolean luckAffected,
                                  List<PathHint> adjustmentHints, List<LootInvocationRef> calls,
                                  Map<LootInvocationAddress, Probability> callProbabilities) implements GridContent {
        public ChildTableEntry {
            calls = List.copyOf(calls);
            callProbabilities = Map.copyOf(callProbabilities);
            conditions = List.copyOf(conditions);
            previewItems = List.copyOf(previewItems);
            adjustmentHints = probability.primaryReading() instanceof Probability.Excluded ? List.of() : List.copyOf(adjustmentHints);
        }
    }

    /**
     * Tooltip 数据：携带物品堆叠、附魔等原版 tooltip 之外需要追加的统计信息。
     * <p>
     * count 为 -1 表示无获取统计（如日志详情页），不追加 "Acquired" 行；
     * probability 为 null 时不追加 "Drop Chance" 行。
     * discovered=false 时只展示未发现状态，不携带物品身份、概率或获取路径。
     */
    public record TooltipData(ItemStack stack, @Nullable Component hint, int count, @Nullable Probability probability,
                              @Nullable Probability identityProbability, List<LootAcquisitionPath> acquisitionPaths,
                              boolean injected,
                              boolean discovered,
                              List<DeclaredChance> declaredChances,
                              List<PathHint> adjustmentHints,
                              @Nullable Component displayName,
                              @Nullable LootResultSignature signature,
                              @Nullable String activeSourceGroup, @Nullable ConfirmedRemoval removal) {
    }

    /** 目录结构决定格子归属，隐藏内容只保留排版所需的分组。 */
    public record Placement(boolean direct, List<GroupKey> groups) {}

    /** 发现门禁在构建展示内容前生效。 */
    public sealed interface Discovery extends GridContent permits Hidden, GridItem {
        Placement placement();
    }

    /** 未发现格只占据位置。 */
    public record Hidden(Placement placement) implements Discovery {}

    /** 物品在本次场景中受到的限制。 */
    public enum Availability { NORMAL, BLOCKED, EXCLUDED, REMOVED }

    /** 搜索聚焦与来源可用性独立，跳转轮廓由网格的阅读位置决定。 */
    public enum Focus {
        NORMAL, MATCH;

        /** 仅高亮已发现且实际命中的物品。 */
        public static Focus of(boolean match) {
            return match ? MATCH : NORMAL;
        }
    }

    /** 物品网格保留签名与物品级测量，名称和进度由已发现签名决定。 */
    public record GridItem(ResourceLocation id, Component displayName, @Nullable Component tooltipHint,
                           Probability probability, @Nullable Probability identityProbability, Placement placement, int count,
                           LootResultSignature signature, Focus focus,
                           List<LootAcquisitionPath> acquisitionPaths,
                           boolean injected,
                           List<DeclaredChance> declaredChances,
                           List<PathHint> adjustmentHints, @Nullable ConfirmedRemoval removal) implements Discovery {

        /** 计算状态与可获得性独立于搜索聚焦。 */
        public Availability availability() {
            if (removal != null) {
                return Availability.REMOVED;
            }
            return switch (probability.primaryReading()) {
                case Probability.Excluded ignored -> Availability.EXCLUDED;
                case Probability.NeedsCondition ignored -> Availability.BLOCKED;
                default -> Availability.NORMAL;
            };
        }

        private boolean unavailable() {
            return availability() == Availability.EXCLUDED || availability() == Availability.REMOVED;
        }

        /** 排序和卡片使用相同的变体口径。 */
        public JournalProbability.ChanceReading reading() {
            return JournalProbability.ChanceReading.item(probability, identityProbability);
        }

        public ItemStack stack() {
            if (this.signature != null) {
                ItemStack preview = JournalClientConnection.previewSignature(this.signature);
                if (!preview.isEmpty()) {
                    return preview;
                }
            }
            return new ItemStack(BuiltInRegistries.ITEM.get(this.id));
        }
    }
}
