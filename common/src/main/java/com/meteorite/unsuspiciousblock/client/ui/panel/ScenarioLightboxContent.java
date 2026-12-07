package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.render.UiPixelShapes;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.TooltipData;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioBranchCondition.IndexedCondition;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioBranchCondition.Uncertainty;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalTooltipBuilder;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModSummary;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.Row;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.ScenarioAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator.BranchStatus;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 宽屏交互式场景条件工作台灯箱。
 *
 * <p>左栏聚合装备参数、计算地点、原表条件与模组联动开关并保留实时点击修改；
 * 右主区以顶部状态筛选胶囊 + 自适应 2~3 列瀑布流分支卡片墙铺满宽屏视口，
 * 卡片内直接展示去包装后的条件与候选掉落物插槽，并支持无缝切入物品详情灯箱。</p>
 */
final class ScenarioLightboxContent extends LightboxBoardContent {
    private static final UiTextScheme TEXT_COLORS = UnsuspiciousUiTheme.PARCHMENT.textScheme();
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int PAD = 7;
    private static final int COLUMN_GAP = 9;
    private static final int CARD_GAP = 7;
    private static final int CARD_PAD = 7;
    private static final int STRIPE_W = 2;
    private static final int CHILD_INDENT = 10;
    private static final int SLOT_SIZE = 20;
    private static final int SLOT_GAP = 4;
    private static final int CONTROL_HEIGHT = 16;
    private static final int STEP_BUTTON_WIDTH = 16;
    private static final int CONTROL_GAP = 3;
    private static final int CARD_TITLE_INSET = 13;
    private static final int MIN_CARD_TITLE_WIDTH = 24;
    private static final int STATUS_BADGE_PAD = 4;
    private static final float LUCK_STEP = 1.0f;
    private static final float FINE_LUCK_STEP = 0.5f;
    private static final int SEARCH_MAX_LENGTH = 120;
    private static final int SEARCH_MIN_WIDTH = 86;
    private static final int SEARCH_MAX_WIDTH = 148;
    private static final int MIN_CONDITION_WIDTH = 44;
    private static final String SEARCH_FIELD_ID = "branch_search";
    private static final String SEARCH_CLEAR_ID = "branch_search_clear";

    private static final int STRIPE_AVAILABLE = 0xFF4F8E42;
    private static final int STRIPE_TRIGGERABLE = 0xFFD0982E;
    private static final int STRIPE_BLOCKED = 0xFFB8523B;
    private static final int STRIPE_UNCERTAIN = 0xFF8C7A68;
    private static final int STRIPE_EXCLUDED = 0xFF9C9082;

    private enum FilterBucket {
        ALL, AVAILABLE, BLOCKED, UNCERTAIN, EXCLUDED
    }

    private enum BranchKind {
        BLOCKED("branch.unmet", UiAtlas.STATUS_BLOCKED, TooltipBuilder.NEGATIVE, STRIPE_BLOCKED),
        EXCLUDED("scope.excluded_card", UiAtlas.icon(UiAtlas.Icon.HIDE_LOCKED), TooltipBuilder.HINT, STRIPE_EXCLUDED),
        UNCERTAIN("branch.uncertain", UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW), TooltipBuilder.LABEL, STRIPE_UNCERTAIN),
        TRIGGERABLE("branch.triggerable", UiAtlas.CHANCE_DICE, TooltipBuilder.TITLE, STRIPE_TRIGGERABLE),
        AVAILABLE("branch.met", UiAtlas.icon(UiAtlas.Icon.ENABLED), TooltipBuilder.POSITIVE, STRIPE_AVAILABLE);

        private final String labelKey;
        private final UiIcon icon;
        private final ChatFormatting tooltipStyle;
        private final int stripeColor;

        BranchKind(String labelKey, UiIcon icon, ChatFormatting tooltipStyle, int stripeColor) {
            this.labelKey = labelKey;
            this.icon = icon;
            this.tooltipStyle = tooltipStyle;
            this.stripeColor = stripeColor;
        }

        private static BranchKind from(BranchStatus status, boolean uncertainSource) {
            if (!status.allDeterministicSatisfied()) return BLOCKED;
            if (status.hasUnresolvedCondition() || uncertainSource) return UNCERTAIN;
            return status.hasRandomCondition() ? TRIGGERABLE : AVAILABLE;
        }

        private FilterBucket bucket() {
            return switch (this) {
                case AVAILABLE, TRIGGERABLE -> FilterBucket.AVAILABLE;
                case BLOCKED -> FilterBucket.BLOCKED;
                case UNCERTAIN -> FilterBucket.UNCERTAIN;
                case EXCLUDED -> FilterBucket.EXCLUDED;
            };
        }
    }

    private record Group(List<LootConditionInfo> conditions, List<LootConditionInfo> extras, LuckGate luck,
                         boolean uncertain, String source) {
    }

    private record GroupKey(List<String> conditionKeys, List<String> extraKeys, LuckGate luck,
                            boolean uncertain, String source) {
    }

    private record GroupEntry(Group group, List<ScenarioBranch> branches) {
    }

    private record EvaluatedGroup(int ordinal, Group group, List<ScenarioBranch> branches,
                                  BranchKind kind) {
    }

    private record MiniButton(String id, UiRect rect, @Nullable UiIcon icon, Component label,
                              boolean primary, boolean enabled, boolean selected, int textColor,
                              int selectedBorderColor, @Nullable UiNineSlice pillOverride) {
    }

    private record SidebarSection(UiRect rect, Component title) {
    }

    private record SidebarRow(String id, UiRect rect, @Nullable UiIcon icon, int guideX,
                              boolean hasGuide, boolean lastChild,
                              List<FormattedCharSequence> lines, int color, boolean interactive) {
    }

    private record CardLine(String id, UiRect rect, UiIcon icon, int guideX,
                            boolean hasGuide, boolean lastChild,
                            List<FormattedCharSequence> lines, int color, boolean interactive,
                            @Nullable MiniButton listToggle, List<TagChip> tags) {
    }

    private record TagChip(UiRect rect, String text) {
    }

    private record StatusBadge(UiRect rect, UiIcon icon, List<FormattedCharSequence> lines) {
    }

    private record BranchControls(SimulationOptions options, SimulationInput input, Selection world, boolean editable) {
    }

    private record CandidateSlot(String id, UiRect rect, @Nullable ItemStack itemStack,
                                 @Nullable UiIcon fallbackIcon, boolean visible) {
    }

    private record BranchCard(UiRect rect, int stripeColor, @Nullable UiIcon headIcon,
                              @Nullable List<FormattedCharSequence> headLines, @Nullable MiniButton headAction,
                              @Nullable StatusBadge headBadge,
                              int headDividerY, int slotDividerY,
                              List<CardLine> lines, List<CandidateSlot> slots) {
    }

    private final ResourceLocation tableId;
    private final JournalOverlays overlays;
    private final BiConsumer<String, String> locateTarget;
    private final Runnable viewDrops;
    private final Function<String, @Nullable TooltipData> itemLookup;
    private final Consumer<TooltipData> inspectItem;
    private final Consumer<SimulationAssistTarget> recommendTarget;

    private FilterBucket activeFilter = FilterBucket.ALL;
    private @Nullable String activeSource;
    private @Nullable UiTextInput search;
    private boolean searchFocused;
    private @Nullable UiRect searchRect;
    private @Nullable MiniButton clearSearchButton;
    private String searchText = "";
    private boolean filterChanged;
    private final Set<String> expandedLists = new HashSet<>();
    private @Nullable ScenarioTableSnapshot cachedSnapshot;
    private @Nullable Language cachedLanguage;
    private @Nullable Font cachedFont;
    private boolean cachedAdvanced;
    private boolean cachedAssistPending;
    private int cachedViewportWidth = -1;

    private UiRect sidebarRect = new UiRect(0, 0, 0, 0);
    private @Nullable UiRect toolSlotRect;
    private ItemStack toolPreviewStack = ItemStack.EMPTY;
    private final List<MiniButton> sidebarButtons = new ArrayList<>();
    private final List<SidebarSection> sidebarSections = new ArrayList<>();
    private final List<SidebarRow> sidebarRows = new ArrayList<>();
    private final List<MiniButton> filterPills = new ArrayList<>();
    private final List<BranchCard> branchCards = new ArrayList<>();
    private @Nullable UiRect emptyBannerRect;
    private @Nullable Component emptyBannerMessage;

    ScenarioLightboxContent(ResourceLocation tableId,
                            JournalOverlays overlays,
                            BiConsumer<String, String> locateTarget,
                            Runnable viewDrops,
                            Function<String, @Nullable TooltipData> itemLookup,
                            Consumer<TooltipData> inspectItem,
                            Consumer<SimulationAssistTarget> recommendTarget) {
        super(ScenarioSession.text("conditions.heading"));
        this.tableId = Objects.requireNonNull(tableId);
        this.overlays = Objects.requireNonNull(overlays);
        this.locateTarget = Objects.requireNonNull(locateTarget);
        this.viewDrops = Objects.requireNonNull(viewDrops);
        this.itemLookup = Objects.requireNonNull(itemLookup);
        this.inspectItem = Objects.requireNonNull(inspectItem);
        this.recommendTarget = Objects.requireNonNull(recommendTarget);
    }

    @Override
    protected boolean needsRebuild(Font font, UiRect viewport) {
        ScenarioSession session = JournalClientConnection.scenario();
        ScenarioTableSnapshot snapshot = session.snapshot(tableId);
        Language lang = Language.getInstance();
        boolean adv = Minecraft.getInstance().options.advancedItemTooltips;
        boolean assist = session.assistPending();
        return cachedFont != font
                || cachedViewportWidth != viewport.width()
                || cachedLanguage != lang
                || cachedAdvanced != adv
                || cachedAssistPending != assist
                || cachedSnapshot != snapshot;
    }

    @Override
    protected void rebuildBoard(Font font, UiRect viewport) {
        ScenarioSession session = JournalClientConnection.scenario();
        cachedSnapshot = session.snapshot(tableId);
        if (cachedFont != font) {
            createSearchField(font);
        }
        cachedFont = font;
        cachedViewportWidth = viewport.width();
        cachedLanguage = Language.getInstance();
        cachedAdvanced = Minecraft.getInstance().options.advancedItemTooltips;
        cachedAssistPending = session.assistPending();

        sidebarButtons.clear();
        sidebarSections.clear();
        sidebarRows.clear();
        filterPills.clear();
        branchCards.clear();
        searchRect = null;
        clearSearchButton = null;
        toolSlotRect = null;
        toolPreviewStack = ItemStack.EMPTY;
        emptyBannerRect = null;
        emptyBannerMessage = null;

        int boardW = Math.max(360, viewport.width() - PAD * 2);
        SimulationOptions options = cachedSnapshot == null ? null : cachedSnapshot.descriptor().options();
        if (cachedSnapshot == null || options == null) {
            emptyBannerRect = new UiRect(PAD, PAD, boardW, 60);
            emptyBannerMessage = ScenarioSession.text("unavailable");
            finishLayout(boardW + PAD * 2, 80);
            return;
        }

        int leftW = Math.clamp((int) Math.round(boardW * 0.33), 160, 198);
        int rightX = PAD + leftW + COLUMN_GAP;
        int rightW = Math.max(180, boardW - leftW - COLUMN_GAP);

        int leftBottom = buildSidebar(font, cachedSnapshot, options, leftW);
        sidebarRect = new UiRect(PAD, PAD, leftW, Math.max(80, leftBottom - PAD));

        int rightBottom = buildBranchArea(font, cachedSnapshot, options, rightX, rightW);
        finishLayout(PAD + boardW + PAD, Math.max(leftBottom, rightBottom) + PAD);
        if (filterChanged) {
            clampVerticalScroll();
            filterChanged = false;
        }
    }

    private void createSearchField(Font font) {
        UiTextInput next = new UiTextInput(() -> UnsuspiciousUiTheme.PARCHMENT, font, lightboxText("search_placeholder"));
        next.setMaxLength(SEARCH_MAX_LENGTH);
        next.setValue(searchText);
        next.setOnValueChanged(() -> {
            String value = next.value();
            if (!searchText.equals(value)) {
                searchText = value;
                filtersChanged();
            }
        });
        next.focusChanged(searchFocused);
        search = next;
    }

    private void setSearchFocused(boolean focused) {
        if (searchFocused == focused) {
            return;
        }
        searchFocused = focused;
        if (search != null) {
            search.focusChanged(focused);
        }
    }

    private void clearSearchText() {
        if (search != null) {
            search.setValue("");
        }
        if (!searchText.isEmpty()) {
            searchText = "";
            filtersChanged();
        }
    }

    private void filtersChanged() {
        filterChanged = true;
        invalidateBoard();
    }

    @Override
    protected void onPrimaryPress(@Nullable String hotspotId) {
        if (!SEARCH_FIELD_ID.equals(hotspotId) && !SEARCH_CLEAR_ID.equals(hotspotId)) {
            setSearchFocused(false);
        }
    }

    @Override
    protected boolean handleCharTyped(char value, int modifiers) {
        return searchRect != null && search != null && searchFocused && search.charTyped(value, modifiers);
    }

    @Override
    protected boolean handleKeyPressed(int key, int scan, int modifiers) {
        if (searchRect == null || search == null || !searchFocused) {
            return false;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            setSearchFocused(false);
        } else {
            search.keyPressed(key, scan, modifiers);
        }
        return true;
    }

    @Override
    protected boolean handleEscape() {
        if (!searchFocused && searchText.isEmpty()) {
            return false;
        }
        setSearchFocused(false);
        clearSearchText();
        return true;
    }

    private int buildSidebar(Font font, ScenarioTableSnapshot snapshot, SimulationOptions options, int width) {
        ScenarioSession session = JournalClientConnection.scenario();
        var choice = snapshot.choice();
        ScenarioParams params = choice.params();
        Set<String> disabled = Set.copyOf(choice.disabledMods());
        int innerX = PAD + CARD_PAD;
        int innerW = width - CARD_PAD * 2;
        int curY = PAD + CARD_PAD;

        UiAction openParams = () -> overlays.push(new ScenarioParamsOverlay(
                overlays, tableId, choice.conditions(), options, params));

        // 1. 装备摘要行（工具槽 + 幸运 + 附魔）
        toolPreviewStack = new ItemStack(BuiltInRegistries.ITEM.get(params.toolId()));
        boolean showTool = options.toolSelectionAllowed() || !toolPreviewStack.isEmpty();
        boolean showEnch = !options.enchantments().isEmpty() || !params.toolEnchantments().isEmpty();
        int readoutX = innerX;
        if (showTool) {
            toolSlotRect = new UiRect(innerX, curY, 18, 18);
            Component toolName = resolveToolName(options, params.toolId());
            registerHotspot("sb_tool", toolSlotRect, UiRichTooltipSpec.of(List.of(
                    toolName.copy().withStyle(TooltipBuilder.BODY),
                    ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT))), openParams);
            readoutX = innerX + 21;
        }
        int readoutW = innerX + innerW - readoutX;
        int stepSpace = STEP_BUTTON_WIDTH + CONTROL_GAP;
        int luckW = readoutW - 2 * stepSpace;
        UiRect luckRect = new UiRect(readoutX + stepSpace, curY + 1, luckW, CONTROL_HEIGHT);
        Component luckText = ScenarioSession.text("params.luck_short", ProbabilityFormat.formatLuck(params.luck()));
        sidebarButtons.add(new MiniButton("sb_luck", luckRect, UiAtlas.LUCK_ICON,
                Component.literal(TextScroll.trimToWidth(font, luckText.getString(), luckW - 18, TextScroll.DEFAULT_ELLIPSIS)),
                false, true, false, TEXT_COLORS.body(), JournalPalette.BORDER_WARM, ScenarioAtlas.CARD));
        registerHotspot("sb_luck", luckRect, UiRichTooltipSpec.of(List.of(
                ScenarioSession.text("params.luck_description").copy().withStyle(TooltipBuilder.LABEL),
                ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT))), openParams);
        addLuckStep(readoutX, curY + 1, params.luck() > LuckGrid.MIN_LUCK,
                UiAtlas.Icon.MINUS, "luck_step_down", -1);
        addLuckStep(luckRect.right() + CONTROL_GAP, curY + 1, params.luck() < LuckGrid.MAX_LUCK,
                UiAtlas.Icon.PLUS, "luck_step_up", 1);
        curY += 22;

        if (showEnch) {
            UiRect enchRect = new UiRect(innerX, curY, innerW, CONTROL_HEIGHT);
            Component enchText = ScenarioSession.text("params.enchantments_short", params.toolEnchantments().size());
            sidebarButtons.add(new MiniButton("sb_ench", enchRect, null,
                    Component.literal(TextScroll.trimToWidth(font, enchText.getString(), innerW - 8, TextScroll.DEFAULT_ELLIPSIS)),
                    false, true, false, TEXT_COLORS.body(), JournalPalette.BORDER_WARM, ScenarioAtlas.CARD));
            List<Component> enchTip = new ArrayList<>();
            params.toolEnchantments().forEach((id, level) -> enchTip.add(ScenarioSession.text(
                    "params.enchant_level", ScenarioParamsOverlay.enchantmentName(id), level)
                    .copy().withStyle(TooltipBuilder.ACCENT)));
            enchTip.add(ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT));
            registerHotspot("sb_ench", enchRect, UiRichTooltipSpec.of(enchTip), openParams);
            curY += CONTROL_HEIGHT + CONTROL_GAP;
        }

        // 2. 快捷操作条（同步自身 / 参数 / 复位；空间紧凑时切换短词，杜绝省略号截断）
        boolean hasCustom = ScenarioControlsView.hasCustomSelection(options, choice.input());
        int btnW = (innerW - 6) / 3;
        UiRect probeRect = new UiRect(innerX, curY, btnW, 16);
        boolean probeEnabled = !session.assistPending();
        sidebarButtons.add(new MiniButton("sb_probe", probeRect, UiAtlas.SYNC_PLAYER,
                fitCompactLabel(font, ScenarioSession.text("probe.short"), ScenarioSession.text("probe.compact"), btnW - 18),
                false, probeEnabled, false,
                probeEnabled ? TEXT_COLORS.body() : TEXT_COLORS.hint(),
                JournalPalette.BORDER_WARM, null));
        registerHotspot("sb_probe", probeRect, UiRichTooltipSpec.of(List.of(
                ScenarioSession.text("probe.button").copy().withStyle(TooltipBuilder.TITLE),
                ScenarioSession.text("probe.hint").copy().withStyle(TooltipBuilder.LABEL))),
                probeEnabled ? () -> session.requestPlayerProbe(tableId) : null);

        UiRect paramsRect = new UiRect(innerX + btnW + 3, curY, btnW, 16);
        sidebarButtons.add(new MiniButton("sb_params", paramsRect, UiAtlas.icon(UiAtlas.Icon.PARAMS),
                fitCompactLabel(font, ScenarioSession.text("params.title"), ScenarioSession.text("params.compact"), btnW - 18),
                false, true, false, TEXT_COLORS.body(), JournalPalette.BORDER_WARM, null));
        registerHotspot("sb_params", paramsRect, UiRichTooltipSpec.of(List.of(
                ScenarioSession.text("params.title").copy().withStyle(TooltipBuilder.TITLE),
                ScenarioSession.text("params.tooltip_open").copy().withStyle(TooltipBuilder.LABEL))), openParams);

        UiRect resetRect = new UiRect(innerX + (btnW + 3) * 2, curY, innerW - (btnW + 3) * 2, 16);
        Component resetPreferred = ScenarioSession.text("scope.reset_default");
        Component resetCompact = ScenarioSession.text("scope.reset_compact");
        sidebarButtons.add(new MiniButton("sb_reset", resetRect, UiAtlas.icon(UiAtlas.Icon.RESET),
                fitCompactLabel(font, resetPreferred, resetCompact, resetRect.width() - 18),
                false, hasCustom, false,
                hasCustom ? TEXT_COLORS.body() : TEXT_COLORS.hint(),
                JournalPalette.BORDER_WARM, null));
        registerHotspot("sb_reset", resetRect, UiRichTooltipSpec.of(List.of(
                ScenarioSession.text("scope.reset_default_hint")
                        .copy().withStyle(TooltipBuilder.LABEL))),
                hasCustom ? () -> session.resetControls(tableId) : null);
        curY += 20;

        // 3. 主计算 / 查看掉落按钮
        ScenarioSession.Status status = snapshot.status();
        boolean cached = status == ScenarioSession.Status.CACHED;
        boolean canCalc = status.canCalculate();
        String calcKey = cached ? "view_drops_ready" : canCalc ? "calculate" : "results.status." + status.key();
        UiRect calcRect = new UiRect(innerX, curY, innerW, 17);
        sidebarButtons.add(new MiniButton("sb_calc", calcRect, UiAtlas.statusBadge(status),
                ScenarioSession.text(calcKey), true, cached || canCalc, false,
                cached || canCalc ? TEXT_COLORS.title() : TEXT_COLORS.hint(),
                STRIPE_AVAILABLE, null));
        List<Component> calcTip = new ArrayList<>();
        if (snapshot.calculation() instanceof ScenarioSession.Failed(var reason)) {
            calcTip.add(ScenarioSession.text("failure." + reason).copy().withStyle(TooltipBuilder.NEGATIVE));
        } else {
            calcTip.add(ScenarioSession.text(cached ? "cached_hint" : status.key()).copy().withStyle(TooltipBuilder.LABEL));
        }
        if (canCalc) calcTip.add(ScenarioSession.text("calculate_action").copy().withStyle(TooltipBuilder.HINT));
        UiAction calcAction = cached
                ? () -> {
                    overlays.close();
                    viewDrops.run();
                }
                : canCalc ? () -> session.request(tableId, true) : null;
        registerHotspot("sb_calc", calcRect, UiRichTooltipSpec.of(calcTip), calcAction);
        curY += 23;

        // 4. 计算地点单选区
        if (ScenarioControlsView.hasEnvironmentSelector(options)) {
            curY = addSidebarSection(font, innerX, curY, innerW, ScenarioSession.text("environment.heading"));
            Component naturalPlace = ScenarioLabel.naturalLocationLabel(options, true);
            for (Environment env : ScenarioControlsView.environmentOrder()) {
                boolean selected = choice.environment() == env;
                int color = selected ? JournalTextColors.COMPLETED : TEXT_COLORS.body();
                MutableComponent label = ScenarioControlsView.environmentLabel(env);
                if (env == Environment.NATURAL && naturalPlace != null) {
                    appendDotSuffix(label, naturalPlace,
                            selected ? TEXT_COLORS.body() : TEXT_COLORS.label());
                }
                UiIcon icon = selected ? UiAtlas.RADIO_SELECTED : UiAtlas.RADIO_UNSELECTED;
                UiAction action = selected ? null : () -> session.selectEnvironment(tableId, env);
                curY = addSidebarRow(font, "sb_env_" + env.name(), innerX, curY, innerW,
                        icon, label, color,
                        UiRichTooltipSpec.of(ScenarioControlsView.environmentTooltip(options, env)), action);
            }
            curY += 4;
        }

        SimulationInput input = choice.input();
        for (var group : ScenarioControlsView.groups(options)) {
            curY = addSidebarSection(font, innerX, curY, innerW, ScenarioLabel.groupTitle(group));
            for (var option : ScenarioControlsView.groupChoices(group)) {
                boolean selected = ScenarioControlsView.selected(group, option, input);
                UiIcon icon = selected ? UiAtlas.RADIO_SELECTED : UiAtlas.RADIO_UNSELECTED;
                int color = selected ? JournalTextColors.COMPLETED : TEXT_COLORS.body();
                UiAction action = selected ? null : () -> session.selectGroup(tableId, group.id(), option.id());
                curY = addSidebarRow(font, "sb_group_" + option.id(), innerX, curY, innerW, icon,
                        ScenarioLabel.groupOptionLabel(group, option), color,
                        UiRichTooltipSpec.of(ScenarioControlsView.groupTooltip(group, option)), action);
            }
        }

        // 5. 原表条件区
        Selection world = options.worldSelection(input);
        List<Row> allRows = ScenarioControlsView.rows(options);
        List<Row> baseRows = allRows.stream()
                .filter(row -> row.base() && row.condition() != null)
                .toList();
        if (!baseRows.isEmpty()) {
            curY = addSidebarSection(font, innerX, curY, innerW, ScenarioSession.text("scope.table"));
            for (Row row : baseRows) {
                curY = addSidebarConditionRow(font, row, options, input, world, innerX, curY, innerW, 0, 0, false, false);
            }
            curY += 4;
        }

        // 6. 模组联动与归属条件区
        Map<String, Component> controlMods = options.controls().mods();
        Set<ResourceLocation> excludedBaseline = ScenarioControlsView.collectBaselineExcludedRules(snapshot.measurement());
        Map<String, ModSummary> modSummaries = ScenarioControlsView.summarizeModifiers(
                (snapshot.measurement() == null ? snapshot.structure() : snapshot.measurement()).modifierNotices(),
                excludedBaseline, controlMods);
        List<ModSummary> noticeOnly = modSummaries.values().stream()
                .filter(summary -> !controlMods.containsKey(summary.modId()))
                .toList();
        if (!controlMods.isEmpty() || !noticeOnly.isEmpty()) {
            curY = addSidebarSection(font, innerX, curY, innerW, ScenarioSession.text("scope.heading"));
            Map<String, List<Row>> byMod = new LinkedHashMap<>();
            for (Row row : allRows) {
                if (!row.base() && row.condition() != null) {
                    byMod.computeIfAbsent(row.source(), ignored -> new ArrayList<>()).add(row);
                }
            }
            for (var entry : controlMods.entrySet()) {
                String modId = entry.getKey();
                Component modName = entry.getValue();
                ModSummary summary = modSummaries.get(modId);
                boolean active = !disabled.contains(modId);
                boolean conflict = options.modConflict(modId, choice.conditions(), disabled, choice.environment());
                UiIcon icon = conflict ? UiAtlas.icon(UiAtlas.Icon.DISABLED)
                        : active ? UiAtlas.TOGGLE_ON : UiAtlas.TOGGLE_OFF;
                int color = conflict || !active ? TEXT_COLORS.hint() : TEXT_COLORS.title();
                MutableComponent label = modName.copy();
                if (conflict) {
                    appendDotSuffix(label, ScenarioSession.text("scope.location_conflict_short"),
                            TEXT_COLORS.hint());
                } else if (!active) {
                    appendDotSuffix(label, ScenarioSession.text("scope.state_excluded"),
                            TEXT_COLORS.hint());
                } else if (summary != null && summary.hasExcludedBaseline()) {
                    appendDotSuffix(label, ScenarioSession.text("modifiers.dynamic_tag"),
                            JournalTextColors.PROB_PROBABILISTIC);
                }
                List<Component> tip = ScenarioControlsView.modToggleTooltip(modName, active, conflict, summary, cachedAdvanced);
                UiAction action = conflict ? null : () -> session.toggleMod(tableId, modId);
                curY = addSidebarRow(font, "sb_mod_" + modId, innerX, curY, innerW,
                        icon, label, color, UiRichTooltipSpec.of(tip), action);
                if (active) {
                    List<Row> modConds = byMod.getOrDefault(modId, List.of());
                    int guideX = innerX + 6;
                    for (int i = 0; i < modConds.size(); i++) {
                        curY = addSidebarConditionRow(font, modConds.get(i), options, input, world, innerX, curY, innerW, CHILD_INDENT,
                                guideX, true, i == modConds.size() - 1);
                    }
                    if (!modConds.isEmpty()) {
                        curY += 3;
                    }
                }
            }
            for (ModSummary summary : noticeOnly) {
                MutableComponent label = summary.displayName().copy();
                appendDotSuffix(label, summary.impactText(), TEXT_COLORS.label());
                if (summary.hasExcludedBaseline()) {
                    appendDotSuffix(label, ScenarioSession.text("modifiers.dynamic_tag"), JournalTextColors.PROB_PROBABILISTIC);
                }
                List<Component> tip = ScenarioControlsView.modNoticeTooltip(summary, cachedAdvanced);
                curY = addSidebarRow(font, "sb_notice_" + summary.modId(), innerX, curY, innerW,
                        UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE), label,
                        TEXT_COLORS.body(), UiRichTooltipSpec.of(tip), null);
            }
        }

        return curY + CARD_PAD;
    }

    private void addLuckStep(int x, int y, boolean enabled, UiAtlas.Icon icon, String key, int direction) {
        UiRect rect = new UiRect(x, y, STEP_BUTTON_WIDTH, CONTROL_HEIGHT);
        sidebarButtons.add(new MiniButton(key, rect, UiAtlas.icon(icon), Component.empty(),
                false, enabled, false, TEXT_COLORS.body(), JournalPalette.BORDER_WARM, null));
        registerHotspot(key, rect, UiRichTooltipSpec.of(List.of(
                lightboxText(key).withStyle(TooltipBuilder.BODY),
                lightboxText("luck_step_shift_hint").withStyle(TooltipBuilder.HINT))),
                enabled ? () -> JournalClientConnection.scenario().adjustLuck(tableId,
                        direction * (Screen.hasShiftDown() ? FINE_LUCK_STEP : LUCK_STEP)) : null);
    }

    private int addSidebarSection(Font font, int x, int y, int width, Component title) {
        int curY = y + 2;
        UiRect rect = new UiRect(x, curY, width, font.lineHeight + 5);
        sidebarSections.add(new SidebarSection(rect, title));
        return rect.bottom() + 4;
    }

    private int addSidebarConditionRow(Font font, Row row, SimulationOptions options,
                                       SimulationInput input, Selection world, int x, int y, int width, int indent,
                                       int guideX, boolean hasGuide, boolean lastChild) {
        ConditionOption condition = row.condition();
        if (condition == null) {
            return y;
        }
        var state = row.state(options, input, world);
        UiIcon icon = row.icon(state);
        int color = row.nameColor(state);
        UiAction action = state.conflict() || !state.active() ? null
                : () -> JournalClientConnection.scenario().toggleCondition(tableId, condition.id());
        Component label = row.styledLabel(state);
        List<Component> lines = row.tooltip(state, true);
        UiAction reset = state.canReset()
                ? () -> JournalClientConnection.scenario().resetCondition(tableId, condition.id()) : null;
        return addSidebarRow(font, "sb_cond_" + condition.id(), x, y, width, indent, guideX, hasGuide, lastChild,
                icon, label, color, UiRichTooltipSpec.of(lines), action, reset);
    }

    private int addSidebarRow(Font font, String id, int x, int y, int width,
                              @Nullable UiIcon icon, Component text, int color,
                              @Nullable UiRichTooltipSpec tooltip, @Nullable UiAction action) {
        return addSidebarRow(font, id, x, y, width, 0, 0, false, false,
                icon, text, color, tooltip, action, null);
    }

    private int addSidebarRow(Font font, String id, int x, int y, int width, int indent,
                              int guideX, boolean hasGuide, boolean lastChild,
                              @Nullable UiIcon icon, Component text, int color,
                              @Nullable UiRichTooltipSpec tooltip, @Nullable UiAction action,
                              @Nullable UiAction secondaryAction) {
        int iconReserve = icon == null ? 0 : 13;
        int textW = Math.max(30, width - indent - iconReserve - 4);
        List<FormattedCharSequence> lines = font.split(text, textW);
        int rowH = Math.max(13, lines.size() * (font.lineHeight + 1) + 3);
        UiRect rect = new UiRect(x + indent, y, Math.max(20, width - indent), rowH);
        sidebarRows.add(new SidebarRow(id, rect, icon, guideX, hasGuide, lastChild,
                lines, color, action != null || secondaryAction != null));
        registerHotspot(id, rect, tooltip, action, secondaryAction);
        return y + rowH + 1;
    }

    private int buildBranchArea(Font font, ScenarioTableSnapshot snapshot, SimulationOptions options,
                                int x, int width) {
        var choice = snapshot.choice();
        Set<String> disabled = Set.copyOf(choice.disabledMods());
        var effective = options.resolve(choice.conditions(), choice.disabledMods(), choice.params(), choice.environment()).orElseThrow();
        SimulationInput input = new SimulationInput(
                effective.enabledConditions(), effective.disabledMods(), choice.params(), choice.environment());
        Selection world = options.worldSelection(input);

        Map<String, Component> sources = new LinkedHashMap<>();
        for (ScenarioBranch branch : snapshot.descriptor().branches()) {
            String source = sourceOf(branch);
            if (source == null) {
                continue;
            }
            sources.computeIfAbsent(source, key -> key.equals(ConditionOption.TABLE)
                    ? lightboxText("source_table")
                    : modName(options, key));
        }

        Map<GroupKey, GroupEntry> groupedBranches = new LinkedHashMap<>();
        for (ScenarioBranch branch : snapshot.descriptor().branches()) {
            List<LootConditionInfo> visibleConds = visibleBranchConditions(branch.conditions());
            List<LootConditionInfo> visibleExtras = visibleBranchConditions(branch.requirements());
            if (sources.size() <= 1 && !disabled.contains(branch.sourceKey())
                    && !hasScenarioThreshold(branch, visibleConds, visibleExtras)) {
                continue;
            }
            GroupKey key = new GroupKey(
                    visibleConds.stream().map(ScenarioBranchCondition::displayKey).toList(),
                    visibleExtras.stream().map(ScenarioBranchCondition::displayKey).toList(),
                    branch.luck(), branch.uncertain(), branch.sourceKey());
            groupedBranches.computeIfAbsent(key, ignored -> new GroupEntry(
                    new Group(visibleConds, visibleExtras, branch.luck(), branch.uncertain(), branch.injectionSource()),
                    new ArrayList<>())).branches().add(branch);
        }

        if (groupedBranches.isEmpty()) {
            emptyBannerRect = new UiRect(x, PAD, width, 64);
            emptyBannerMessage = ScenarioSession.text("conditions.all_unconditional");
            return PAD + 64;
        }

        if (activeSource != null && (sources.size() <= 1 || !sources.containsKey(activeSource))) {
            activeSource = null;
        }
        String query = searchText.strip().toLowerCase(Locale.ROOT);
        List<EvaluatedGroup> visible = new ArrayList<>();
        int countAvailable = 0;
        int countBlocked = 0;
        int countUncertain = 0;
        int countExcluded = 0;
        int ordinal = 0;
        for (GroupEntry entry : groupedBranches.values()) {
            Group group = entry.group();
            List<ScenarioBranch> branches = entry.branches();
            ScenarioBranch first = branches.getFirst();
            BranchStatus status = ScenarioConditionEvaluator.evaluateBranch(first, input, world);
            BranchKind kind = disabled.contains(first.sourceKey())
                    ? BranchKind.EXCLUDED : BranchKind.from(status, group.uncertain());
            String source = sourceOf(first);
            EvaluatedGroup evaluated = new EvaluatedGroup(++ordinal, group, branches, kind);
            switch (kind) {
                case AVAILABLE, TRIGGERABLE -> countAvailable++;
                case BLOCKED -> countBlocked++;
                case UNCERTAIN -> countUncertain++;
                case EXCLUDED -> countExcluded++;
            }
            if ((activeFilter == FilterBucket.ALL || kind.bucket() == activeFilter)
                    && (activeSource == null || activeSource.equals(source))
                    && (query.isEmpty() || matchesQuery(snapshot, evaluated, sources.get(source), query))) {
                visible.add(evaluated);
            }
        }

        int curY = layoutFilterBar(font, x, width, groupedBranches.size(),
                countAvailable, countBlocked, countUncertain, countExcluded);
        if (sources.size() > 1) {
            curY = layoutSourceBar(font, x, curY, width, sources);
        }
        if (visible.isEmpty()) {
            emptyBannerRect = new UiRect(x, curY, width, 56);
            emptyBannerMessage = lightboxText("search_empty");
            return curY + 56;
        }

        // 2. 自适应 2~3 列瀑布流分支卡片墙
        int columns = width >= 430 ? 3 : width >= 250 ? 2 : 1;
        int colW = (width - CARD_GAP * (columns - 1)) / columns;
        int[] colBottoms = new int[columns];
        Arrays.fill(colBottoms, curY);

        for (EvaluatedGroup evaluated : visible) {
            int col = shortestColumn(colBottoms);
            int cardX = x + col * (colW + CARD_GAP);
            int cardY = colBottoms[col];
            BranchCard card = layoutBranchCard(font, snapshot, options, input, world, evaluated, cardX, cardY, colW);
            branchCards.add(card);
            colBottoms[col] = card.rect().bottom() + CARD_GAP;
        }

        int maxBottom = curY;
        for (int bottom : colBottoms) {
            maxBottom = Math.max(maxBottom, bottom);
        }
        return maxBottom;
    }

    private static @Nullable String sourceOf(ScenarioBranch branch) {
        return "observed".equals(branch.sourceKey()) ? null : branch.sourceKey();
    }

    private static Component modName(SimulationOptions options, String source) {
        Component name = options.controls().mods().get(source);
        return name != null ? name : LootReadableFormat.modDisplayName(source);
    }

    private static boolean matchesQuery(ScenarioTableSnapshot snapshot, EvaluatedGroup evaluated,
                                         @Nullable Component source, String query) {
        for (ScenarioBranch branch : evaluated.branches()) {
            var target = snapshot.target(branch.kind(), branch.target());
            if (target.visible() && matchesText(target.name(), query)) {
                return true;
            }
        }

        Group group = evaluated.group();
        LuckGate luck = group.luck();
        return (source != null && matchesText(source, query))
                || group.conditions().stream().anyMatch(condition -> matchesCondition(condition, query))
                || group.extras().stream().anyMatch(condition -> matchesCondition(condition, query))
                || luck.minLuck().isPresent() && matchesText(ScenarioSession.text("conditions.luck_gate",
                        ProbabilityFormat.formatLuck(luck.minLuck().getAsDouble())), query)
                || luck.rangeLimited() && matchesText(ScenarioSession.text("conditions.luck_range"), query)
                || luck.bonusRollsGate().isPresent() && matchesText(ScenarioSession.text("conditions.bonus_luck",
                        ProbabilityFormat.formatLuck(luck.bonusRollsGate().getAsDouble())), query);
    }

    private static boolean matchesCondition(ConditionPresentation condition, String query) {
        return matchesText(ScenarioLabel.displayDescription(condition), query)
                || matchesText(ScenarioLabel.shortConditionLabel(condition), query)
                || condition.displayChildren().stream().anyMatch(child -> matchesCondition(child, query));
    }

    private static boolean matchesText(Component text, String query) {
        return text.getString().toLowerCase(Locale.ROOT).contains(query);
    }

    private int layoutFilterBar(Font font, int x, int width, int total,
                                int available, int blocked, int uncertain, int excluded) {
        record PillSpec(FilterBucket bucket, @Nullable UiIcon icon, Component text, int color,
                        int selectedBorder, UiNineSlice slice, @Nullable Component hint) {
        }
        List<PillSpec> specs = new ArrayList<>();
        specs.add(new PillSpec(FilterBucket.ALL, null,
                lightboxText("filter_all", total),
                TEXT_COLORS.title(), JournalPalette.BORDER_WARM, ScenarioAtlas.CARD, null));
        if (available > 0 || activeFilter == FilterBucket.AVAILABLE) {
            specs.add(new PillSpec(FilterBucket.AVAILABLE, UiAtlas.icon(UiAtlas.Icon.ENABLED),
                    lightboxText("filter_available", available),
                    JournalTextColors.COMPLETED, STRIPE_AVAILABLE, UiAtlas.SECTION_PILL_AVAILABLE,
                    ScenarioSession.text("branches.available_hint")));
        }
        if (blocked > 0 || activeFilter == FilterBucket.BLOCKED) {
            specs.add(new PillSpec(FilterBucket.BLOCKED, UiAtlas.STATUS_BLOCKED,
                    lightboxText("filter_blocked", blocked),
                    JournalTextColors.SEVERE, STRIPE_BLOCKED, UiAtlas.SECTION_PILL_BLOCKED,
                    ScenarioSession.text("branches.blocked_hint")));
        }
        if (uncertain > 0 || activeFilter == FilterBucket.UNCERTAIN) {
            specs.add(new PillSpec(FilterBucket.UNCERTAIN, UiAtlas.icon(UiAtlas.Icon.HELP),
                    lightboxText("filter_uncertain", uncertain),
                    JournalTextColors.PROB_UNKNOWN, JournalPalette.BORDER_WARM, UiAtlas.STAT_PILL_SUBTLE,
                    ScenarioSession.text("branches.uncertain_hint")));
        }
        if (excluded > 0 || activeFilter == FilterBucket.EXCLUDED) {
            specs.add(new PillSpec(FilterBucket.EXCLUDED, UiAtlas.icon(UiAtlas.Icon.HIDE_LOCKED),
                    lightboxText("filter_excluded", excluded),
                    TEXT_COLORS.hint(), JournalPalette.BORDER_WARM, UiAtlas.STAT_PILL_SUBTLE,
                    ScenarioSession.text("branches.excluded_hint")));
        }

        int searchWidth = Math.clamp(width / 3, SEARCH_MIN_WIDTH, SEARCH_MAX_WIDTH);
        int fullPillWidth = specs.stream().mapToInt(spec -> 12 + (spec.icon() == null ? 0 : 13)
                + font.width(spec.text())).sum() + (specs.size() - 1) * CONTROL_GAP;
        int pillAreaWidth = width - searchWidth - CONTROL_GAP;
        if (fullPillWidth > pillAreaWidth && fullPillWidth <= width - SEARCH_MIN_WIDTH - CONTROL_GAP) {
            pillAreaWidth = fullPillWidth;
        }
        layoutSearchField(font, x + pillAreaWidth + CONTROL_GAP, width - pillAreaWidth - CONTROL_GAP);

        int curX = x;
        int curY = PAD;
        for (PillSpec spec : specs) {
            int iconW = spec.icon() == null ? 0 : 13;
            int pillW = Math.min(pillAreaWidth, 12 + iconW + font.width(spec.text()));
            if (curX > x && curX + pillW > x + pillAreaWidth) {
                curX = x;
                curY += CONTROL_HEIGHT + CONTROL_GAP;
            }
            UiRect rect = new UiRect(curX, curY, pillW, CONTROL_HEIGHT);
            boolean selected = activeFilter == spec.bucket();
            String id = "filter_" + spec.bucket().name();
            filterPills.add(new MiniButton(id, rect, spec.icon(),
                    Component.literal(TextScroll.trimToWidth(font, spec.text().getString(), pillW - 10 - iconW, TextScroll.DEFAULT_ELLIPSIS)),
                    false, true, selected, spec.color(), spec.selectedBorder(), spec.slice()));
            UiRichTooltipSpec tip = spec.hint() == null ? null
                    : UiRichTooltipSpec.of(List.of(spec.hint().copy().withStyle(TooltipBuilder.LABEL)));
            registerHotspot(id, rect, tip, () -> {
                if (activeFilter != spec.bucket()) {
                    activeFilter = spec.bucket();
                    filtersChanged();
                }
            });
            curX += pillW + CONTROL_GAP;
        }
        return curY + CONTROL_HEIGHT + 5;
    }

    private void layoutSearchField(Font font, int x, int width) {
        UiTextInput field = search;
        if (field == null) {
            return;
        }
        searchRect = new UiRect(x, PAD, width, CONTROL_HEIGHT);
        boolean hasClear = !searchText.isEmpty();
        int inputX = x + 14;
        int inputRight = hasClear ? searchRect.right() - STEP_BUTTON_WIDTH - 2 : searchRect.right();
        int inputWidth = Math.max(16, inputRight - inputX);
        field.setBounds(inputX, PAD, inputWidth, CONTROL_HEIGHT);
        field.setHint(Component.literal(TextScroll.trimToWidth(font,
                lightboxText("search_placeholder").getString(), Math.max(0, inputWidth - 8), TextScroll.DEFAULT_ELLIPSIS)));
        registerHotspot(SEARCH_FIELD_ID, new UiRect(x, PAD, inputRight - x, CONTROL_HEIGHT), null,
                () -> setSearchFocused(true));
        if (hasClear) {
            UiRect clearRect = new UiRect(searchRect.right() - STEP_BUTTON_WIDTH, PAD, STEP_BUTTON_WIDTH, CONTROL_HEIGHT);
            clearSearchButton = new MiniButton(SEARCH_CLEAR_ID, clearRect, UiAtlas.icon(UiAtlas.Icon.CLOSE),
                    Component.empty(), false, true, false, TEXT_COLORS.body(), JournalPalette.BORDER_WARM, null);
            registerHotspot(SEARCH_CLEAR_ID, clearRect, UiRichTooltipSpec.of(List.of(lightboxText("search_clear"))),
                    this::clearSearchText);
        }
    }

    private int layoutSourceBar(Font font, int x, int y, int width, Map<String, Component> sources) {
        Map<String, Component> entries = new LinkedHashMap<>();
        entries.put(null, lightboxText("source_all"));
        entries.putAll(sources);

        int curX = x;
        int curY = y;
        for (var entry : entries.entrySet()) {
            String source = entry.getKey();
            Component name = entry.getValue();
            int chipWidth = Math.min(width, font.width(name) + 10);
            if (curX > x && curX + chipWidth > x + width) {
                curX = x;
                curY += CONTROL_HEIGHT + CONTROL_GAP;
            }
            String id = "source_" + (source == null ? "all_sources" : "key/" + source);
            UiRect rect = new UiRect(curX, curY, chipWidth, CONTROL_HEIGHT);
            filterPills.add(new MiniButton(id, rect, null,
                    Component.literal(TextScroll.trimToWidth(font, name.getString(), chipWidth - 8, TextScroll.DEFAULT_ELLIPSIS)),
                    false, true, Objects.equals(activeSource, source), TEXT_COLORS.body(),
                    JournalPalette.BORDER_WARM, UiAtlas.STAT_PILL_SUBTLE));
            registerHotspot(id, rect, UiRichTooltipSpec.of(List.of(name.copy().withStyle(TooltipBuilder.BODY))), () -> {
                if (!Objects.equals(activeSource, source)) {
                    activeSource = source;
                    filtersChanged();
                }
            });
            curX += chipWidth + CONTROL_GAP;
        }
        return curY + CONTROL_HEIGHT + 5;
    }

    private BranchCard layoutBranchCard(Font font, ScenarioTableSnapshot snapshot, SimulationOptions options,
                                        SimulationInput input, Selection world, EvaluatedGroup evaluated,
                                        int x, int y, int width) {
        Group group = evaluated.group();
        BranchKind kind = evaluated.kind();
        int innerX = x + STRIPE_W + CARD_PAD;
        int innerW = width - STRIPE_W - CARD_PAD * 2;
        int curY = y + CARD_PAD;

        List<CardLine> lines = new ArrayList<>();
        UiIcon headIcon = null;
        List<FormattedCharSequence> headLines = null;
        MiniButton headAction = layoutCardAction(font, snapshot, options, evaluated, innerX, curY, innerW);
        StatusBadge headBadge = null;
        int headDividerY = -1;

        int constraints = constraintCount(group);
        boolean singleCondition = isSingleCollapsibleBranch(group, constraints);
        if (kind == BranchKind.UNCERTAIN || kind == BranchKind.EXCLUDED || headAction != null || !singleCondition) {
            int rightReserve = 0;
            int headHeight = 11;
            if (kind == BranchKind.UNCERTAIN) {
                Uncertainty uncertainty = Uncertainty.forBranch(group.uncertain(), group.source());
                headIcon = uncertainty.sourceIcon();
                headBadge = layoutStatusBadge(font, evaluated, uncertainty, innerX, curY, innerW);
                rightReserve = headBadge.rect().width() + CONTROL_GAP;
                headHeight = headBadge.rect().height();
            } else {
                headIcon = kind.icon;
                if (headAction != null) {
                    rightReserve = headAction.rect().width() + CONTROL_GAP;
                    headHeight = CONTROL_HEIGHT;
                }
            }
            MutableComponent title = singleCondition && kind == BranchKind.BLOCKED
                    ? ScenarioSession.text(kind.labelKey).copy() : summarizeGroup(group, evaluated.ordinal(), constraints);
            if (kind == BranchKind.TRIGGERABLE || kind == BranchKind.EXCLUDED) {
                appendDotSuffix(title, ScenarioSession.text(kind.labelKey),
                        kind == BranchKind.TRIGGERABLE ? JournalTextColors.PROB_PROBABILISTIC : TEXT_COLORS.hint());
            }
            headLines = font.split(title, Math.max(MIN_CARD_TITLE_WIDTH, innerW - CARD_TITLE_INSET - rightReserve));
            curY += Math.max(headHeight, headLines.size() * (font.lineHeight + 1)) + 3;
            headDividerY = curY;
            curY += 5;
        }

        BranchControls controls = new BranchControls(options, input, world, kind != BranchKind.EXCLUDED);
        String conditionId = "bc_" + evaluated.ordinal() + "/";
        for (IndexedCondition condition : ScenarioBranchCondition.sortByTruth(group.conditions(), input, world)) {
            curY = appendCardCondition(font, conditionId + condition.index(), condition.condition(), controls,
                    false, innerX, curY, innerW, 0, 0, false, false, lines);
        }
        for (IndexedCondition extra : ScenarioBranchCondition.sortByTruth(group.extras(), input, world)) {
            curY = appendCardCondition(font, conditionId + (group.conditions().size() + extra.index()),
                    extra.condition(), controls, true, innerX, curY, innerW, 0, 0, false, false, lines);
        }
        curY = appendCardLuck(font, evaluated.ordinal(), group.luck(), input.params(), innerX, curY, innerW, lines);

        // 候选掉落物插槽矩阵（条件区与掉落区之间以柔和细线分隔）
        int slotDividerY = -1;
        if (!lines.isEmpty() && !evaluated.branches().isEmpty()) {
            slotDividerY = curY + 2;
            curY += 7;
        } else {
            curY += 2;
        }
        List<CandidateSlot> slots = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int perRow = Math.max(1, (innerW + SLOT_GAP) / (SLOT_SIZE + SLOT_GAP));
        int slotCol = 0;
        int slotRowY = curY;
        CatalogTableDto table = snapshot.structure();
        for (ScenarioBranch branch : evaluated.branches()) {
            String dedupKey = branch.kind() + "#" + branch.target();
            if (!seen.add(dedupKey)) {
                continue;
            }
            int sx = innerX + slotCol * (SLOT_SIZE + SLOT_GAP);
            UiRect slotRect = new UiRect(sx, slotRowY, SLOT_SIZE, SLOT_SIZE);
            String slotId = "card_" + evaluated.ordinal() + "/target/" + slots.size();
            var target = snapshot.target(branch.kind(), branch.target());

            if (!target.visible()) {
                // 未发现目标严格防剧透
                slots.add(new CandidateSlot(slotId, slotRect, null, UiAtlas.UNKNOWN_ITEM, false));
                registerHotspot(slotId, slotRect, UiRichTooltipSpec.of(List.of(
                        ScenarioSession.text("conditions.undiscovered").copy().withStyle(TooltipBuilder.LABEL),
                        Component.translatable(KEY_PREFIX + "tooltip.undiscovered_hint").withStyle(TooltipBuilder.HINT))),
                        null);
            } else if ("item".equals(branch.kind())) {
                var signature = LootResultSignature.fromStoredKey(branch.target());
                if (signature == null) {
                    continue;
                }
                ItemStack stack = JournalClientConnection.previewSignature(signature);
                ItemGridPanel.TooltipData richData = itemLookup.apply(branch.target());
                UiRichTooltipSpec tip;
                UiAction action;
                if (richData != null && richData.discovered()) {
                    tip = JournalTooltipBuilder.buildRich(richData);
                    action = JournalTooltipBuilder.hasLightboxDetail(richData)
                            ? () -> inspectItem.accept(richData)
                            : () -> locateTarget.accept(branch.kind(), branch.target());
                } else {
                    Component name = table.items().stream()
                            .filter(item -> item.signature().equals(signature))
                            .map(CatalogTableDto.ItemEntry::displayName)
                            .findFirst()
                            .orElse(Component.literal(signature.itemId().toString()));
                    tip = UiRichTooltipSpec.of(List.of(
                            name.copy().withStyle(TooltipBuilder.BODY),
                            ScenarioSession.text("conditions.target_kind.item").copy().withStyle(TooltipBuilder.LABEL),
                            ScenarioSession.text(kind.labelKey).copy().withStyle(kind.tooltipStyle),
                            ScenarioSession.text("conditions.locate").copy().withStyle(TooltipBuilder.HINT)));
                    action = () -> locateTarget.accept(branch.kind(), branch.target());
                }
                slots.add(new CandidateSlot(slotId, slotRect, stack, null, true));
                registerHotspot(slotId, slotRect, tip, action);
            } else {
                ItemStack iconStack = new ItemStack("table".equals(branch.kind()) ? Items.BOOK : Items.NAME_TAG);
                UiRichTooltipSpec tip = UiRichTooltipSpec.of(List.of(
                        target.name().copy().withStyle(TooltipBuilder.BODY),
                        ScenarioSession.text("conditions.target_kind." + branch.kind()).copy().withStyle(TooltipBuilder.LABEL),
                        ScenarioSession.text(kind.labelKey).copy().withStyle(kind.tooltipStyle),
                        ScenarioSession.text("conditions.locate").copy().withStyle(TooltipBuilder.HINT)));
                slots.add(new CandidateSlot(slotId, slotRect, iconStack, null, true));
                registerHotspot(slotId, slotRect, tip, () -> locateTarget.accept(branch.kind(), branch.target()));
            }

            slotCol++;
            if (slotCol >= perRow) {
                slotCol = 0;
                slotRowY += SLOT_SIZE + SLOT_GAP;
            }
        }
        int slotsBottom = slots.isEmpty() ? curY : (slotCol == 0 ? slotRowY - SLOT_GAP : slotRowY + SLOT_SIZE);
        if (slots.isEmpty()) {
            slotDividerY = -1;
        }

        UiRect rect = new UiRect(x, y, width, Math.max(36, slotsBottom - y + CARD_PAD));
        return new BranchCard(rect, kind.stripeColor, headIcon, headLines, headAction, headBadge,
                headDividerY, slotDividerY, lines, slots);
    }

    private StatusBadge layoutStatusBadge(Font font, EvaluatedGroup evaluated, Uncertainty uncertainty,
                                          int x, int y, int width) {
        UiIcon icon = UiAtlas.icon(UiAtlas.Icon.HELP);
        int labelInset = STATUS_BADGE_PAD + icon.width() + CONTROL_GAP;
        int padding = labelInset + STATUS_BADGE_PAD;
        int maxWidth = width - CARD_TITLE_INSET - CONTROL_GAP - MIN_CARD_TITLE_WIDTH;
        int badgeWidth = Math.min(maxWidth, font.width(uncertainty.label()) + padding);
        List<FormattedCharSequence> lines = font.split(uncertainty.label(), badgeWidth - padding);
        int badgeHeight = Math.max(13, lines.size() * font.lineHeight + STATUS_BADGE_PAD);
        UiRect rect = new UiRect(x + width - badgeWidth, y, badgeWidth, badgeHeight);

        List<Component> tooltip = new ArrayList<>();
        String source = evaluated.group().source();
        if (!source.isEmpty() && !"observed".equals(source)) {
            tooltip.add(ScenarioSession.text("injection.known", source).copy().withStyle(TooltipBuilder.ACCENT));
        }
        tooltip.add(uncertainty.hint());
        registerHotspot("card_status_" + evaluated.ordinal(), rect, UiRichTooltipSpec.of(tooltip), null);
        return new StatusBadge(rect, icon, lines);
    }

    private @Nullable MiniButton layoutCardAction(Font font, ScenarioTableSnapshot snapshot, SimulationOptions options,
                                                   EvaluatedGroup evaluated, int x, int y, int width) {
        Component label;
        Component hint;
        UiIcon icon;
        UiAction action;
        if (evaluated.kind() == BranchKind.EXCLUDED) {
            String source = evaluated.branches().getFirst().sourceKey();
            Component name = modName(options, source);
            label = lightboxText("card_enable_mod");
            hint = lightboxText("card_enable_mod_hint", name);
            icon = UiAtlas.TOGGLE_ON;
            action = () -> JournalClientConnection.scenario().toggleMod(tableId, source);
        } else if (evaluated.kind() == BranchKind.BLOCKED) {
            SimulationAssistTarget target = ScenarioBranchCondition.recommendableTarget(snapshot, evaluated.branches());
            if (target == null) {
                return null;
            }
            label = lightboxText("card_solve");
            hint = lightboxText("card_solve_hint");
            icon = UiAtlas.icon(UiAtlas.Icon.RECOMMEND);
            action = () -> recommendTarget.accept(target);
        } else {
            return null;
        }
        int labelSpace = icon.width() + 9;
        int buttonWidth = Math.min(width / 2, labelSpace + font.width(label));
        UiRect rect = new UiRect(x + width - buttonWidth, y, buttonWidth, CONTROL_HEIGHT);
        String id = "card_action_" + evaluated.ordinal();
        registerHotspot(id, rect, UiRichTooltipSpec.of(List.of(hint.copy().withStyle(TooltipBuilder.HINT))), action);
        return new MiniButton(id, rect, icon,
                Component.literal(TextScroll.trimToWidth(font, label.getString(), buttonWidth - labelSpace, TextScroll.DEFAULT_ELLIPSIS)),
                false, true, false, TEXT_COLORS.title(), JournalPalette.BORDER_WARM, null);
    }

    private int appendCardCondition(Font font, String id, ConditionPresentation condition, BranchControls controls,
                                    boolean secondary, int x, int y, int width, int indent,
                                    int guideX, boolean hasGuide, boolean lastChild, List<CardLine> out) {
        ScenarioBranchCondition row = ScenarioBranchCondition.evaluate(condition, controls.input(), controls.world());
        ConditionOption option = controls.editable()
                ? row.editableOption(controls.options(), controls.input().disabledMods()) : null;
        boolean threeState = ScenarioBranchCondition.threeState(option, controls.options(), controls.input(), controls.world());
        UiAction edit = option == null ? null : () -> row.edit(JournalClientConnection.scenario(), tableId, option);
        UiAction reset = option != null && ScenarioBranchCondition.canReset(option, controls.input())
                ? () -> JournalClientConnection.scenario().resetCondition(tableId, option.id()) : null;
        List<Component> listItems = ScenarioLabel.expandableLocationItems(row.detail());
        boolean expandable = !listItems.isEmpty();
        boolean expanded = expandable && expandedLists.contains(id);

        Component label = expanded ? expandedListLabel(row.detail(), listItems.size())
                : Component.literal(ScenarioLabel.conditionText(row.detail()).getString());
        int toggleReserve = expandable ? STEP_BUTTON_WIDTH + CONTROL_GAP : 0;
        int rowWidth = Math.max(24, width - indent - toggleReserve);
        List<FormattedCharSequence> lines = font.split(row.label(label), rowWidth - 13);
        int height = Math.max(11, lines.size() * (font.lineHeight + 1));
        UiRect rect = new UiRect(x + indent, y, rowWidth, height);
        List<Component> tipLines = row.tooltip(option, threeState, reset != null);
        MiniButton listToggle = null;
        UiAction click = edit;
        if (expandable) {
            UiAction toggle = () -> {
                if (!expandedLists.remove(id)) {
                    expandedLists.add(id);
                }
                invalidateBoard();
            };
            String toggleId = id + "/list";
            UiRect toggleRect = new UiRect(rect.right() + CONTROL_GAP, y - 2, STEP_BUTTON_WIDTH, CONTROL_HEIGHT);
            UiIcon icon = UiAtlas.icon(expanded ? UiAtlas.Icon.CHEVRON_UP : UiAtlas.Icon.CHEVRON_DOWN);
            tipLines.add(lightboxText(expanded ? "list_collapse_hint" : "list_expand_hint").withStyle(TooltipBuilder.HINT));
            listToggle = new MiniButton(toggleId, toggleRect, icon, Component.empty(),
                    false, true, expanded, TEXT_COLORS.body(), JournalPalette.BORDER_WARM, null);
            registerHotspot(toggleId, toggleRect, UiRichTooltipSpec.of(tipLines), toggle, reset);
            if (click == null) {
                click = toggle;
            }
        }
        registerHotspot(id, rect, UiRichTooltipSpec.of(tipLines), click, reset);

        int curY = y + height + 3;
        List<TagChip> tags = expanded ? layoutTags(font, listItems, x + indent + 13, curY, width - indent - 13)
                : List.of();
        if (!tags.isEmpty()) {
            curY = tags.getLast().rect().bottom() + 3;
        }
        out.add(new CardLine(id, rect, row.icon(option, threeState), guideX, hasGuide, lastChild, lines, row.textColor(secondary),
                click != null, listToggle, tags));
        List<? extends ConditionPresentation> children = row.detail().displayChildren();
        int childIndent = Math.min(indent + CHILD_INDENT, width - STEP_BUTTON_WIDTH - CONTROL_GAP - MIN_CONDITION_WIDTH);
        for (int i = 0; i < children.size(); i++) {
            curY = appendCardCondition(font, id + "/" + i, children.get(i), controls, secondary,
                    x, curY, width, childIndent, x + indent + 4, childIndent > indent, i == children.size() - 1, out);
        }
        return curY;
    }

    private static Component expandedListLabel(ConditionPresentation detail, int count) {
        return switch (AcquisitionPathSimplifier.classifyCondition(detail)) {
            case DIMENSION -> lightboxText("list_dimensions", count);
            case BIOME -> lightboxText("list_biomes", count);
            case STRUCTURE -> lightboxText("list_structures", count);
            default -> ScenarioLabel.conditionText(detail);
        };
    }

    private static List<TagChip> layoutTags(Font font, List<Component> items, int x, int y, int width) {
        List<TagChip> tags = new ArrayList<>(items.size());
        int tagX = x;
        int tagY = y;
        int height = font.lineHeight + 4;
        for (Component item : items) {
            String text = item.getString();
            int tagWidth = Math.min(width, font.width(text) + 10);
            if (tagX > x && tagX + tagWidth > x + width) {
                tagX = x;
                tagY += height + CONTROL_GAP;
            }
            tags.add(new TagChip(new UiRect(tagX, tagY, tagWidth, height),
                    TextScroll.trimToWidth(font, text, tagWidth - 8, TextScroll.DEFAULT_ELLIPSIS)));
            tagX += tagWidth + CONTROL_GAP;
        }
        return tags;
    }

    private int appendCardLuck(Font font, int ordinal, LuckGate luck, ScenarioParams params,
                               int x, int y, int width, List<CardLine> out) {
        if (luck.isTrivial()) {
            return y;
        }
        int curY = y;
        if (luck.minLuck().isPresent()) {
            double threshold = luck.minLuck().getAsDouble();
            boolean ok = LuckGrid.reaches(params.luck(), threshold);
            String formatted = ProbabilityFormat.formatLuck(threshold);
            curY = addLuckCardLine(font, "bl_min_" + ordinal, x, curY, width,
                    readOnlyTruthIcon(ok ? ConditionTree.Truth.TRUE : ConditionTree.Truth.FALSE),
                    ScenarioSession.text("conditions.luck_gate_short", formatted),
                    ok ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE,
                    List.of(ScenarioSession.text("conditions.luck_gate", formatted).copy().withStyle(TooltipBuilder.BODY),
                            ScenarioSession.text("conditions.current_luck", ProbabilityFormat.formatLuck(params.luck()))
                                    .copy().withStyle(ok ? TooltipBuilder.POSITIVE : TooltipBuilder.NEGATIVE)),
                    out);
        }
        if (luck.rangeLimited()) {
            curY = addLuckCardLine(font, "bl_rng_" + ordinal, x, curY, width,
                    UiAtlas.icon(UiAtlas.Icon.HELP),
                    ScenarioSession.text("conditions.luck_range_short"),
                    TEXT_COLORS.label(),
                    List.of(ScenarioSession.text("conditions.luck_range").copy().withStyle(TooltipBuilder.LABEL)),
                    out);
        }
        if (luck.bonusRollsGate().isPresent()) {
            double threshold = luck.bonusRollsGate().getAsDouble();
            boolean ok = LuckGrid.reaches(params.luck(), threshold);
            String formatted = ProbabilityFormat.formatLuck(threshold);
            curY = addLuckCardLine(font, "bl_bon_" + ordinal, x, curY, width,
                    readOnlyTruthIcon(ok ? ConditionTree.Truth.TRUE : ConditionTree.Truth.FALSE),
                    ScenarioSession.text("conditions.bonus_luck_short", formatted),
                    ok ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE,
                    List.of(ScenarioSession.text("conditions.bonus_luck", formatted).copy().withStyle(TooltipBuilder.BODY),
                            ScenarioSession.text("conditions.current_luck", ProbabilityFormat.formatLuck(params.luck()))
                                    .copy().withStyle(ok ? TooltipBuilder.POSITIVE : TooltipBuilder.NEGATIVE)),
                    out);
        }
        return curY;
    }

    private int addLuckCardLine(Font font, String id, int x, int y, int width, UiIcon icon,
                                Component text, int color, List<Component> tip, List<CardLine> out) {
        List<FormattedCharSequence> lines = font.split(text, Math.max(24, width - 13));
        int h = Math.max(11, lines.size() * (font.lineHeight + 1));
        UiRect rect = new UiRect(x, y, width, h);
        out.add(new CardLine(id, rect, icon, 0, false, false, lines, color, false, null, List.of()));
        registerHotspot(id, rect, UiRichTooltipSpec.of(tip), null);
        return y + h + 3;
    }

    @Override
    protected void renderBoard(GuiGraphics graphics, Font font, double localMouseX, double localMouseY,
                               boolean pointerInside, @Nullable String hoveredId, @Nullable String pressedId) {
        // 1. 左栏控制面板
        if (sidebarRect.width() > 0 && sidebarRect.height() > 0) {
            UiAtlas.STAT_PILL_SUBTLE.render(graphics, sidebarRect);
            UiRect slot = toolSlotRect;
            if (slot != null) {
                boolean hovered = "sb_tool".equals(hoveredId);
                JournalPalette.drawSlot(graphics, slot.x(), slot.y(), slot.width(), hovered);
                if (toolPreviewStack.isEmpty()) {
                    UiAtlas.icon(UiAtlas.Icon.PARAMS).render(graphics, slot.x() + 4, slot.y() + 4);
                } else {
                    int ix = slot.x() + 1;
                    int iy = slot.y() + 1;
                    UiRenderLayers.item(graphics, new UiRect(ix, iy, 16, 16),
                            local -> local.renderItem(toolPreviewStack, ix, iy));
                }
            }
            for (MiniButton btn : sidebarButtons) {
                renderMiniButton(graphics, font, btn, hoveredId, pressedId);
            }
            for (SidebarSection section : sidebarSections) {
                UiRect rect = section.rect();
                graphics.drawString(font, section.title(), rect.x(),
                        rect.y() + (rect.height() - font.lineHeight + 1) / 2, TEXT_COLORS.label(), false);
                int lineX = rect.x() + font.width(section.title()) + 6;
                int lineY = rect.y() + rect.height() / 2;
                if (lineX < rect.right()) {
                    graphics.fill(lineX, lineY, rect.right(), lineY + 1, JournalPalette.SEPARATOR);
                }
            }
            for (SidebarRow row : sidebarRows) {
                if (row.hasGuide()) {
                    int midY = row.rect().y() + row.rect().height() / 2;
                    int endY = row.lastChild() ? midY + 1 : row.rect().bottom() + 1;
                    graphics.fill(row.guideX(), row.rect().y() - 1, row.guideX() + 1, endY, JournalPalette.TREE_GUIDE);
                    graphics.fill(row.guideX(), midY, row.rect().x() - 1, midY + 1, JournalPalette.TREE_GUIDE);
                }
                boolean hovered = row.interactive() && row.id().equals(hoveredId);
                if (hovered) {
                    graphics.fill(row.rect().x(), row.rect().y(), row.rect().right(), row.rect().bottom(),
                            JournalPalette.CARD_SUBTLE_HOVER);
                }
                int tx = row.rect().x() + 2;
                int ty = row.rect().y() + 2;
                if (row.icon() != null) {
                    row.icon().render(graphics, tx, ty + (font.lineHeight - 10) / 2);
                    tx += 13;
                }
                for (FormattedCharSequence line : row.lines()) {
                    graphics.drawString(font, line, tx, ty, row.color(), false);
                    ty += font.lineHeight + 1;
                }
            }
        }

        // 2. 右主区筛选胶囊
        for (MiniButton pill : filterPills) {
            renderMiniButton(graphics, font, pill, hoveredId, pressedId);
        }

        if (searchRect != null && search != null) {
            UiIcon icon = UiAtlas.icon(UiAtlas.Icon.SEARCH);
            icon.render(graphics, searchRect.x() + 2, searchRect.y() + (searchRect.height() - icon.height()) / 2);
            search.render(graphics, font, UiPointer.at(localMouseX, localMouseY));
            if (searchFocused) {
                UiPixelShapes.drawRoundedOutline(graphics, search.bounds(), JournalPalette.BORDER_WARM);
            }
            if (clearSearchButton != null) {
                renderMiniButton(graphics, font, clearSearchButton, hoveredId, pressedId);
            }
        }

        // 3. 右主区空状态或卡片墙
        if (emptyBannerRect != null && emptyBannerMessage != null) {
            UiAtlas.STAT_PILL_SUBTLE.render(graphics, emptyBannerRect);
            JournalPalette.drawEmptyState(graphics, font, emptyBannerRect, ItemStack.EMPTY, emptyBannerMessage, UnsuspiciousUiTheme.PARCHMENT.textScheme());
            return;
        }

        for (BranchCard card : branchCards) {
            ScenarioAtlas.CARD.render(graphics, card.rect());
            UiRect cardBounds = card.rect();
            UiRect stripeArea = new UiRect(cardBounds.x() + 1, cardBounds.y() + 3,
                    Math.max(0, cardBounds.width() - 1), Math.max(0, cardBounds.height() - 6));
            UiPixelShapes.drawAccentStripe(graphics, stripeArea, STRIPE_W, card.stripeColor());

            int innerX = card.rect().x() + STRIPE_W + CARD_PAD;
            int innerRight = card.rect().right() - CARD_PAD;
            if (card.headLines() != null && card.headIcon() != null) {
                int hy = card.rect().y() + CARD_PAD;
                if (card.headBadge() != null) {
                    int titleHeight = card.headLines().size() * (font.lineHeight + 1);
                    hy += Math.max(0, (card.headBadge().rect().height() - titleHeight) / 2);
                }
                card.headIcon().render(graphics, innerX, hy + (font.lineHeight - 10) / 2);
                for (FormattedCharSequence line : card.headLines()) {
                    graphics.drawString(font, line, innerX + CARD_TITLE_INSET, hy, TEXT_COLORS.title(), false);
                    hy += font.lineHeight + 1;
                }
            }
            if (card.headAction() != null) {
                renderMiniButton(graphics, font, card.headAction(), hoveredId, pressedId);
            }
            if (card.headBadge() != null) {
                renderStatusBadge(graphics, font, card.headBadge());
            }
            if (card.headDividerY() >= 0) {
                graphics.fill(innerX, card.headDividerY(), innerRight, card.headDividerY() + 1,
                        JournalPalette.SEPARATOR);
            }
            for (CardLine line : card.lines()) {
                if (line.hasGuide()) {
                    int midY = line.rect().y() + font.lineHeight / 2;
                    int endY = line.lastChild() ? midY + 1 : line.rect().bottom() + 3;
                    graphics.fill(line.guideX(), line.rect().y() - 3, line.guideX() + 1, endY, JournalPalette.TREE_GUIDE);
                    graphics.fill(line.guideX(), midY, line.rect().x() - 2, midY + 1, JournalPalette.TREE_GUIDE);
                }
                if (line.interactive() && line.id().equals(hoveredId)) {
                    graphics.fill(line.rect().x() - 1, line.rect().y() - 1,
                            line.rect().right() + 1, line.rect().bottom() + 1, JournalPalette.CARD_SUBTLE_HOVER);
                }
                line.icon().render(graphics, line.rect().x(), line.rect().y() + (font.lineHeight - 10) / 2);
                int ty = line.rect().y();
                for (FormattedCharSequence seq : line.lines()) {
                    graphics.drawString(font, seq, line.rect().x() + 13, ty, line.color(), false);
                    ty += font.lineHeight + 1;
                }
                if (line.listToggle() != null) {
                    renderMiniButton(graphics, font, line.listToggle(), hoveredId, pressedId);
                }
                for (TagChip tag : line.tags()) {
                    UiRect rect = tag.rect();
                    UiPixelShapes.drawTagChip(graphics, rect, JournalPalette.CHIP_BG, JournalPalette.CHIP_BORDER);
                    graphics.drawString(font, tag.text(), rect.x() + 4, rect.y() + 2,
                            TEXT_COLORS.body(), false);
                }
            }
            if (card.slotDividerY() >= 0) {
                graphics.fill(innerX, card.slotDividerY(), innerRight, card.slotDividerY() + 1,
                        JournalPalette.GRID_SEPARATOR);
            }
            for (CandidateSlot slot : card.slots()) {
                boolean hovered = slot.id().equals(hoveredId);
                JournalPalette.drawSlot(graphics, slot.rect().x(), slot.rect().y(), slot.rect().width(), hovered);
                if (slot.itemStack() != null) {
                    int ix = slot.rect().x() + 2;
                    int iy = slot.rect().y() + 2;
                    UiRenderLayers.item(graphics, new UiRect(ix, iy, 16, 16), local -> {
                        local.renderItem(slot.itemStack(), ix, iy);
                        local.renderItemDecorations(font, slot.itemStack(), ix, iy, "");
                    });
                } else if (slot.fallbackIcon() != null) {
                    slot.fallbackIcon().renderScaled(graphics,
                            new UiRect(slot.rect().x() + 2, slot.rect().y() + 2, 16, 16),
                            () -> UnsuspiciousUiTheme.PARCHMENT);
                }
            }
        }
    }

    private static void renderStatusBadge(GuiGraphics graphics, Font font, StatusBadge badge) {
        UiRect rect = badge.rect();
        UiPixelShapes.drawTagChip(graphics, rect, JournalPalette.BADGE_NEUTRAL_BG, JournalPalette.BADGE_NEUTRAL_BORDER);
        UiIcon icon = badge.icon();
        icon.render(graphics, rect.x() + STATUS_BADGE_PAD, rect.y() + (rect.height() - icon.height()) / 2);
        int textX = rect.x() + STATUS_BADGE_PAD + icon.width() + CONTROL_GAP;
        int textY = rect.y() + (rect.height() - badge.lines().size() * font.lineHeight + 1) / 2;
        for (FormattedCharSequence line : badge.lines()) {
            graphics.drawString(font, line, textX, textY, JournalTextColors.PROB_UNKNOWN, false);
            textY += font.lineHeight;
        }
    }

    private static void renderMiniButton(GuiGraphics graphics, Font font, MiniButton btn,
                                         @Nullable String hoveredId, @Nullable String pressedId) {
        boolean hovered = btn.enabled() && btn.id().equals(hoveredId);
        boolean pressed = btn.enabled() && btn.id().equals(pressedId);
        UiRect r = btn.rect();
        if (btn.pillOverride() != null) {
            if (hovered && btn.pillOverride() == ScenarioAtlas.CARD) {
                ScenarioAtlas.CARD_HOVER.render(graphics, r);
            } else {
                btn.pillOverride().render(graphics, r);
            }
        } else if (btn.primary()) {
            (btn.enabled() ? UiAtlas.SECTION_PILL_AVAILABLE : UiAtlas.STAT_PILL_SUBTLE).render(graphics, r);
        } else if (!btn.enabled()) {
            UiAtlas.STAT_PILL_SUBTLE.render(graphics, r);
        } else {
            (hovered ? ScenarioAtlas.CARD_HOVER : ScenarioAtlas.CARD).render(graphics, r);
        }
        if (pressed) {
            graphics.fill(r.x() + 2, r.y() + 2, r.right() - 2, r.bottom() - 2, JournalPalette.CARD_HOVER);
        } else if (hovered && btn.pillOverride() != null && btn.pillOverride() != ScenarioAtlas.CARD) {
            graphics.fill(r.x() + 2, r.y() + 2, r.right() - 2, r.bottom() - 2, JournalPalette.CARD_SUBTLE_HOVER);
        } else if (hovered && btn.primary()) {
            UiPixelShapes.drawRoundedOutline(graphics, r, btn.selectedBorderColor());
        }
        if (btn.selected()) {
            UiPixelShapes.drawRoundedOutline(graphics, r, btn.selectedBorderColor());
        }
        int iconW = btn.icon() == null ? 0 : btn.icon().width() + 3;
        int labelW = font.width(btn.label());
        int totalW = iconW + labelW;
        int startX = r.x() + Math.max(3, (r.width() - totalW) / 2);
        if (btn.icon() != null) {
            btn.icon().render(graphics, startX, r.y() + (r.height() - btn.icon().height()) / 2);
            startX += iconW;
        }
        graphics.drawString(font, btn.label(), startX, r.y() + (r.height() - font.lineHeight + 1) / 2,
                btn.textColor(), false);
    }

    private static Component fitCompactLabel(Font font, Component preferred, Component compact, int maxWidth) {
        if (font.width(preferred) <= maxWidth) {
            return preferred;
        }
        if (font.width(compact) <= maxWidth) {
            return compact;
        }
        return Component.literal(TextScroll.trimToWidth(font, compact.getString(), maxWidth, TextScroll.DEFAULT_ELLIPSIS));
    }

    private static Component resolveToolName(SimulationOptions options, ResourceLocation toolId) {
        for (var tool : options.tools()) {
            if (tool.id().equals(toolId)) {
                return tool.displayName();
            }
        }
        return Component.literal(toolId.toString());
    }

    private static void appendDotSuffix(MutableComponent target, Component badge, int badgeColor) {
        target.append(Component.literal(" · ").withStyle(style -> style.withColor(TEXT_COLORS.hint())))
                .append(badge.copy().withStyle(style -> style.withColor(badgeColor)));
    }

    private static List<LootConditionInfo> visibleBranchConditions(List<LootConditionInfo> raw) {
        return raw.stream().filter(c -> !ProbabilityFormat.isTrivialConfigCondition(c)).toList();
    }

    private static boolean hasScenarioThreshold(ScenarioBranch branch,
                                                List<LootConditionInfo> visibleConditions,
                                                List<LootConditionInfo> visibleExtras) {
        if (branch.uncertain() || !branch.luck().isTrivial()) return true;
        if (visibleConditions.stream().anyMatch(c -> !(c.semantics() instanceof ConditionSemantics.Chance))) return true;
        return visibleExtras.stream().anyMatch(c -> !(c.semantics() instanceof ConditionSemantics.Chance));
    }

    private static int constraintCount(Group group) {
        int luck = 0;
        if (group.luck().minLuck().isPresent()) luck++;
        if (group.luck().rangeLimited()) luck++;
        if (group.luck().bonusRollsGate().isPresent()) luck++;
        return group.conditions().size() + group.extras().size() + luck;
    }

    private static boolean isSingleCollapsibleBranch(Group group, int constraints) {
        if (group.uncertain() || !group.source().isEmpty() || constraints != 1) return false;
        return group.conditions().stream().allMatch(ScenarioBranchCondition::fitsSingleRow)
                && group.extras().stream().allMatch(ScenarioBranchCondition::fitsSingleRow);
    }

    private static MutableComponent summarizeGroup(Group group, int ordinal, int constraintCount) {
        if ("observed".equals(group.source())) return ScenarioSession.text("injection.observed").copy();
        if (!group.source().isEmpty()) return ScenarioSession.text("injection.known", group.source()).copy();
        if (constraintCount > 1) return ScenarioSession.text("conditions.combo_summary", constraintCount).copy();
        if (!group.conditions().isEmpty()) return ScenarioLabel.shortConditionLabel(group.conditions().getFirst()).copy();
        if (!group.extras().isEmpty()) return ScenarioLabel.shortConditionLabel(group.extras().getFirst()).copy();
        return ScenarioSession.text("conditions.branch", ordinal).copy();
    }

    private static UiIcon readOnlyTruthIcon(ConditionTree.Truth truth) {
        return switch (truth) {
            case TRUE -> UiAtlas.icon(UiAtlas.Icon.ENABLED);
            case FALSE -> UiAtlas.STATUS_BLOCKED;
            case UNKNOWN -> UiAtlas.icon(UiAtlas.Icon.HELP);
        };
    }

    private static MutableComponent lightboxText(String key, Object... args) {
        return Component.translatable(KEY_PREFIX + "lightbox." + key, args);
    }

    private static int shortestColumn(int[] bottoms) {
        int best = 0;
        for (int i = 1; i < bottoms.length; i++) {
            if (bottoms[i] < bottoms[best]) {
                best = i;
            }
        }
        return best;
    }
}
