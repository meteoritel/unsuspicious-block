package com.meteorite.unsuspiciousblock.client.ui.journal.catalog;

import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.RuntimeCandidates;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.entry.ArchaeologyJournalEntry;
import com.meteorite.unsuspiciousblock.client.ui.panel.DetailOverlayPanel;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.Focus;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.GroupKey;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.Placement;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState.ProgressView;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.CatalogSorter;
import com.meteorite.unsuspiciousblock.client.ui.support.ClientLootTableLanguageStore;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalSearchQuery.LowercaseItem;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalSearchQuery;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalUiPreferencesStore;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.ItemSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.TableSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogQueryIndex;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.DeclaredChance;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootOriginKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogCategoryDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 考古笔记视图模型——管理分类首页、父子目录、搜索排序与右页数据快照。
 */
public class JournalViewModel {

    private ArchaeologyJournalState state;
    private static final int CHILD_PREVIEW_SIZE = 3;

    private Map<ResourceLocation, TableSummary> catalogSummaries = Map.of();
    private @Nullable RuntimeCandidates runtimeCandidates;
    private final Map<ResourceLocation, ArchaeologyJournalEntry> allViews = new LinkedHashMap<>();
    private final List<ArchaeologyJournalEntry> tableViews = new ArrayList<>();
    private final List<RowMeta> rowMetadata = new ArrayList<>();
    private final List<CategoryEntryData> categoryViews = new ArrayList<>();
    private final Map<ResourceLocation, List<ResourceLocation>> parentIdsByChild = new LinkedHashMap<>();
    private final Map<ResourceLocation, Set<ResourceLocation>> categoryIdsByTable = new LinkedHashMap<>();
    private final Map<ResourceLocation, Set<ResourceLocation>> membersByCategory = new LinkedHashMap<>();
    private CatalogStructure structure = CatalogStructure.empty();
    private final Set<ResourceLocation> expandedRoots = new LinkedHashSet<>();
    private @Nullable LootInvocationAddress selectedChildInvocation;
    private boolean categoryHome = true;
    @Nullable
    private ResourceLocation selectedCategory;
    private int selectedIndex = -1;
    private int totalTableCount;
    private int globalUnlockedTableCount;
    private JournalSearchQuery currentSearch = JournalSearchQuery.EMPTY;
    private CatalogSorter.SortOrder currentSortOrder = CatalogSorter.SortOrder.DEFAULT;
    private boolean sortDescending;
    private boolean hideLocked;
    private boolean filteredCategories;
    private boolean filteredSearch;
    private long lastConnectionEpoch;
    private long lastScenarioRevision;
    private long lastNameRevision = -1;
    private Language lastLanguage;
    private long lastStateRevision;
    private boolean lastReadingReady;
    private long lastLogRevision;

    private @Nullable Map<ResourceLocation, List<ResourceLocation>> firstPathsByTableCache;
    private final Map<ResourceLocation, List<ItemSummary>> subtreeItemsCache = new LinkedHashMap<>();
    private @Nullable TableDefinition gridDefinition;
    private @Nullable GridCacheKey gridCacheKey;
    private @Nullable BuildGridResult gridCacheResult;

    private final Map<ResourceLocation, String> displayNameTexts = new LinkedHashMap<>();
    private final Map<ResourceLocation, String> lowercaseTableNames = new LinkedHashMap<>();
    private long nameOverrideRevision = Long.MIN_VALUE;
    private final Map<ItemSummary, LowercaseItem> itemSearchTexts = new IdentityHashMap<>();
    private final Map<ResourceLocation, LowercaseItem> collectedItemSearchTexts = new HashMap<>();
    private @Nullable Map<ResourceLocation, TableSummary> nameCacheCatalog;
    private Language nameCacheLanguage;

    public JournalViewModel() {
        this.state = ArchaeologyJournalClientState.getState();
    }

    public void initRevisions() {
        this.lastConnectionEpoch = JournalClientConnection.epoch();
        this.lastLogRevision = JournalClientConnection.log().sortRevision();
        this.lastScenarioRevision = JournalClientConnection.scenario().projectionRevision();
        this.lastNameRevision = ClientLootTableLanguageStore.revision();
        this.lastLanguage = Language.getInstance();
        this.state = ArchaeologyJournalClientState.getState();
        reloadCatalog();
        this.lastStateRevision = ArchaeologyJournalClientState.getStateRevision();
        this.lastReadingReady = ArchaeologyJournalClientState.isReadingReady();
    }

    /**
     * 接收目录工具栏的同批查询输入，投影刷新由根装配点调用。
     */
    public void applyCatalogState(CatalogQueryState queryState) {
        if (currentSearch.isEmpty() != queryState.search().isEmpty()) selectedChildInvocation = null;
        this.currentSearch = queryState.search();
        this.currentSortOrder = queryState.sortOrder();
        this.sortDescending = queryState.sortDescending();
        this.hideLocked = queryState.hideLocked();
    }

    public List<ArchaeologyJournalEntry> tableViews() {
        return this.tableViews;
    }

    /** 当前目录是否收录该表。 */
    public boolean hasCatalogTable(ResourceLocation table) {
        return catalogSummaries.containsKey(table);
    }

    public boolean isNavigationTargetValid(ResourceLocation table) {
        var entry = allViews.get(table);
        return entry != null && entry.unlocked();
    }

    /** 欢迎页的定位入口仅指向已发现且在本次筛选下路径可见的目录项。 */
    public boolean canOpenFromWelcome(ResourceLocation table) {
        if (!isNavigationTargetValid(table)) return false;
        var parents = firstPathsByTable().get(table);
        return parents != null && (!hideLocked || parents.stream().allMatch(this::isNavigationTargetValid));
    }

    public List<CategoryEntryData> categoryViews() {
        return List.copyOf(this.categoryViews);
    }

    public int selectedIndex() {
        return this.selectedIndex;
    }

    public void setSelectedIndex(int index) {
        this.selectedIndex = index;
        this.selectedChildInvocation = null;
        if (index < 0 || index >= this.tableViews.size()) {
            return;
        }

        ResourceLocation selectedId = this.tableViews.get(index).id();
        // 搜索结果来自全目录，选中时同步正式分类与父级展开状态，确保退出搜索后仍能定位同一条目。
        if (!this.currentSearch.isEmpty()) {
            prepareNavigationTo(selectedId);
        }
        if (this.selectedCategory != null
                && this.categoryIdsByTable.getOrDefault(selectedId, Set.of()).contains(this.selectedCategory)) {
            JournalUiPreferencesStore.rememberCategorySelection(
                    this.selectedCategory, selectedId);
        }
    }

    public boolean isCategoryHome() {
        return this.categoryHome && this.currentSearch.isEmpty();
    }

    public boolean isCategoryHomeMode() {
        return this.categoryHome;
    }

    @Nullable
    public ResourceLocation selectedCategory() {
        return this.selectedCategory;
    }

    public Set<ResourceLocation> expandedRoots() {
        return Set.copyOf(this.expandedRoots);
    }

    public void showCategoryHome() {
        this.categoryHome = true;
        this.selectedIndex = -1;
    }

    public void enterCategory(ResourceLocation categoryId) {
        this.categoryHome = false;
        this.selectedCategory = categoryId;
        this.selectedIndex = -1;
    }

    public void restoreDirectoryState(boolean home, @Nullable ResourceLocation categoryId,
                                      Set<ResourceLocation> expanded) {
        this.categoryHome = home;
        this.selectedCategory = categoryId;
        this.expandedRoots.clear();
        this.expandedRoots.addAll(expanded);
    }

    public void toggleExpanded(int rowIndex) {
        if (rowIndex < 0 || rowIndex >= this.rowMetadata.size()) return;
        ResourceLocation id = this.tableViews.get(rowIndex).id();
        if (!this.rowMetadata.get(rowIndex).hasChildren()) return;
        if (!this.expandedRoots.add(id)) this.expandedRoots.remove(id);
    }

    // 默认定位优先使用目标自己的顶层入口。
    public boolean prepareNavigationTo(ResourceLocation tableId) {
        List<ResourceLocation> parentPath = firstPathsByTable().get(tableId);
        if (parentPath == null) return false;
        ResourceLocation rootId = parentPath.isEmpty() ? tableId : parentPath.getFirst();
        this.selectedCategory = this.structure.rootCategories().get(rootId);
        this.categoryHome = false;
        this.expandedRoots.addAll(parentPath);
        return true;
    }

    /** 子表的显式调用路径优先于目录行路径。空地址或顶层地址交由当前目录确定默认入口。 */
    public void selectChildInvocation(@Nullable LootInvocationAddress address) {
        selectedChildInvocation = address == null || address.path().isEmpty() ? null : address;
    }

    /** 供右页和导航历史读取当前调用地址。 */
    public @Nullable LootInvocationAddress selectedInvocation() {
        var row = selectedLocation();
        if (row == null) return null;
        if (selectedChildInvocation != null && selectedChildInvocation.tableId().equals(row.table())) {
            return selectedChildInvocation;
        }
        if (row.parentPath().isEmpty() || !currentSearch.isEmpty()) {
            var root = JournalClientConnection.scenario().defaultInvocation(row.table());
            return root == null ? null : root.address();
        }
        var calls = treeCalls(row);
        return calls.isEmpty() ? null : calls.getFirst().address();
    }

    /** 只列出当前目录行所代表的物理调用。 */
    public List<LootInvocationRef> treeCalls(RowLocation row) {
        if (row.parentPath().isEmpty() || !currentSearch.isEmpty()) return List.of();
        var session = JournalClientConnection.scenario();
        var entries = session.entries(row.table());
        var root = session.defaultInvocation(row.parentPath().getFirst());
        if (entries == null || root == null) return List.of();
        return entries.entryRefs().stream().filter(ref -> {
            var address = ref.address();
            return address.kind() == root.address().kind()
                    && address.entryId().equals(root.address().entryId())
                    && address.rootTable().equals(root.address().rootTable())
                    && displayedParents(address).equals(row.parentPath());
        }).toList();
    }

    private List<ResourceLocation> displayedParents(LootInvocationAddress address) {
        ResourceLocation displayed = address.rootTable();
        List<ResourceLocation> parents = new ArrayList<>();
        for (var call : address.path()) {
            if (!catalogSummaries.get(displayed).childTables().contains(call.target())) continue;
            parents.add(displayed);
            displayed = call.target();
        }
        return parents;
    }

    /** 从当前出现路径展开子表，同一表在其他父路径的出现位置不参与定位。 */
    public @Nullable RowLocation prepareNavigationToChild(ResourceLocation childId) {
        RowLocation parent = selectedLocation();
        if (parent == null || !catalogSummaries.containsKey(childId)) return null;
        selectedCategory = parent.category();
        categoryHome = false;
        List<ResourceLocation> path = new ArrayList<>(parent.parentPath());
        path.add(parent.table());
        expandedRoots.addAll(path);
        return new RowLocation(parent.category(), path, childId);
    }

    /** 返回当前投影中同一出现位置的行。 */
    public int findRow(RowLocation location) {
        for (int index = 0; index < tableViews.size(); index++) {
            if (location.equals(rowLocation(index))) return index;
        }
        return -1;
    }

    /** 表级阅读目标优先定位自身的顶层入口。 */
    public int findNavigationRow(ResourceLocation tableId) {
        int fallback = -1;
        for (int index = 0; index < tableViews.size(); index++) {
            if (!tableViews.get(index).id().equals(tableId)) continue;
            if (rowMetadata.get(index).parentPath().isEmpty()) return index;
            if (fallback < 0) fallback = index;
        }
        return fallback;
    }

    /** 捕获行身份，供导航历史和子页返回使用。 */
    public @Nullable RowLocation selectedLocation() {
        return selectedIndex < 0 ? null : rowLocation(selectedIndex);
    }

    private RowLocation rowLocation(int index) {
        ResourceLocation table = tableViews.get(index).id();
        List<ResourceLocation> path = rowMetadata.get(index).parentPath();
        ResourceLocation root = path.isEmpty() ? table : path.getFirst();
        return new RowLocation(structure.rootCategories().get(root), path, table);
    }

    /** 目录行的完整出现位置，与共享的表级进度身份分别使用。 */
    public record RowLocation(@Nullable ResourceLocation category, List<ResourceLocation> parentPath, ResourceLocation table) {
        public RowLocation {
            parentPath = List.copyOf(parentPath);
        }
    }

    public boolean rowHasChildren(int rowIndex) {
        return rowIndex >= 0 && rowIndex < this.rowMetadata.size()
                && this.rowMetadata.get(rowIndex).hasChildren();
    }

    public boolean rowExpanded(int rowIndex) {
        return rowIndex >= 0 && rowIndex < this.rowMetadata.size()
                && this.rowMetadata.get(rowIndex).expanded();
    }

    public boolean rowIsChild(int rowIndex) {
        return rowIndex >= 0 && rowIndex < this.rowMetadata.size() && this.rowMetadata.get(rowIndex).child();
    }

    public List<Component> rowReferencingParentNames(int rowIndex) {
        if (rowIndex < 0 || rowIndex >= this.rowMetadata.size()) return List.of();
        ResourceLocation childId = this.tableViews.get(rowIndex).id();
        Set<ResourceLocation> rowCategories = new LinkedHashSet<>(this.rowMetadata.get(rowIndex).categoryIds());
        return this.parentIdsByChild.getOrDefault(childId, List.of()).stream()
                .filter(parentId -> rowCategories.isEmpty()
                        || this.categoryIdsByTable.getOrDefault(parentId, Set.of()).stream()
                        .anyMatch(rowCategories::contains))
                .sorted(Comparator.comparing((ResourceLocation parentId) -> parentDisplayName(parentId).getString(),
                                String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(ResourceLocation::toString))
                .map(this::parentDisplayName)
                .toList();
    }

    private Component parentDisplayName(ResourceLocation parentId) {
        ArchaeologyJournalEntry parent = this.allViews.get(parentId);
        return parent != null ? parent.displayName() : Component.literal(parentId.getPath());
    }

    @Nullable
    public ResourceLocation selectedTableId() {
        ArchaeologyJournalEntry selected = selectedTable();
        return selected != null ? selected.id() : null;
    }

    @Nullable
    public ArchaeologyJournalEntry selectedTable() {
        return this.selectedIndex >= 0 && this.selectedIndex < this.tableViews.size()
                ? this.tableViews.get(this.selectedIndex) : null;
    }

    public int totalTableCount() {
        return this.totalTableCount;
    }

    public int displayedUnlockedTableCount() {
        CategoryEntryData category = selectedCategoryView();
        return category != null ? category.unlocked() : this.globalUnlockedTableCount;
    }

    public int displayedTableCount() {
        CategoryEntryData category = selectedCategoryView();
        return category != null ? category.total() : this.totalTableCount;
    }

    /** 仅返回当前浏览分类的公开信息。 */
    @Nullable
    public CategoryEntryData selectedCategoryView() {
        if (this.categoryHome || this.selectedCategory == null) return null;
        return this.categoryViews.stream()
                .filter(category -> category.id().equals(this.selectedCategory))
                .findFirst().orElse(null);
    }

    public boolean isEmpty() {
        return this.tableViews.isEmpty();
    }

    private void reloadCatalog() {
        catalogSummaries = ArchaeologyJournalClientState.catalogTables();
        structure = ArchaeologyJournalClientState.getCatalogStructure();
        runtimeCandidates = JournalClientConnection.scenario().runtimeCandidates();
        rebuildRelationshipIndexes();
        firstPathsByTableCache = null;
        subtreeItemsCache.clear();
        gridDefinition = null;
        nameCacheCatalog = null;
    }

    /** 根 Screen 需要提交的最小刷新范围。 */
    public enum Refresh { NONE, ORDER, RIGHT_PAGE, CONTENT }

    public Refresh refreshIfNeeded() {
        long epoch = JournalClientConnection.epoch();
        long logRevision = JournalClientConnection.log().sortRevision();
        boolean connectionChanged = epoch != lastConnectionEpoch;
        lastConnectionEpoch = epoch;
        boolean catalogChanged = catalogSummaries != ArchaeologyJournalClientState.catalogTables();
        long stateRevision = ArchaeologyJournalClientState.getStateRevision();
        boolean readingReady = ArchaeologyJournalClientState.isReadingReady();
        boolean readinessChanged = readingReady != lastReadingReady;
        lastReadingReady = readingReady;
        long names = ClientLootTableLanguageStore.revision();
        Language language = Language.getInstance();
        boolean namesChanged = names != lastNameRevision || language != lastLanguage;
        lastNameRevision = names;
        lastLanguage = language;
        boolean logChanged = logRevision != lastLogRevision;
        lastLogRevision = logRevision;
        boolean progressChanged = stateRevision != lastStateRevision;
        if (connectionChanged || progressChanged) {
            lastStateRevision = stateRevision;
            state = ArchaeologyJournalClientState.getState();
        }
        if (connectionChanged || catalogChanged) reloadCatalog();
        long scenarioRevision = JournalClientConnection.scenario().projectionRevision();
        boolean scenarioChanged = scenarioRevision != lastScenarioRevision;
        lastScenarioRevision = scenarioRevision;
        boolean candidatesChanged = scenarioChanged && refreshScenarioCandidates();
        if (connectionChanged || readinessChanged || namesChanged || catalogChanged || progressChanged) {
            return Refresh.CONTENT;
        }
        if (candidatesChanged || logChanged && currentSortOrder == CatalogSorter.SortOrder.UPDATE_TIME) {
            return Refresh.ORDER;
        }
        return scenarioChanged ? Refresh.RIGHT_PAGE : Refresh.NONE;
    }

    // 只替换新发现影响的目录行，静态候选和其他表的行对象继续复用。
    private boolean refreshScenarioCandidates() {
        var previous = runtimeCandidates;
        var next = JournalClientConnection.scenario().runtimeCandidates();
        if (next == previous) return false;
        runtimeCandidates = next;
        if (previous != null) previous.items().forEach(itemSearchTexts::remove);
        ResourceLocation previousTable = previous == null ? null : previous.table();
        ResourceLocation nextTable = next == null ? null : next.table();
        boolean moved = !Objects.equals(previousTable, nextTable);
        boolean changed = false;
        if (moved && previousTable != null) changed = refreshCandidateCount(previousTable);
        if (nextTable != null) changed |= refreshCandidateCount(nextTable);
        var previousDirect = previous == null ? Map.of() : previous.directByItem();
        var nextDirect = next == null ? Map.of() : next.directByItem();
        boolean searchChanged = currentSearch.searchesItems()
                && (!previousDirect.equals(nextDirect) || moved && !nextDirect.isEmpty());
        return searchChanged || changed && currentSortOrder == CatalogSorter.SortOrder.ITEM_COUNT;
    }

    private boolean refreshCandidateCount(ResourceLocation table) {
        var view = allViews.get(table);
        if (view == null) return false;
        int count = directItemCount(table);
        if (view.itemCount() == count) return false;
        var updated = new ArchaeologyJournalEntry(table, view.displayName(), view.type(), count, view.unlocked(), view.favorite());
        allViews.put(table, updated);
        for (int index = 0; index < tableViews.size(); index++) {
            if (tableViews.get(index) == view) tableViews.set(index, updated);
        }
        return true;
    }

    private int directItemCount(ResourceLocation table) {
        int count = ArchaeologyJournalClientState.directItems(table).size();
        if (runtimeCandidates != null && runtimeCandidates.table().equals(table)) {
            for (var items : runtimeCandidates.directByItem().values()) count += items.size();
        }
        return count;
    }

    public void reorderRows() {
        ResourceLocation table = selectedTableId();
        List<ResourceLocation> path = table == null ? List.of() : this.rowMetadata.get(this.selectedIndex).parentPath();
        rebuildTableRows();
        this.selectedIndex = resolveSelectedIndex(table, path);
    }

    /**
     * 同批重建分类、目录行与选择，视图提交由根 Screen 统一完成。
     */
    public void rebuildViewModels() {
        ResourceLocation selectedId = selectedTableId();
        List<ResourceLocation> selectedPath = selectedId == null ? List.of()
                : this.rowMetadata.get(this.selectedIndex).parentPath();
        this.allViews.clear();
        int unlocked = 0;
        for (Map.Entry<ResourceLocation, TableSummary> entry : this.catalogSummaries.entrySet()) {
            ResourceLocation id = entry.getKey();
            var progress = state.getTable(id);
            ArchaeologyJournalEntry view = new ArchaeologyJournalEntry(id, ClientLootTableLanguageStore.displayName(id),
                    entry.getValue().type(), directItemCount(id), progress != null && progress.isUnlocked(),
                    JournalUiPreferencesStore.isFavorite(id));
            this.allViews.put(id, view);
            if (view.unlocked()) unlocked++;
        }
        this.totalTableCount = this.allViews.size();
        this.globalUnlockedTableCount = unlocked;
        rebuildCategories();
        this.expandedRoots.retainAll(this.catalogSummaries.keySet());
        if (!this.categoryHome && this.currentSearch.isEmpty()
                && this.categoryViews.stream().noneMatch(category -> category.id().equals(this.selectedCategory))) {
            this.categoryHome = true;
            this.selectedCategory = null;
        }
        rebuildTableRows();

        this.selectedIndex = resolveSelectedIndex(selectedId, selectedPath);

    }

    private void rebuildCategories() {
        this.categoryViews.clear();
        filteredCategories = false;
        for (CatalogCategoryDefinition definition : this.structure.categories()) {
            Set<ResourceLocation> members = membersByCategory.getOrDefault(definition.id(), Set.of());
            if (members.isEmpty()) continue;
            int unlocked = (int) members.stream().map(this.allViews::get)
                    .filter(view -> view != null && view.unlocked()).count();
            if (this.hideLocked && unlocked == 0) {
                filteredCategories = true;
                continue;
            }
            Item iconItem = BuiltInRegistries.ITEM.get(definition.iconItem());
            if (iconItem == Items.AIR) iconItem = Items.BOOK;
            Component name = definition.translationKey().isBlank()
                    ? Component.literal(definition.fallbackName())
                    : Component.translatableWithFallback(definition.translationKey(), definition.fallbackName());
            Component description = definition.descriptionKey().isBlank()
                    ? Component.literal(definition.descriptionFallback())
                    : Component.translatableWithFallback(definition.descriptionKey(), definition.descriptionFallback());
            this.categoryViews.add(new CategoryEntryData(
                    definition.id(), name, description, new ItemStack(iconItem), unlocked, members.size()));
        }
    }

    private void rebuildTableRows() {
        this.tableViews.clear();
        this.rowMetadata.clear();
        if (isCategoryHome()) return;
        if (!this.currentSearch.isEmpty()) {
            rebuildSearchRows();
            return;
        }
        // 整个分类尚未发现时以分类说明代替重复的锁。已有发现的子表仍可沿父路径浏览。
        var category = selectedCategoryView();
        if (category == null || category.unlocked() == 0) return;
        List<ArchaeologyJournalEntry> roots = this.structure.rootCategories().entrySet().stream()
                .filter(entry -> entry.getValue().equals(this.selectedCategory))
                .map(Map.Entry::getKey).map(this.allViews::get).filter(Objects::nonNull)
                .filter(view -> !this.hideLocked || view.unlocked())
                .sorted(rootComparator())
                .toList();
        for (ArchaeologyJournalEntry root : roots) {
            addRow(root, 0, false, List.of(), List.of(this.selectedCategory));
            if (this.expandedRoots.contains(root.id())) {
                flattenChildren(root.id(), 1, List.of(root.id()), new HashSet<>());
            }
        }
    }

    /** 首页只有筛选确实遮住整个分类列表时才需要恢复入口。 */
    public boolean categoriesFilteredOut() {
        return isCategoryHome() && filteredCategories && categoryViews.isEmpty();
    }

    /** 计数与当前已发布的结果使用同一查询，避开未提交的输入草稿。 */
    public boolean showingSearchResults() {
        return !currentSearch.isEmpty();
    }

    /** 空页只区分当前查询和筛选能否恢复，不披露隐藏内容数量。 */
    public enum EmptyReason { NO_MATCH, FILTERED, CATEGORY }

    /** 仅在目录无可选条目时读取。 */
    public EmptyReason emptyReason() {
        if (!currentSearch.isEmpty()) {
            if (filteredSearch) {
                return EmptyReason.FILTERED;
            }
            return EmptyReason.NO_MATCH;
        }
        if (categoriesFilteredOut() || hideLocked && selectedCategory != null && structure.rootCategories().containsValue(selectedCategory)) {
            return EmptyReason.FILTERED;
        }
        return EmptyReason.CATEGORY;
    }

    private void rebuildSearchRows() {
        Map<ResourceLocation, List<ResourceLocation>> firstPaths = firstPathsByTable();
        List<ArchaeologyJournalEntry> matches = this.allViews.values().stream()
                .filter(view -> !this.hideLocked || view.unlocked())
                .filter(this::matchesCurrentSearch)
                .sorted(sorter())
                .toList();
        filteredSearch = matches.isEmpty() && hideLocked
                && allViews.keySet().stream().anyMatch(currentSearch::matchesLockedTableId);
        for (ArchaeologyJournalEntry view : matches) {
            List<ResourceLocation> parentPath = firstPaths.getOrDefault(view.id(), List.of());
            addRow(view, 0, !parentPath.isEmpty(), parentPath,
                    List.copyOf(this.categoryIdsByTable.getOrDefault(view.id(), Set.of())));
        }
    }

    private void flattenChildren(ResourceLocation parentId, int depth, List<ResourceLocation> path,
                                 Set<ResourceLocation> branch) {
        // 上游 rebuildTableRows 已对 selectedCategory 判空，此处防御 IDE 可空性告警
        if (this.selectedCategory == null) return;
        if (!branch.add(parentId)) return;
        TableSummary parent = this.catalogSummaries.get(parentId);
        if (parent == null) return;
        List<ArchaeologyJournalEntry> children = parent.childTables().stream().map(this.allViews::get)
                .filter(Objects::nonNull)
                .filter(view -> !this.hideLocked || view.unlocked())
                .sorted(Comparator
                        .comparing((ArchaeologyJournalEntry view) -> !hasChildTables(view.id()))
                        .thenComparing(sorter()))
                .toList();
        for (ArchaeologyJournalEntry child : children) {
            addRow(child, depth, true, path, List.of(this.selectedCategory));
            if (this.expandedRoots.contains(child.id())
                    && !this.catalogSummaries.get(child.id()).childTables().isEmpty()) {
                List<ResourceLocation> nextPath = new ArrayList<>(path);
                nextPath.add(child.id());
                flattenChildren(child.id(), depth + 1, List.copyOf(nextPath), new HashSet<>(branch));
            }
        }
    }

    private void addRow(ArchaeologyJournalEntry view, int depth, boolean child,
                        List<ResourceLocation> parentPath, List<ResourceLocation> categoryIds) {
        this.tableViews.add(view);
        boolean hasChildren = hasChildTables(view.id());
        this.rowMetadata.add(new RowMeta(depth, child, hasChildren, this.expandedRoots.contains(view.id()),
                parentPath, categoryIds));
    }

    private boolean hasChildTables(ResourceLocation tableId) {
        TableSummary table = this.catalogSummaries.get(tableId);
        return table != null && !table.childTables().isEmpty();
    }

    // —— 名称缓存与排序 ——

    // 目录定义、客户端语言与服务端补充表名各自推进版本。
    private void syncNameCaches() {
        Language language = Language.getInstance();
        long overrides = ClientLootTableLanguageStore.revision();
        if (this.nameCacheCatalog == this.catalogSummaries && this.nameCacheLanguage == language
                && this.nameOverrideRevision == overrides) {
            return;
        }
        this.nameCacheCatalog = this.catalogSummaries;
        this.nameCacheLanguage = language;
        this.nameOverrideRevision = overrides;
        this.displayNameTexts.clear();
        this.lowercaseTableNames.clear();
        this.itemSearchTexts.clear();
        this.collectedItemSearchTexts.clear();
    }

    // 目录显示名文本（原样大小写，供排序比较）
    private String displayNameText(ResourceLocation tableId) {
        syncNameCaches();
        return this.displayNameTexts.computeIfAbsent(tableId, id -> {
            ArchaeologyJournalEntry view = this.allViews.get(id);
            return view != null ? view.displayName().getString() : id.getPath();
        });
    }

    // 目录显示名的小写文本（供表级搜索匹配）
    private String lowercaseTableName(ResourceLocation tableId) {
        syncNameCaches();
        return this.lowercaseTableNames.computeIfAbsent(tableId,
                id -> displayNameText(id).toLowerCase(Locale.ROOT));
    }

    // 先匹配地点，再按需访问已发现物品索引。
    private boolean matchesCurrentSearch(ArchaeologyJournalEntry view) {
        if (!view.unlocked()) {
            return this.currentSearch.matchesLockedTableId(view.id());
        }
        if (this.currentSearch.isEmpty()) {
            return true;
        }
        if (currentSearch.matchesTableLowercase(view.id(), lowercaseTableName(view.id()), view.type())) {
            return true;
        }
        return currentSearch.searchesItems() && matchesItemSearch(view.id());
    }

    private boolean matchesItemSearch(ResourceLocation tableId) {
        var progress = ArchaeologyJournalClientState.projectProgress(tableId);
        if (progress == null) {
            return false;
        }
        syncNameCaches();
        if (matchesItems(ArchaeologyJournalClientState.directItems(tableId), progress)) {
            return true;
        }
        if (runtimeCandidates != null && runtimeCandidates.table().equals(tableId)
                && runtimeCandidates.directByItem().values().stream().anyMatch(items -> matchesItems(items, progress))) {
            return true;
        }
        for (var signature : progress.historicalItems().keySet()) {
            if (signature.isDisplayReference() && currentSearch.matchesItem(signature.itemId(), signature.variantLabel())) return true;
        }
        for (var itemId : progress.collectedItemIds()) {
            var text = collectedItemSearchTexts.computeIfAbsent(itemId,
                    id -> LowercaseItem.of(id, CatalogIndexData.displayName(id, null).getString()));
            if (currentSearch.matchesItemLowercase(text)) {
                return true;
            }
        }
        return false;
    }

    private static String searchName(LootResultSignature signature, Component name) {
        return signature.isDisplayReference() ? name.getString() + " " + signature.variantLabel() : name.getString();
    }

    private boolean matchesItems(List<ItemSummary> items, ProgressView progress) {
        for (var item : items) {
            if (!discovered(progress, item.signature())) {
                continue;
            }
            var text = itemSearchTexts.computeIfAbsent(item, candidate -> LowercaseItem.of(
                    candidate.itemId(), searchName(candidate.signature(), CatalogIndexData.displayName(candidate.itemId(), candidate.customName()))));
            if (currentSearch.matchesItemLowercase(text)) return true;
        }
        return false;
    }

    // 排序比较器：名称文本走缓存，避免每次比较都做一次翻译查询
    private Comparator<ArchaeologyJournalEntry> sorter() {
        return CatalogSorter.getComparator(this.currentSortOrder, this.sortDescending,
                view -> displayNameText(view.id()));
    }

    private Comparator<ArchaeologyJournalEntry> rootComparator() {
        Comparator<ArchaeologyJournalEntry> base = sorter();
        if (this.currentSortOrder != CatalogSorter.SortOrder.FAVORITE) return base;
        Set<ResourceLocation> favoriteAncestors = new HashSet<>();
        ArrayDeque<ResourceLocation> pending = new ArrayDeque<>();
        allViews.values().stream().filter(ArchaeologyJournalEntry::favorite).map(ArchaeologyJournalEntry::id)
                .forEach(pending::addLast);
        while (!pending.isEmpty()) {
            ResourceLocation id = pending.removeFirst();
            if (favoriteAncestors.add(id)) pending.addAll(parentIdsByChild.getOrDefault(id, List.of()));
        }
        return Comparator.comparing((ArchaeologyJournalEntry view) -> !favoriteAncestors.contains(view.id()))
                .thenComparing(base);
    }

    private void collectDescendants(ResourceLocation id, Set<ResourceLocation> output) {
        if (!output.add(id)) return;
        TableSummary table = this.catalogSummaries.get(id);
        if (table != null) table.childTables().forEach(child -> collectDescendants(child, output));
    }

    private void rebuildRelationshipIndexes() {
        this.parentIdsByChild.clear();
        Map<ResourceLocation, LinkedHashSet<ResourceLocation>> parents = new LinkedHashMap<>();
        for (TableSummary parent : this.catalogSummaries.values()) {
            for (ResourceLocation childId : parent.childTables()) {
                if (this.catalogSummaries.containsKey(childId)) {
                    parents.computeIfAbsent(childId, ignored -> new LinkedHashSet<>()).add(parent.id());
                }
            }
        }
        parents.forEach((childId, parentIds) ->
                this.parentIdsByChild.put(childId, List.copyOf(parentIds)));

        categoryIdsByTable.clear();
        membersByCategory.clear();
        structure.rootCategories().forEach((root, category) ->
                collectDescendants(root, membersByCategory.computeIfAbsent(category, ignored -> new LinkedHashSet<>())));
        membersByCategory.forEach((category, members) -> {
            members.retainAll(catalogSummaries.keySet());
            for (ResourceLocation table : members) {
                categoryIdsByTable.computeIfAbsent(table, ignored -> new LinkedHashSet<>()).add(category);
            }
        });
    }

    // 从所有顶层入口同时逐层访问，直接收录的表优先保留自己的入口。
    private Map<ResourceLocation, List<ResourceLocation>> firstPathsByTable() {
        if (this.firstPathsByTableCache == null) {
            Map<ResourceLocation, List<ResourceLocation>> result = new LinkedHashMap<>();
            List<ResourceLocation> roots = this.structure.rootCategories().keySet().stream().sorted().toList();
            roots.forEach(root -> result.put(root, List.of()));
            ArrayDeque<ResourceLocation> pending = new ArrayDeque<>(roots);
            while (!pending.isEmpty()) {
                ResourceLocation parent = pending.removeFirst();
                TableSummary definition = this.catalogSummaries.get(parent);
                if (definition == null || definition.childTables().isEmpty()) continue;
                List<ResourceLocation> parentPath = new ArrayList<>(result.get(parent));
                parentPath.add(parent);
                List<ResourceLocation> path = List.copyOf(parentPath);
                for (ResourceLocation child : definition.childTables()) {
                    if (result.putIfAbsent(child, path) == null) pending.addLast(child);
                }
            }
            this.firstPathsByTableCache = Map.copyOf(result);
        }
        return this.firstPathsByTableCache;
    }

    public List<CatalogEntryData> buildCatalogEntries() {
        List<CatalogEntryData> result = new ArrayList<>();
        for (int index = 0; index < this.tableViews.size(); index++) {
            ArchaeologyJournalEntry view = this.tableViews.get(index);
            RowMeta meta = this.rowMetadata.get(index);
            result.add(new CatalogEntryData(view.id(), view.displayName(), view.unlocked(), view.favorite(),
                    meta.depth(), meta.child(), meta.hasChildren(), meta.expanded(),
                    meta.parentPath(), meta.categoryIds()));
        }
        return result;
    }

    /** 右页只投影当前表的场景定义及其直接子表的发现进度。 */
    public @Nullable BuildGridResult buildGridItems() {
        ResourceLocation table = selectedTableId();
        if (table == null || !isNavigationTargetValid(table)) {
            gridDefinition = null;
            gridCacheKey = null;
            gridCacheResult = null;
            return null;
        }
        var summary = catalogSummaries.get(table);
        var session = JournalClientConnection.scenario();
        var definition = session.presentation(table);
        var descriptor = session.descriptor(table);
        var progress = ArchaeologyJournalClientState.projectProgress(table);
        var children = definition == null ? summary.childTables() : definition.childTables();
        var childProgress = children.stream().map(state::getTable).toList();
        GridCacheKey key = new GridCacheKey(table, progress, childProgress, lastNameRevision, lastLanguage,
                currentSearch.rawQuery(), currentSearch.mode(), session.projectionRevision());
        if (definition == gridDefinition && key.equals(gridCacheKey)) return gridCacheResult;

        var snapshot = session.snapshot(table);
        gridCacheResult = rebuildGridItems(summary, definition, progress, descriptor,
                snapshot);
        gridCacheKey = key;
        gridDefinition = definition;
        return gridCacheResult;
    }

    private BuildGridResult rebuildGridItems(TableSummary summary, @Nullable TableDefinition definition,
                                             @Nullable ProgressView progress, @Nullable LootInvocationCatalog.Descriptor descriptor,
                                             @Nullable ScenarioTableSnapshot snapshot) {
        var measurement = snapshot == null ? null : snapshot.measurement();
        var excludedOwners = excludedOwners(snapshot);
        ResourceLocation table = summary.id();
        Map<ResourceLocation, Probability> identities = measurement == null ? Map.of() : measurement.identities();
        List<ItemGridPanel.Discovery> gridItems = new ArrayList<>();
        Set<ResourceLocation> luckAffectedChildren = new HashSet<>();
        if (definition == null) {
            for (var item : ArchaeologyJournalClientState.directItems(table)) {
                var placement = new Placement(true, List.of());
                if (discovered(progress, item.signature())) {
                    gridItems.add(buildPendingGridItem(item, progress, placement));
                } else {
                    gridItems.add(new ItemGridPanel.Hidden(placement));
                }
            }
        } else {
            Set<ResourceLocation> splitIdentities = new HashSet<>();
            for (var item : definition.items()) {
                if (item.signature().similarInjectionSource() != null) {
                    splitIdentities.add(item.id());
                }
            }
            for (ItemDefinition item : definition.items()) {
                for (LootAcquisitionPath path : item.acquisitionPaths()) {
                    if (path.sourceChildTable() != null && path.luckAffected()) {
                        luckAffectedChildren.add(path.sourceChildTable());
                    }
                }
                if (CatalogQueryIndex.hasDirectSource(item)) {
                    var placement = placement(item, definition.sourceGroups());
                    if (!discovered(progress, item.signature())) {
                        gridItems.add(new ItemGridPanel.Hidden(placement));
                        continue;
                    }
                    var identityProbability = splitIdentities.contains(item.id()) ? null : identities.get(item.id());
                    String excludedOwner = excludedOwners.get(item.signature());
                    gridItems.add(buildDirectGridItem(item, progress, identityProbability, placement, excludedOwner));
                }
            }
        }
        Map<String, Probability> groups = new LinkedHashMap<>();
        if (definition != null) {
            groups.putAll(definition.sourceGroups());
        }
        if (progress != null && !progress.collectedSimilarItems().isEmpty()) {
            var shown = new HashSet<LootResultSignature>();
            for (var entry : gridItems) {
                if (entry instanceof ItemGridPanel.GridItem item) {
                    shown.add(item.signature());
                }
            }
            for (var signature : progress.collectedSimilarItems()) {
                String owner = Objects.requireNonNull(signature.similarInjectionSource());
                groups.putIfAbsent(owner, Probability.Witness.INSTANCE);
                if (!shown.contains(signature)) {
                    var placement = new Placement(false, List.of(GroupKey.source(owner)));
                    gridItems.add(buildSimilarGridItem(signature, Probability.Witness.INSTANCE, List.of(),
                            progress, placement, null));
                }
            }
        }
        gridItems.sort(Comparator.comparing(
                entry -> entry instanceof ItemGridPanel.GridItem item ? item.reading().evidence() : null,
                Comparator.nullsLast(JournalProbability.ORDER)));

        List<ItemGridPanel.ChildTableEntry> childEntries = new ArrayList<>();
        var childMeasurements = new HashMap<ResourceLocation, Map<LootInvocationAddress, Probability>>();
        if (measurement != null) {
            measurement.children().forEach((id, child) -> childMeasurements.put(id, child.calls()));
        }
        var childCalls = new LinkedHashMap<ResourceLocation, List<LootInvocationRef>>();
        if (descriptor != null) {
            for (var child : descriptor.children()) childCalls.put(child.tableId(), child.calls());
        }
        List<ChildTableProbability> childProbabilities = definition == null
                ? new ArrayList<>(summary.childTables().stream().map(ChildTableProbability::pending).toList())
                : new ArrayList<>(definition.childTableProbabilities());
        for (var child : childCalls.keySet()) {
            if (childProbabilities.stream().noneMatch(value -> value.tableId().equals(child))) {
                childProbabilities.add(new ChildTableProbability(child, new Probability.Unknown(UnknownReason.NOT_SIMULATED),
                        List.of(), List.of()));
            }
        }
        for (ChildTableProbability child : childProbabilities) {
            if (!catalogSummaries.containsKey(child.tableId())) continue;
            var calls = childCalls.getOrDefault(child.tableId(), List.of());
            var probabilities = childMeasurements.getOrDefault(child.tableId(), Map.of());
            List<ItemStack> preview = childPreview(child.tableId());
            childEntries.add(new ItemGridPanel.ChildTableEntry(child.tableId(),
                    ClientLootTableLanguageStore.displayName(child.tableId()), !preview.isEmpty(),
                    child.probability(), child.conditions(), preview, luckAffectedChildren.contains(child.tableId()),
                    child.adjustmentHints(), calls, probabilities, excludedChildOwner(snapshot, child)));
        }
        var required = ArchaeologyJournalClientState.completionSignatures(table);
        int parsedCount = progress == null ? 0 : (int) required.stream().filter(progress::isItemUnlocked).count();
        return new BuildGridResult(table, List.copyOf(gridItems), List.copyOf(childEntries),
                Map.copyOf(groups),
                buildIntroItems(table, progress), parsedCount, required.size(), summary.candidatesComplete());
    }

    private List<ItemSummary> subtreeItems(ResourceLocation table) {
        return subtreeItemsCache.computeIfAbsent(table, ArchaeologyJournalClientState::subtreeItems);
    }

    private List<ItemStack> childPreview(ResourceLocation table) {
        var progress = ArchaeologyJournalClientState.projectProgress(table);
        if (progress == null) return List.of();
        List<ItemStack> preview = new ArrayList<>(CHILD_PREVIEW_SIZE);
        var items = subtreeItems(table);
        for (var item : items) {
            if (progress.isItemUnlocked(item.signature())) {
                preview.add(DetailOverlayPanel.IntroItem.previewStack(item.itemId(), item.signature()));
                if (preview.size() == CHILD_PREVIEW_SIZE) return List.copyOf(preview);
            }
        }
        for (var signature : progress.historicalItems().keySet()) {
            if (items.stream().anyMatch(item -> item.signature().equals(signature))) {
                continue;
            }
            preview.add(DetailOverlayPanel.IntroItem.previewStack(signature.itemId(), signature));
            if (preview.size() == CHILD_PREVIEW_SIZE) break;
        }
        return List.copyOf(preview);
    }

    private List<DetailOverlayPanel.IntroItem> buildIntroItems(ResourceLocation table, @Nullable ProgressView progress) {
        var candidates = new LinkedHashMap<LootResultSignature, Component>();
        for (var item : subtreeItems(table)) {
            candidates.put(item.signature(), CatalogIndexData.displayName(item.itemId(), item.customName()));
        }
        if (runtimeCandidates != null && runtimeCandidates.table().equals(table)) {
            for (var item : runtimeCandidates.items()) {
                candidates.putIfAbsent(item.signature(), CatalogIndexData.displayName(item.itemId(), item.customName()));
            }
        }
        if (progress != null) {
            for (var signature : progress.collectedSimilarItems()) {
                candidates.computeIfAbsent(signature, item -> CatalogIndexData.displayName(item.itemId(), null));
            }
        }

        List<DetailOverlayPanel.IntroItem> result = new ArrayList<>(candidates.size());
        candidates.forEach((signature, name) -> {
            var itemId = signature.itemId();
            if (progress == null || !progress.isItemUnlockedExact(signature)) {
                return;
            }
            int count = progress.getItemCountExact(signature);
            boolean highlighted = !currentSearch.searchesItems() || currentSearch.matchesItem(itemId, searchName(signature, name));
            result.add(new DetailOverlayPanel.IntroItem(itemId, name, signature, true, count, highlighted));
        });
        if (progress != null) {
            progress.historicalItems().forEach((signature, count) -> {
                if (candidates.containsKey(signature)) {
                    return;
                }
                ResourceLocation itemId = signature.itemId();
                Component name = BuiltInRegistries.ITEM.containsKey(itemId) ? CatalogIndexData.displayName(itemId, null)
                        : Component.literal(itemId.toString());
                Component history = signature.isDisplayReference()
                        ? Component.translatable("screen.unsuspiciousblock.archaeology_journal.variant_history", name, signature.variantLabel())
                        : Component.translatable("screen.unsuspiciousblock.archaeology_journal.item_history", name);
                boolean highlighted = currentSearch.matchesItem(itemId, searchName(signature, name));
                result.add(new DetailOverlayPanel.IntroItem(itemId, history, signature, true, count, highlighted));
            });
        }
        return List.copyOf(result);
    }

    private static @Nullable String excludedChildOwner(@Nullable ScenarioTableSnapshot snapshot, ChildTableProbability child) {
        if (snapshot == null || !(child.probability().primaryReading() instanceof Probability.Excluded)) return null;
        String id = child.tableId().toString();
        for (var branch : snapshot.descriptor().branches()) {
            if (branch.kind().equals("table") && branch.target().equals(id)
                    && snapshot.choice().disabledMods().contains(branch.sourceKey())) {
                return branch.sourceKey();
            }
        }
        return null;
    }

    // 测量投影已过滤停用路径，开关归属从当前调用的静态路径读取。
    private static Map<LootResultSignature, String> excludedOwners(@Nullable ScenarioTableSnapshot snapshot) {
        if (snapshot == null || snapshot.choice().disabledMods().isEmpty()) {
            return Map.of();
        }
        var disabled = snapshot.choice().disabledMods();
        Map<LootResultSignature, String> owners = new HashMap<>();
        for (var candidate : snapshot.structure().items()) {
            for (var path : candidate.acquisitionPaths()) {
                if (!path.active(disabled)) {
                    owners.putIfAbsent(candidate.signature(), path.modifierSource());
                    break;
                }
            }
        }
        return owners;
    }

    private static boolean discovered(@Nullable ProgressView progress, LootResultSignature signature) {
        if (progress == null) {
            return false;
        }
        return signature.similarInjectionSource() == null
                ? progress.isItemUnlocked(signature) : progress.isItemUnlockedExact(signature);
    }

    private static Placement placement(ItemDefinition item, Map<String, Probability> sources) {
        String similar = item.signature().similarInjectionSource();
        if (similar != null && sources.containsKey(similar)) {
            return new Placement(false, List.of(GroupKey.source(similar)));
        }

        boolean direct = item.acquisitionPaths().isEmpty();
        var groups = new LinkedHashSet<GroupKey>();
        for (var path : item.acquisitionPaths()) {
            if (path.sourceChildTable() != null) {
                continue;
            }
            if (path.inlineSource() != null && sources.containsKey(path.inlineSource())) {
                groups.add(GroupKey.source(path.inlineSource()));
            } else if (path.sourceItemTag() != null) {
                groups.add(GroupKey.tag(path.sourceItemTag()));
            } else {
                direct = true;
            }
        }
        return new Placement(direct, List.copyOf(groups));
    }

    private ItemGridPanel.GridItem buildDirectGridItem(ItemDefinition item,
            ProgressView progress, @Nullable Probability identityProbability, Placement placement, @Nullable String excludedOwner) {
        if (item.signature().similarInjectionSource() != null) {
            return buildSimilarGridItem(item.signature(), item.probability(), item.acquisitionPaths(),
                    progress, placement, excludedOwner);
        }
        boolean highlighted = currentSearch.searchesItems() && currentSearch.matchesItem(item.id(), searchName(item.signature(), item.displayName()));
        int count = progress.getItemCount(item.signature());
        return new ItemGridPanel.GridItem(item.id(), item.displayName(), item.tooltipHint(),
                item.probability(), identityProbability, placement, count, item.signature(), Focus.of(highlighted),
                item.acquisitionPaths(), item.injected(),
                DeclaredChance.fromPaths(item.acquisitionPaths()), item.adjustmentHints(), item.removal(), excludedOwner);
    }

    private ItemGridPanel.GridItem buildPendingGridItem(ItemSummary item, ProgressView progress, Placement placement) {
        var name = CatalogIndexData.displayName(item.itemId(), item.customName());
        var probability = Probability.unknown(UnknownReason.NOT_SIMULATED);
        if (item.signature().similarInjectionSource() != null) {
            return buildSimilarGridItem(item.signature(), probability, List.of(), progress, placement, null);
        }
        boolean highlighted = currentSearch.searchesItems() && currentSearch.matchesItem(item.itemId(), searchName(item.signature(), name));
        int count = progress.getItemCount(item.signature());
        return new ItemGridPanel.GridItem(item.itemId(), name, null, probability, null,
                placement, count, item.signature(), Focus.of(highlighted), List.of(), item.origins().contains(LootOriginKind.MOD_INTEGRATION),
                List.of(), List.of(), null, null);
    }

    private ItemGridPanel.GridItem buildSimilarGridItem(LootResultSignature signature, Probability probability,
                                                        List<LootAcquisitionPath> acquisitionPaths,
                                                        ProgressView progress, Placement placement, @Nullable String excludedOwner) {
        var itemId = signature.itemId();
        var name = BuiltInRegistries.ITEM.get(itemId).getDescription();
        int count = progress.getItemCountExact(signature);
        boolean highlighted = currentSearch.searchesItems() && currentSearch.matchesItem(itemId, name.getString());
        var evidence = probability instanceof Probability.Unknown || probability instanceof Probability.Excluded
                ? Probability.Witness.INSTANCE : probability;
        return new ItemGridPanel.GridItem(itemId, name, null, evidence, null,
                placement, count, signature, Focus.of(highlighted), acquisitionPaths, true,
                List.of(), List.of(), null, excludedOwner);
    }

    private int resolveSelectedIndex(@Nullable ResourceLocation selectedId, List<ResourceLocation> selectedPath) {
        if (this.tableViews.isEmpty()) return -1;
        int current = findTableIndex(selectedId, selectedPath);
        if (current >= 0) return current;
        if (this.selectedCategory != null && this.currentSearch.isEmpty()) {
            int categoryRemembered = findTableIndex(
                    JournalUiPreferencesStore.getCategorySelection(this.selectedCategory), List.of());
            if (categoryRemembered >= 0) return categoryRemembered;
        }
        for (int index = 0; index < this.tableViews.size(); index++) {
            if (this.tableViews.get(index).unlocked()) return index;
        }
        return -1;
    }

    private int findTableIndex(@Nullable ResourceLocation id, List<ResourceLocation> parentPath) {
        if (id == null) return -1;
        for (int index = 0; index < this.tableViews.size(); index++) {
            if (this.tableViews.get(index).id().equals(id)
                    && this.rowMetadata.get(index).parentPath().equals(parentPath)) return index;
        }
        return findNavigationRow(id);
    }

    private record RowMeta(int depth, boolean child, boolean hasChildren, boolean expanded,
                           List<ResourceLocation> parentPath, List<ResourceLocation> categoryIds) {
    }

    private record GridCacheKey(ResourceLocation table, @Nullable ProgressView progress,
                                List<ArchaeologyJournalState.TableProgress> childProgress,
                                long nameRevision, Language language, String search, JournalSearchQuery.Mode mode, long callRevision) {
    }

    /** 右页共享已提交的表级展示，分页和控件可据此同步刷新。 */
    public record BuildGridResult(ResourceLocation tableId, List<ItemGridPanel.Discovery> gridItems,
                                  List<ItemGridPanel.ChildTableEntry> childTables,
                                  Map<String, Probability> sourceGroups,
                                  List<DetailOverlayPanel.IntroItem> introItems,
                                  int parsedCount, int totalCount, boolean candidatesComplete) {
    }
}
