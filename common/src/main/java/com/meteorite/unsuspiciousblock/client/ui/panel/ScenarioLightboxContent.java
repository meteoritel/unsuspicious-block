package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.TooltipData;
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
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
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
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int PAD = 7;
    private static final int COLUMN_GAP = 9;
    private static final int CARD_GAP = 7;
    private static final int CARD_PAD = 7;
    private static final int STRIPE_W = 2;
    private static final int CHILD_INDENT = 10;
    private static final int SLOT_SIZE = 20;
    private static final int SLOT_GAP = 4;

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
        UNCERTAIN("branch.uncertain", UiAtlas.icon(UiAtlas.Icon.HELP), TooltipBuilder.LABEL, STRIPE_UNCERTAIN),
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

    private record EvaluatedGroup(int ordinal, Group group, List<ScenarioBranch> branches,
                                  BranchStatus status, BranchKind kind) {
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
                            List<FormattedCharSequence> lines, int color, boolean interactive) {
    }

    private record CandidateSlot(String id, UiRect rect, @Nullable ItemStack itemStack,
                                 @Nullable UiIcon fallbackIcon, boolean visible) {
    }

    private record BranchCard(UiRect rect, int stripeColor, @Nullable UiIcon headIcon,
                              @Nullable List<FormattedCharSequence> headLines, int headColor,
                              int headDividerY, int slotDividerY,
                              List<CardLine> lines, List<CandidateSlot> slots) {
    }

    private final ResourceLocation tableId;
    private final JournalOverlays overlays;
    private final BiConsumer<String, String> locateTarget;
    private final Runnable viewDrops;
    private final Function<String, @Nullable TooltipData> itemLookup;
    private final Consumer<TooltipData> inspectItem;

    private FilterBucket activeFilter = FilterBucket.ALL;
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
                            Consumer<TooltipData> inspectItem) {
        super(ScenarioSession.text("conditions.heading"));
        this.tableId = Objects.requireNonNull(tableId);
        this.overlays = Objects.requireNonNull(overlays);
        this.locateTarget = Objects.requireNonNull(locateTarget);
        this.viewDrops = Objects.requireNonNull(viewDrops);
        this.itemLookup = Objects.requireNonNull(itemLookup);
        this.inspectItem = Objects.requireNonNull(inspectItem);
    }

    @Override
    protected boolean needsRebuild(Font font, UiRect viewport) {
        ScenarioSession session = JournalClientConnection.scenario();
        ScenarioTableSnapshot snapshot = session.snapshot(tableId);
        Language lang = Language.getInstance();
        boolean adv = JournalTooltipSpec.showAdvancedIds();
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
        cachedFont = font;
        cachedViewportWidth = viewport.width();
        cachedLanguage = Language.getInstance();
        cachedAdvanced = JournalTooltipSpec.showAdvancedIds();
        cachedAssistPending = session.assistPending();

        sidebarButtons.clear();
        sidebarSections.clear();
        sidebarRows.clear();
        filterPills.clear();
        branchCards.clear();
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
    }

    private int buildSidebar(Font font, ScenarioTableSnapshot snapshot, SimulationOptions options, int width) {
        ScenarioSession session = JournalClientConnection.scenario();
        CatalogTableDto structure = snapshot.structure();
        var choice = snapshot.choice();
        ScenarioParams params = choice.params();
        Set<String> disabled = Set.copyOf(choice.disabledMods());
        int innerX = PAD + CARD_PAD;
        int innerW = width - CARD_PAD * 2;
        int curY = PAD + CARD_PAD;

        UiAction openParams = () -> overlays.open(new ScenarioParamsOverlay(
                overlays, tableId, choice.conditions(), options, params));

        // 1. 装备摘要行（工具槽 + 幸运 + 附魔）
        toolPreviewStack = new ItemStack(BuiltInRegistries.ITEM.get(params.toolId()));
        boolean showTool = options.toolSelectionAllowed() || !toolPreviewStack.isEmpty();
        boolean showEnch = !options.enchantments().isEmpty() || !params.toolEnchantments().isEmpty();
        int readoutX = innerX;
        if (showTool) {
            toolSlotRect = new UiRect(innerX, curY, 18, 18);
            Component toolName = resolveToolName(options, params.toolId());
            registerHotspot("sb_tool", toolSlotRect, JournalTooltipSpec.of(List.of(
                    toolName.copy().withStyle(TooltipBuilder.BODY),
                    ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT))), openParams);
            readoutX = innerX + 21;
        }
        int readoutW = Math.max(40, innerX + innerW - readoutX);
        int luckW = showEnch ? Math.max(36, (readoutW - 3) / 2) : readoutW;
        UiRect luckRect = new UiRect(readoutX, curY + 1, luckW, 16);
        Component luckText = ScenarioSession.text("params.luck_short", ProbabilityFormat.formatLuck(params.luck()));
        sidebarButtons.add(new MiniButton("sb_luck", luckRect, UiAtlas.LUCK_ICON,
                Component.literal(ScenarioLabel.clipWithEllipsis(font, luckText.getString(), luckW - 18)),
                false, true, false, UiTextScheme.PARCHMENT.body(), JournalPalette.BORDER_WARM, ScenarioAtlas.CARD));
        registerHotspot("sb_luck", luckRect, JournalTooltipSpec.of(List.of(
                ScenarioSession.text("params.luck_description").copy().withStyle(TooltipBuilder.LABEL),
                ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT))), openParams);

        if (showEnch) {
            int enchX = readoutX + luckW + 3;
            int enchW = Math.max(24, readoutW - luckW - 3);
            UiRect enchRect = new UiRect(enchX, curY + 1, enchW, 16);
            Component enchText = ScenarioSession.text("params.enchantments_short",
                    Integer.toString(params.toolEnchantments().size()));
            sidebarButtons.add(new MiniButton("sb_ench", enchRect, null,
                    Component.literal(ScenarioLabel.clipWithEllipsis(font, enchText.getString(), enchW - 8)),
                    false, true, false, UiTextScheme.PARCHMENT.body(), JournalPalette.BORDER_WARM, ScenarioAtlas.CARD));
            List<Component> enchTip = new ArrayList<>();
            if (params.toolEnchantments().isEmpty()) {
                enchTip.add(ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT));
            } else {
                params.toolEnchantments().forEach((id, lv) -> enchTip.add(ScenarioSession.text(
                        "params.enchant_level", ScenarioParamsOverlay.enchantmentName(id), lv)
                        .copy().withStyle(TooltipBuilder.ACCENT)));
                enchTip.add(ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT));
            }
            registerHotspot("sb_ench", enchRect, JournalTooltipSpec.of(enchTip), openParams);
        }
        curY += 22;

        // 2. 快捷操作条（同步自身 / 参数 / 复位；空间紧凑时切换短词，杜绝省略号截断）
        boolean hasMods = !options.controls().mods().isEmpty();
        boolean hasCustom = ScenarioControlsView.hasCustomSelection(options, choice.conditions(), disabled, choice.environment());
        int btnW = (innerW - 6) / 3;
        UiRect probeRect = new UiRect(innerX, curY, btnW, 16);
        boolean probeEnabled = !session.assistPending();
        sidebarButtons.add(new MiniButton("sb_probe", probeRect, UiAtlas.SYNC_PLAYER,
                fitCompactLabel(font, ScenarioSession.text("probe.short"), ScenarioSession.text("probe.compact"), btnW - 18),
                false, probeEnabled, false,
                probeEnabled ? UiTextScheme.PARCHMENT.body() : UiTextScheme.PARCHMENT.hint(),
                JournalPalette.BORDER_WARM, null));
        registerHotspot("sb_probe", probeRect, JournalTooltipSpec.of(List.of(
                ScenarioSession.text("probe.button").copy().withStyle(TooltipBuilder.TITLE),
                ScenarioSession.text("probe.hint").copy().withStyle(TooltipBuilder.LABEL))),
                probeEnabled ? () -> session.requestPlayerProbe(tableId) : null);

        UiRect paramsRect = new UiRect(innerX + btnW + 3, curY, btnW, 16);
        sidebarButtons.add(new MiniButton("sb_params", paramsRect, UiAtlas.icon(UiAtlas.Icon.PARAMS),
                fitCompactLabel(font, ScenarioSession.text("params.title"), ScenarioSession.text("params.compact"), btnW - 18),
                false, true, false, UiTextScheme.PARCHMENT.body(), JournalPalette.BORDER_WARM, null));
        registerHotspot("sb_params", paramsRect, JournalTooltipSpec.of(List.of(
                ScenarioSession.text("params.title").copy().withStyle(TooltipBuilder.TITLE),
                ScenarioSession.text("params.tooltip_open").copy().withStyle(TooltipBuilder.LABEL))), openParams);

        UiRect resetRect = new UiRect(innerX + (btnW + 3) * 2, curY, innerW - (btnW + 3) * 2, 16);
        Component resetPreferred = ScenarioSession.text(hasMods ? "scope.reset_default" : "conditions.clear");
        Component resetCompact = ScenarioSession.text(hasMods ? "scope.reset_compact" : "conditions.clear_compact");
        sidebarButtons.add(new MiniButton("sb_reset", resetRect, UiAtlas.icon(UiAtlas.Icon.RESET),
                fitCompactLabel(font, resetPreferred, resetCompact, resetRect.width() - 18),
                false, hasCustom, false,
                hasCustom ? UiTextScheme.PARCHMENT.body() : UiTextScheme.PARCHMENT.hint(),
                JournalPalette.BORDER_WARM, null));
        registerHotspot("sb_reset", resetRect, JournalTooltipSpec.of(List.of(
                ScenarioSession.text(hasMods ? "scope.reset_default_hint" : "conditions.clear_hint")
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
                cached || canCalc ? UiTextScheme.PARCHMENT.title() : UiTextScheme.PARCHMENT.hint(),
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
        registerHotspot("sb_calc", calcRect, JournalTooltipSpec.of(calcTip), calcAction);
        curY += 23;

        // 4. 计算地点单选区
        if (ScenarioControlsView.hasEnvironmentSelector(options)) {
            curY = addSidebarSection(font, innerX, curY, innerW, ScenarioSession.text("environment.heading"));
            Component naturalPlace = ScenarioLabel.naturalLocationLabel(options, true);
            for (Environment env : ScenarioControlsView.environmentOrder(options)) {
                boolean selected = choice.environment() == env;
                int color = selected ? JournalTextColors.COMPLETED : UiTextScheme.PARCHMENT.body();
                MutableComponent label = ScenarioSession.text(switch (env) {
                    case NATURAL -> "environment.natural";
                    case ALL -> "environment.all";
                    case SPECIFIC -> "environment.specific";
                }).copy();
                if (env == Environment.NATURAL && naturalPlace != null) {
                    appendDotSuffix(label, naturalPlace,
                            selected ? UiTextScheme.PARCHMENT.body() : UiTextScheme.PARCHMENT.label());
                }
                UiIcon icon = selected ? UiAtlas.RADIO_SELECTED : UiAtlas.RADIO_UNSELECTED;
                UiAction action = selected ? null : () -> session.selectEnvironment(tableId, env);
                curY = addSidebarRow(font, "sb_env_" + env.name(), innerX, curY, innerW, 0, 0, false, false,
                        icon, label, color,
                        JournalTooltipSpec.of(ScenarioControlsView.environmentTooltip(options, env)), action);
            }
            curY += 4;
        }

        // 5. 原表条件区
        List<Row> allRows = ScenarioControlsView.rows(options);
        List<Row> baseRows = allRows.stream()
                .filter(row -> row.base() && row.condition() != null
                        && ScenarioControlsView.isConditionVisible(row.condition(), choice.conditions(), choice.environment()))
                .toList();
        if (!baseRows.isEmpty()) {
            curY = addSidebarSection(font, innerX, curY, innerW, ScenarioSession.text("scope.table"));
            for (Row row : baseRows) {
                curY = addSidebarConditionRow(font, row, options, choice.conditions(), disabled,
                        choice.environment(), innerX, curY, innerW, 0, 0, false, false);
            }
            curY += 4;
        }

        // 6. 模组联动与归属条件区
        Map<String, Component> controlMods = options.controls().mods();
        Set<ResourceLocation> excludedBaseline = ScenarioControlsView.collectBaselineExcludedRules(snapshot.measurement());
        Map<String, ModSummary> modSummaries = ScenarioControlsView.summarizeModifiers(
                structure.modifierNotices(), excludedBaseline, controlMods);
        List<ModSummary> noticeOnly = modSummaries.values().stream()
                .filter(summary -> !controlMods.containsKey(summary.modId()))
                .toList();
        if (!controlMods.isEmpty() || !noticeOnly.isEmpty()) {
            curY = addSidebarSection(font, innerX, curY, innerW, ScenarioSession.text("scope.heading"));
            Map<String, List<Row>> byMod = new LinkedHashMap<>();
            for (Row row : allRows) {
                if (!row.base() && row.condition() != null
                        && ScenarioControlsView.isConditionVisible(row.condition(), choice.conditions(), choice.environment())) {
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
                int color = conflict || !active ? UiTextScheme.PARCHMENT.hint() : UiTextScheme.PARCHMENT.title();
                MutableComponent label = modName.copy();
                if (conflict) {
                    appendDotSuffix(label, ScenarioSession.text("scope.location_conflict_short"),
                            UiTextScheme.PARCHMENT.hint());
                } else if (!active) {
                    appendDotSuffix(label, ScenarioSession.text("scope.state_excluded"),
                            UiTextScheme.PARCHMENT.hint());
                } else if (summary != null && summary.hasExcludedBaseline()) {
                    appendDotSuffix(label, ScenarioSession.text("modifiers.dynamic_tag"),
                            JournalTextColors.PROB_PROBABILISTIC);
                }
                List<Component> tip = ScenarioControlsView.modToggleTooltip(modName, active, conflict, summary, cachedAdvanced);
                UiAction action = conflict ? null : () -> session.toggleMod(tableId, modId);
                curY = addSidebarRow(font, "sb_mod_" + modId, innerX, curY, innerW, 0, 0, false, false,
                        icon, label, color, JournalTooltipSpec.of(tip), action);
                if (active) {
                    List<Row> modConds = byMod.getOrDefault(modId, List.of());
                    int guideX = innerX + 6;
                    for (int i = 0; i < modConds.size(); i++) {
                        curY = addSidebarConditionRow(font, modConds.get(i), options, choice.conditions(), disabled,
                                choice.environment(), innerX, curY, innerW, CHILD_INDENT,
                                guideX, true, i == modConds.size() - 1);
                    }
                    if (!modConds.isEmpty()) {
                        curY += 3;
                    }
                }
            }
            for (ModSummary summary : noticeOnly) {
                MutableComponent label = summary.displayName().copy();
                appendDotSuffix(label, summary.impactText(),
                        summary.hasExcludedBaseline() ? JournalTextColors.PROB_PROBABILISTIC : UiTextScheme.PARCHMENT.label());
                UiIcon icon = summary.hasExcludedBaseline()
                        ? UiAtlas.icon(UiAtlas.Icon.HELP) : UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE);
                List<Component> tip = ScenarioControlsView.modNoticeTooltip(summary, cachedAdvanced);
                curY = addSidebarRow(font, "sb_notice_" + summary.modId(), innerX, curY, innerW, 0, 0, false, false,
                        icon, label, UiTextScheme.PARCHMENT.body(), JournalTooltipSpec.of(tip), null);
            }
        }

        return curY + CARD_PAD;
    }

    private int addSidebarSection(Font font, int x, int y, int width, Component title) {
        int curY = y + 2;
        UiRect rect = new UiRect(x, curY, width, font.lineHeight + 5);
        sidebarSections.add(new SidebarSection(rect, title));
        return rect.bottom() + 4;
    }

    private int addSidebarConditionRow(Font font, Row row, SimulationOptions options,
                                       List<String> enabled, Set<String> disabled, Environment env,
                                       int x, int y, int width, int indent,
                                       int guideX, boolean hasGuide, boolean lastChild) {
        ConditionOption condition = row.condition();
        if (condition == null) {
            return y;
        }
        boolean active = row.active(disabled);
        boolean conflict = row.conflicts(options, enabled, disabled, env);
        UiIcon icon = row.displayIcon(enabled, disabled, conflict);
        int color = conflict ? UiTextScheme.PARCHMENT.hint() : row.nameColor(enabled, disabled);
        UiAction action = conflict || !active ? null
                : () -> JournalClientConnection.scenario().toggleCondition(tableId, condition.id());
        Component label = row.styledLabel(enabled, disabled, conflict);
        JournalTooltipSpec tip = JournalTooltipSpec.of(row.tooltip(enabled, disabled, conflict));
        return addSidebarRow(font, "sb_cond_" + condition.id(), x, y, width, indent, guideX, hasGuide, lastChild,
                icon, label, color, tip, action);
    }

    private int addSidebarRow(Font font, String id, int x, int y, int width, int indent,
                              int guideX, boolean hasGuide, boolean lastChild,
                              @Nullable UiIcon icon, Component text, int color,
                              @Nullable JournalTooltipSpec tooltip, @Nullable UiAction action) {
        int iconReserve = icon == null ? 0 : 13;
        int textW = Math.max(30, width - indent - iconReserve - 4);
        List<FormattedCharSequence> lines = font.split(text, textW);
        int rowH = Math.max(13, lines.size() * (font.lineHeight + 1) + 3);
        UiRect rect = new UiRect(x + indent, y, Math.max(20, width - indent), rowH);
        sidebarRows.add(new SidebarRow(id, rect, icon, guideX, hasGuide, lastChild, lines, color, action != null));
        registerHotspot(id, rect, tooltip, action);
        return y + rowH + 1;
    }

    private int buildBranchArea(Font font, ScenarioTableSnapshot snapshot, SimulationOptions options,
                                int x, int width) {
        CatalogTableDto structure = snapshot.structure();
        var choice = snapshot.choice();
        Set<String> disabled = Set.copyOf(choice.disabledMods());
        var effective = options.controls().resolve(choice.conditions(), choice.disabledMods(), choice.params()).orElseThrow();
        SimulationInput input = new SimulationInput(
                effective.enabledConditions(), effective.disabledMods(), choice.params(), choice.environment());
        Selection world = options.worldSelection(input);

        Map<GroupKey, List<ScenarioBranch>> groupedBranches = new LinkedHashMap<>();
        Map<GroupKey, Group> groupMeta = new LinkedHashMap<>();
        for (ScenarioBranch branch : snapshot.descriptor().branches()) {
            List<LootConditionInfo> visibleConds = visibleBranchConditions(branch.conditions());
            List<LootConditionInfo> visibleExtras = visibleBranchConditions(branch.requirements());
            if (!hasScenarioThreshold(branch, visibleConds, visibleExtras)) {
                continue;
            }
            GroupKey key = new GroupKey(
                    visibleConds.stream().map(ScenarioLightboxContent::conditionDisplayKey).toList(),
                    visibleExtras.stream().map(ScenarioLightboxContent::conditionDisplayKey).toList(),
                    branch.luck(), branch.uncertain(), branch.sourceKey());
            groupMeta.computeIfAbsent(key, ignored -> new Group(visibleConds, visibleExtras,
                    branch.luck(), branch.uncertain(), branch.injectionSource()));
            groupedBranches.computeIfAbsent(key, ignored -> new ArrayList<>()).add(branch);
        }

        if (groupedBranches.isEmpty()) {
            emptyBannerRect = new UiRect(x, PAD, width, 64);
            emptyBannerMessage = ScenarioSession.text("conditions.all_unconditional");
            return PAD + 64;
        }

        List<EvaluatedGroup> allGroups = new ArrayList<>(groupedBranches.size());
        int countAvailable = 0;
        int countBlocked = 0;
        int countUncertain = 0;
        int countExcluded = 0;
        int ordinal = 0;
        for (var entry : groupedBranches.entrySet()) {
            Group group = groupMeta.get(entry.getKey());
            List<ScenarioBranch> branches = entry.getValue();
            BranchStatus status = ScenarioConditionEvaluator.evaluateBranch(branches.getFirst(), input, world);
            BranchKind kind = disabled.contains(branches.getFirst().sourceKey())
                    ? BranchKind.EXCLUDED : BranchKind.from(status, group.uncertain());
            EvaluatedGroup evaluated = new EvaluatedGroup(++ordinal, group, branches, status, kind);
            allGroups.add(evaluated);
            switch (kind.bucket()) {
                case AVAILABLE -> countAvailable++;
                case BLOCKED -> countBlocked++;
                case UNCERTAIN -> countUncertain++;
                case EXCLUDED -> countExcluded++;
                case ALL -> {
                }
            }
        }

        // 若当前选中过滤桶计数归零，自动复位为 ALL 避免空屏困惑
        if ((activeFilter == FilterBucket.AVAILABLE && countAvailable == 0)
                || (activeFilter == FilterBucket.BLOCKED && countBlocked == 0)
                || (activeFilter == FilterBucket.UNCERTAIN && countUncertain == 0)
                || (activeFilter == FilterBucket.EXCLUDED && countExcluded == 0)) {
            activeFilter = FilterBucket.ALL;
        }

        // 1. 顶部状态筛选胶囊条
        int curY = layoutFilterBar(font, x, width, allGroups.size(),
                countAvailable, countBlocked, countUncertain, countExcluded);

        List<EvaluatedGroup> visible = allGroups.stream()
                .filter(g -> activeFilter == FilterBucket.ALL || g.kind().bucket() == activeFilter)
                .toList();
        if (visible.isEmpty()) {
            emptyBannerRect = new UiRect(x, curY, width, 56);
            emptyBannerMessage = ScenarioSession.text("conditions.all_unconditional");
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
            BranchCard card = layoutBranchCard(font, snapshot, input, world, evaluated, cardX, cardY, colW);
            branchCards.add(card);
            colBottoms[col] = card.rect().bottom() + CARD_GAP;
        }

        int maxBottom = curY;
        for (int bottom : colBottoms) {
            maxBottom = Math.max(maxBottom, bottom);
        }
        return maxBottom;
    }

    private int layoutFilterBar(Font font, int x, int width, int total,
                                int available, int blocked, int uncertain, int excluded) {
        record PillSpec(FilterBucket bucket, @Nullable UiIcon icon, Component text, int color,
                        int selectedBorder, UiNineSlice slice, @Nullable Component hint) {
        }
        List<PillSpec> specs = new ArrayList<>();
        specs.add(new PillSpec(FilterBucket.ALL, null,
                Component.translatable(KEY_PREFIX + "lightbox.filter_all", total),
                UiTextScheme.PARCHMENT.title(), JournalPalette.BORDER_WARM, ScenarioAtlas.CARD, null));
        if (available > 0) {
            specs.add(new PillSpec(FilterBucket.AVAILABLE, UiAtlas.icon(UiAtlas.Icon.ENABLED),
                    ScenarioSession.text("branches.available", available),
                    JournalTextColors.COMPLETED, STRIPE_AVAILABLE, UiAtlas.SECTION_PILL_AVAILABLE,
                    ScenarioSession.text("branches.available_hint")));
        }
        if (blocked > 0) {
            specs.add(new PillSpec(FilterBucket.BLOCKED, UiAtlas.STATUS_BLOCKED,
                    ScenarioSession.text("branches.blocked", blocked),
                    JournalTextColors.SEVERE, STRIPE_BLOCKED, UiAtlas.SECTION_PILL_BLOCKED,
                    ScenarioSession.text("branches.blocked_hint")));
        }
        if (uncertain > 0) {
            specs.add(new PillSpec(FilterBucket.UNCERTAIN, UiAtlas.icon(UiAtlas.Icon.HELP),
                    ScenarioSession.text("branches.uncertain", uncertain),
                    JournalTextColors.PROB_UNKNOWN, JournalPalette.BORDER_WARM, UiAtlas.STAT_PILL_SUBTLE,
                    ScenarioSession.text("branches.uncertain_hint")));
        }
        if (excluded > 0) {
            specs.add(new PillSpec(FilterBucket.EXCLUDED, UiAtlas.icon(UiAtlas.Icon.HIDE_LOCKED),
                    ScenarioSession.text("branches.excluded", excluded),
                    UiTextScheme.PARCHMENT.hint(), JournalPalette.BORDER_WARM, UiAtlas.STAT_PILL_SUBTLE,
                    ScenarioSession.text("branches.excluded_hint")));
        }

        int curX = x;
        int curY = PAD;
        int pillH = 16;
        for (PillSpec spec : specs) {
            int iconW = spec.icon() == null ? 0 : 13;
            int pillW = Math.min(width, 12 + iconW + font.width(spec.text()));
            if (curX > x && curX + pillW > x + width) {
                curX = x;
                curY += pillH + 4;
            }
            UiRect rect = new UiRect(curX, curY, pillW, pillH);
            boolean selected = activeFilter == spec.bucket();
            String id = "filter_" + spec.bucket().name();
            filterPills.add(new MiniButton(id, rect, spec.icon(),
                    Component.literal(ScenarioLabel.clipWithEllipsis(font, spec.text().getString(), pillW - 10 - iconW)),
                    false, true, selected, spec.color(), spec.selectedBorder(), spec.slice()));
            JournalTooltipSpec tip = spec.hint() == null ? null
                    : JournalTooltipSpec.of(List.of(spec.hint().copy().withStyle(TooltipBuilder.LABEL)));
            registerHotspot(id, rect, tip, () -> {
                if (activeFilter != spec.bucket()) {
                    activeFilter = spec.bucket();
                    invalidateBoard();
                }
            });
            curX += pillW + 4;
        }
        return curY + pillH + 7;
    }

    private BranchCard layoutBranchCard(Font font, ScenarioTableSnapshot snapshot, SimulationInput input,
                                        Selection world, EvaluatedGroup evaluated, int x, int y, int width) {
        Group group = evaluated.group();
        BranchKind kind = evaluated.kind();
        int innerX = x + STRIPE_W + CARD_PAD;
        int innerW = width - STRIPE_W - CARD_PAD * 2;
        int curY = y + CARD_PAD;

        List<CardLine> lines = new ArrayList<>();
        UiIcon headIcon = null;
        List<FormattedCharSequence> headLines = null;
        int headColor = UiTextScheme.PARCHMENT.title();
        int headDividerY = -1;

        int constraints = constraintCount(group);
        boolean collapsibleSingle = kind != BranchKind.EXCLUDED && isSingleCollapsibleBranch(group, constraints);
        if (!collapsibleSingle) {
            headIcon = kind.icon;
            MutableComponent title = summarizeGroup(group, evaluated.ordinal(), constraints);
            if (kind == BranchKind.TRIGGERABLE || kind == BranchKind.EXCLUDED) {
                appendDotSuffix(title, ScenarioSession.text(kind.labelKey),
                        kind == BranchKind.TRIGGERABLE ? JournalTextColors.PROB_PROBABILISTIC : UiTextScheme.PARCHMENT.hint());
            }
            headLines = font.split(title, Math.max(24, innerW - 13));
            curY += Math.max(11, headLines.size() * (font.lineHeight + 1)) + 3;
            headDividerY = curY;
            curY += 5;
        }

        // 条件明细（穿透所有通用包装节点，可编辑条件保留点击开关）
        int lineIdx = 0;
        for (LootConditionInfo cond : group.conditions()) {
            curY = appendCardCondition(font, evaluated.ordinal(), lineIdx++, cond, input, world,
                    kind != BranchKind.EXCLUDED, innerX, curY, innerW, lines);
        }
        for (LootConditionInfo extra : group.extras()) {
            ConditionTree.Truth truth = ScenarioConditionEvaluator.evaluate(extra, input, world);
            curY = appendCardGenericNode(font, evaluated.ordinal(), lineIdx++, extra, truth, true,
                    innerX, curY, innerW, 0, 0, false, false, lines);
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
            String slotId = "card_" + evaluated.ordinal() + "_" + dedupKey;
            var target = snapshot.target(branch.kind(), branch.target());

            if (!target.visible()) {
                // 未发现目标严格防剧透
                slots.add(new CandidateSlot(slotId, slotRect, null, UiAtlas.UNKNOWN_ITEM, false));
                registerHotspot(slotId, slotRect, JournalTooltipSpec.of(List.of(
                        ScenarioSession.text("conditions.undiscovered").copy().withStyle(TooltipBuilder.LABEL),
                        Component.translatable(KEY_PREFIX + "tooltip.undiscovered_hint").withStyle(TooltipBuilder.HINT))),
                        null);
            } else if ("item".equals(branch.kind())) {
                var signature = LootResultSignature.fromStoredKey(branch.target());
                if (signature == null) {
                    continue;
                }
                ItemStack stack = signature.createPreviewStack();
                ItemGridPanel.TooltipData richData = itemLookup.apply(branch.target());
                JournalTooltipSpec tip;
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
                    tip = JournalTooltipSpec.of(List.of(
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
                JournalTooltipSpec tip = JournalTooltipSpec.of(List.of(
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
        return new BranchCard(rect, kind.stripeColor, headIcon, headLines, headColor, headDividerY, slotDividerY, lines, slots);
    }

    private int appendCardCondition(Font font, int ordinal, int idx, LootConditionInfo condition,
                                    SimulationInput input, Selection world, boolean interactiveAllowed,
                                    int x, int y, int width, List<CardLine> out) {
        if (interactiveAllowed && ConditionTree.kind(condition) == ConditionTree.Kind.LEAF
                && condition.semantics() instanceof ConditionSemantics.Controlled controlled && !controlled.explicit()
                && ConditionIdentity.isStable(condition)) {
            String key = condition.identity().key();
            boolean met = input.enabledConditions().contains(key);
            Component label = ScenarioLabel.shortConditionLabel(condition);
            int textW = Math.max(24, width - 13);
            List<FormattedCharSequence> lines = font.split(Component.literal(label.getString()), textW);
            int h = Math.max(11, lines.size() * (font.lineHeight + 1));
            UiRect rect = new UiRect(x, y, Math.max(20, width), h);
            String id = "bc_" + ordinal + "_" + idx + "_" + key;
            UiIcon icon = UiAtlas.icon(met ? UiAtlas.Icon.CHECKBOX_CHECKED : UiAtlas.Icon.CHECKBOX_UNCHECKED);
            int color = met ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE;
            out.add(new CardLine(id, rect, icon, 0, false, false, lines, color, true));
            registerHotspot(id, rect, JournalTooltipSpec.of(ScenarioLabel.conditionTooltipLines(condition, met)),
                    () -> JournalClientConnection.scenario().toggleCondition(tableId, key));
            return y + h + 3;
        }
        ConditionTree.Truth truth = ScenarioConditionEvaluator.evaluate(condition, input, world);
        return appendCardGenericNode(font, ordinal, idx, condition, truth, false, x, y, width, 0, 0, false, false, out);
    }

    private int appendCardGenericNode(Font font, int ordinal, int idx, ConditionPresentation condition,
                                      ConditionTree.Truth truth, boolean secondary,
                                      int x, int y, int width, int indent,
                                      int guideX, boolean hasGuide, boolean lastChild, List<CardLine> out) {
        // 透明穿透 location_check / world_source 等通用包装容器，直接呈现玩家可理解的子条件
        if (ProbabilityFormat.isGenericWrapper(condition)) {
            List<? extends ConditionPresentation> children = condition.displayChildren();
            ConditionTree.Truth childTruth = children.size() == 1 ? truth : ConditionTree.Truth.UNKNOWN;
            int curY = y;
            for (int c = 0; c < children.size(); c++) {
                curY = appendCardGenericNode(font, ordinal, idx * 10 + c, children.get(c), childTruth,
                        secondary, x, curY, width, indent, guideX, hasGuide, lastChild && c == children.size() - 1, out);
            }
            return curY;
        }

        boolean uncertain = condition.metadata().containsKey(LootConditionHandlers.FIDELITY_METADATA_KEY);
        ConditionTree.Truth effectiveTruth = uncertain ? ConditionTree.Truth.UNKNOWN : truth;
        UiIcon icon = readOnlyTruthIcon(effectiveTruth);
        Component display = ScenarioLabel.conditionText(condition);
        int textW = Math.max(24, width - indent - 13);
        List<FormattedCharSequence> lines = font.split(display, textW);
        int h = Math.max(11, lines.size() * (font.lineHeight + 1));
        UiRect rect = new UiRect(x + indent, y, Math.max(20, width - indent), h);
        String id = "bg_" + ordinal + "_" + idx + "_" + indent;
        int color = truth == ConditionTree.Truth.FALSE ? JournalTextColors.SEVERE
                : truth == ConditionTree.Truth.TRUE && !secondary ? JournalTextColors.COMPLETED
                : secondary ? UiTextScheme.PARCHMENT.label() : UiTextScheme.PARCHMENT.body();
        out.add(new CardLine(id, rect, icon, guideX, hasGuide, lastChild, lines, color, false));

        List<Component> tipLines = new ArrayList<>();
        Component statusText = switch (effectiveTruth) {
            case TRUE -> ScenarioSession.text("branch.met");
            case FALSE -> ScenarioSession.text("branch.unmet");
            case UNKNOWN -> uncertain
                    ? ScenarioSession.text("conditions." + condition.metadata().get(LootConditionHandlers.FIDELITY_METADATA_KEY))
                    : ScenarioSession.text("branch.uncertain");
        };
        ChatFormatting statusStyle = switch (effectiveTruth) {
            case TRUE -> TooltipBuilder.POSITIVE;
            case FALSE -> TooltipBuilder.NEGATIVE;
            case UNKNOWN -> uncertain ? TooltipBuilder.NEGATIVE : TooltipBuilder.LABEL;
        };
        tipLines.add(statusText.copy().withStyle(statusStyle));
        Component fullDesc = ScenarioLabel.displayDescription(condition);
        if (!fullDesc.getString().equals(ScenarioLabel.plainShortLabel(condition).getString())) {
            tipLines.addAll(ClientTooltipBridge.splitLines(
                    fullDesc.copy().withStyle(TooltipBuilder.BODY), TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
        }
        if (cachedAdvanced) {
            tipLines.add(Component.literal(condition.conditionType().toString()).withStyle(TooltipBuilder.HINT));
        }
        registerHotspot(id, rect, JournalTooltipSpec.of(tipLines), null);

        int curY = y + h + 3;
        List<? extends ConditionPresentation> displayChildren = condition.displayChildren();
        int childGuideX = x + indent + 4;
        for (int c = 0; c < displayChildren.size(); c++) {
            curY = appendCardGenericNode(font, ordinal, idx * 10 + c + 1, displayChildren.get(c),
                    ConditionTree.Truth.UNKNOWN, secondary, x, curY, width, indent + CHILD_INDENT,
                    childGuideX, true, c == displayChildren.size() - 1, out);
        }
        return curY;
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
                    UiTextScheme.PARCHMENT.label(),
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
        out.add(new CardLine(id, rect, icon, 0, false, false, lines, color, false));
        registerHotspot(id, rect, JournalTooltipSpec.of(tip), null);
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
                UiAtlas.STAT_PILL.render(graphics, section.rect());
                graphics.drawString(font, section.title(), section.rect().x() + 6,
                        section.rect().y() + (section.rect().height() - font.lineHeight + 1) / 2,
                        UiTextScheme.PARCHMENT.title(), false);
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

        // 3. 右主区空状态或卡片墙
        if (emptyBannerRect != null && emptyBannerMessage != null) {
            UiAtlas.STAT_PILL_SUBTLE.render(graphics, emptyBannerRect);
            JournalPalette.drawEmptyState(graphics, font, emptyBannerRect, ItemStack.EMPTY, emptyBannerMessage);
            return;
        }

        for (BranchCard card : branchCards) {
            ScenarioAtlas.CARD.render(graphics, card.rect());
            JournalPalette.drawCardAccentStripe(graphics, card.rect(), STRIPE_W, card.stripeColor());

            int innerX = card.rect().x() + STRIPE_W + CARD_PAD;
            int innerRight = card.rect().right() - CARD_PAD;
            if (card.headLines() != null && card.headIcon() != null) {
                int hy = card.rect().y() + CARD_PAD;
                card.headIcon().render(graphics, innerX, hy + (font.lineHeight - 10) / 2);
                for (FormattedCharSequence line : card.headLines()) {
                    graphics.drawString(font, line, innerX + 13, hy, card.headColor(), false);
                    hy += font.lineHeight + 1;
                }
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
            JournalPalette.drawRoundedOutline(graphics, r, btn.selectedBorderColor());
        }
        if (btn.selected()) {
            JournalPalette.drawRoundedOutline(graphics, r, btn.selectedBorderColor());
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
        return Component.literal(ScenarioLabel.clipWithEllipsis(font, compact.getString(), maxWidth));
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
        target.append(Component.literal(" · ").withStyle(style -> style.withColor(UiTextScheme.PARCHMENT.hint())))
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

    private static String conditionDisplayKey(LootConditionInfo condition) {
        if (condition.semantics() instanceof ConditionSemantics.Controlled && ConditionIdentity.isStable(condition)) {
            return "ctrl:" + condition.identity().key();
        }
        String fidelity = condition.metadata().getOrDefault(LootConditionHandlers.FIDELITY_METADATA_KEY, "");
        return "disp:" + condition.description().getString() + "|" + fidelity;
    }

    private static int constraintCount(Group group) {
        int luck = 0;
        if (group.luck().minLuck().isPresent()) luck++;
        if (group.luck().rangeLimited()) luck++;
        if (group.luck().bonusRollsGate().isPresent()) luck++;
        return group.conditions().size() + group.extras().size() + luck;
    }

    private static boolean isSingleCollapsibleBranch(Group group, int constraints) {
        if (!group.source().isEmpty() || constraints != 1) return false;
        return group.conditions().stream().allMatch(c -> c.displayChildren().isEmpty())
                && group.extras().stream().allMatch(c -> c.displayChildren().isEmpty());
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
