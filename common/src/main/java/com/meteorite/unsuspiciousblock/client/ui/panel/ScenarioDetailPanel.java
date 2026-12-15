package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiDocumentView;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiFocusTarget;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputScope;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiDocumentTarget;
import com.meteorite.meteosuikit.api.layout.UiNode;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.text.TextMeasurer;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground.BookLayout;
import com.meteorite.unsuspiciousblock.client.ui.layout.LayoutAware;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.TooltipData;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioPageBuilder.Heading;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModifierRowKey;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.ScenarioAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 场景详情页：顶部总览与快捷控制栏 + 原子环境条件勾选与实时分支/物品状态清单。
 */
public final class ScenarioDetailPanel implements PagePanel, LayoutAware, UiInputContainer {
    private static final int MAX_SAVED_POSITIONS = 512;

    private final JournalOverlays overlays;
    private final UiInputScope scope;
    private final ScenarioPageFocus pageFocus = new ScenarioPageFocus();
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiControl expandButton;
    private final UiControl summary;
    private final UiControl luck;
    private final UiControl enchantments;
    private final UiControl probeButton;
    private final UiControl paramsButton;
    private final UiControl personalBar;
    private final UiControl calculateButton;
    private final List<UiControl> controls;
    private final Map<String, Integer> conditionPositions = new LinkedHashMap<>();

    private BookLayout layout;
    @Nullable
    private ResourceLocation table;
    @Nullable
    private Font measuredFont;
    @Nullable
    private UiDocumentView conditions;
    @Nullable
    private String viewKey;
    private boolean documentDirty = true;
    private Language language;
    private final EnumSet<Heading> folded = EnumSet.of(Heading.SECTION_AVAILABLE, Heading.SECTION_UNCERTAIN);
    private @Nullable ModifierRowKey locatedModifier;
    private List<UiNode> conditionTree = List.of();
    private @Nullable ScenarioTableSnapshot renderedSnapshot;
    private boolean advancedTooltips;
    private BiConsumer<String, String> locateTarget = (kind, target) -> {
    };
    private Runnable viewDrops = () -> {
    };
    private Function<String, @Nullable TooltipData> itemLookup = key -> null;
    private Consumer<SimulationAssistTarget> recommendTarget = target -> {
    };

    /** 场景文档随右页共享书签与网格的输入作用域。 */
    public ScenarioDetailPanel(BookLayout layout, JournalOverlays overlays, UiInputScope scope) {
        this.scope = scope;
        this.layout = layout;
        this.overlays = overlays;
        Font font = Minecraft.getInstance().font;
        UiRect unlaid = new UiRect(0, 0, 0, 0);
        expandButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, UiAtlas.icon(UiAtlas.Icon.EXPAND), List.of(), null);
        summary = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.LABEL,
                unlaid, font, null, List.of(), null);
        luck = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.LABEL,
                unlaid, font, Component.empty(), null);
        enchantments = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.LABEL,
                unlaid, font, Component.empty(), null);
        summary.setFocusable(false);
        luck.setFocusable(false);
        enchantments.setFocusable(false);
        probeButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, UiAtlas.SYNC_PLAYER, List.of(), null);
        paramsButton = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, UiAtlas.icon(UiAtlas.Icon.PARAMS), List.of(), null);
        personalBar = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, Component.empty(), null);
        calculateButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.PRIMARY,
                unlaid, font, Component.empty(), null);
        controls = List.of(expandButton, summary, luck, enchantments, probeButton, paramsButton, personalBar, calculateButton);
        children.addAll(controls);
    }

    public void setTargetNavigation(BiConsumer<String, String> locate,
                                    Runnable viewDrops,
                                    Function<String, @Nullable TooltipData> itemLookup,
                                    Consumer<SimulationAssistTarget> recommendTarget) {
        this.locateTarget = (kind, target) -> {
            if (overlays.isOpen()) {
                overlays.close();
            }
            locate.accept(kind, target);
        };
        this.viewDrops = viewDrops;
        this.itemLookup = itemLookup;
        this.recommendTarget = recommendTarget;
    }

    @Override
    public void applyLayout(BookLayout layout) {
        saveCurrentPosition();
        this.layout = layout;
        documentDirty = true;
    }

    public void setTable(@Nullable ResourceLocation value) {
        if (Objects.equals(table, value)) {
            return;
        }
        saveCurrentPosition();
        table = value;
        folded.clear();
        folded.add(Heading.SECTION_AVAILABLE);
        folded.add(Heading.SECTION_UNCERTAIN);
        viewKey = null;
        documentDirty = true;
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        return UiInputContainer.super.hitTest(x, y);
    }

    @Override
    public UiChildren<UiInputTarget> inputChildren() {
        return children;
    }

    @Override
    public void addFocusTargets(Consumer<UiFocusTarget> out) {
        controls.forEach(out);
        pageFocus.addTargets(out);
    }

    @Override
    public long focusRevision() {
        return children.focusRevision() * 31 + pageFocus.revision();
    }

    @Override
    public boolean hasFocus() {
        return pageFocus.hasFocus() || children.hasFocus();
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        return pageFocus.keyPressed(key) || children.keyPressed(key, scan, modifiers);
    }

    @Override
    public void prepareUi() {
        sync(Minecraft.getInstance().font);
    }

    @Override
    public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
    }

    @Override
    public void renderControls(GuiGraphics graphics, Font font, UiPointer pointer) {
        if (summary.isVisible()) {
            UiRect sb = summary.bounds();
            JournalPalette.drawSlot(graphics, sb.x(), sb.y(), sb.width(), pointer.contains(sb));
        }
        if (luck.isVisible()) {
            UiRect lb = luck.bounds();
            JournalPalette.drawStatPill(graphics, lb.x(), lb.y(), lb.width(), lb.height(), pointer.contains(lb));
        }
        if (enchantments.isVisible()) {
            UiRect eb = enchantments.bounds();
            JournalPalette.drawStatPill(graphics, eb.x(), eb.y(), eb.width(), eb.height(), pointer.contains(eb));
        }
        for (UiControl control : controls) {
            control.render(graphics, font, pointer);
        }
        if (conditions != null) {
            UiRect inner = conditions.bounds();
            ScenarioAtlas.PANEL.render(graphics, new UiRect(inner.x() - 6, inner.y() - 6, inner.width() + 12, inner.height() + 12));
            conditions.render(graphics, font, pointer);
        }
    }

    @Override
    public boolean containsMouse(double x, double y) {
        return PagePanel.containsPageBounds(x, y,
                layout.rightPageX(), layout.rightPageY(),
                layout.rightPageRight(), layout.rightPageBottom());
    }

    @Override
    public int pageCount() {
        return 1;
    }

    @Override
    public int getPage() {
        return 0;
    }

    @Override
    public void setPage(int page) {
    }

    @Override
    public void changePage(int delta) {
    }

    /** 按实际渲染行的载荷定位，避免翻译和同名来源影响导航。 */
    public void openModifiers() {
        locatedModifier = null;
        revealRow(ScenarioPageBuilder.Heading.SECTION_MODIFIERS);
    }

    /** 网格徽标只定位联动行，保持玩家的场景选择。 */
    public void focusModifier(@Nullable String owner) {
        if (owner == null || owner.isBlank()) {
            locatedModifier = null;
            sync(Minecraft.getInstance().font);
            ensureConditionView(Minecraft.getInstance().font).setOffset(0);
            return;
        }
        var target = new ModifierRowKey(owner);
        locatedModifier = revealRow(target) ? target : null;
    }

    private boolean revealRow(Object target) {
        sync(Minecraft.getInstance().font);
        scope.refreshFocus();
        if (pageFocus.locate(target)) return true;
        locatedModifier = null;
        Minecraft.getInstance().gui.setOverlayMessage(ScenarioSession.text("modifiers.missing"), false);
        return false;
    }

    private void sync(Font font) {
        ScenarioSession session = JournalClientConnection.scenario();
        UiDocumentView conditionView = ensureConditionView(font);
        ScenarioTableSnapshot snapshot = session.snapshot(table);
        Language nextLanguage = Language.getInstance();
        boolean showAdvanced = Minecraft.getInstance().options.advancedItemTooltips;
        if (!documentDirty && renderedSnapshot == snapshot && language == nextLanguage && advancedTooltips == showAdvanced) {
            return;
        }

        String nextViewKey = table == null ? null : table.toString();
        boolean sameTable = nextViewKey != null && nextViewKey.equals(viewKey);
        int previousOffset = sameTable && renderedSnapshot != null
                ? conditionView.offset() : conditionPositions.getOrDefault(nextViewKey, 0);
        if (!sameTable || snapshot == null) {
            locatedModifier = null;
            saveCurrentPosition();
        }
        if (language != nextLanguage) {
            conditionView.invalidateLayout();
        }
        language = nextLanguage;
        viewKey = nextViewKey;
        renderedSnapshot = snapshot;
        advancedTooltips = showAdvanced;
        documentDirty = false;

        SimulationOptions options = snapshot == null ? null : snapshot.descriptor().options();
        if (snapshot == null || options == null) {
            layoutPanel(false, false, conditionView);
            configureUnavailable(font, conditionView);
        } else {
            ItemStack toolStack = new ItemStack(BuiltInRegistries.ITEM.get(snapshot.choice().params().toolId()));
            boolean showTool = options.toolSelectionAllowed() || !toolStack.isEmpty();
            boolean showEnchantments = !options.enchantments().isEmpty()
                    || !snapshot.choice().params().toolEnchantments().isEmpty();
            layoutPanel(showTool, showEnchantments, conditionView);
            configureAvailable(font, conditionView, snapshot, options, showTool, showEnchantments, toolStack);
        }
        if (snapshot != null) {
            conditionView.setOffset(previousOffset);
        }
        pageFocus.update(conditionView, conditionTree, sameTable);
    }

    private UiDocumentView ensureConditionView(Font font) {
        if (conditions != null && measuredFont == font) {
            return conditions;
        }
        saveCurrentPosition();
        if (conditions != null) {
            children.remove(conditions);
        }
        UiDocumentView view = new UiDocumentView(TextMeasurer.of(font), () -> UnsuspiciousUiTheme.PARCHMENT,
                ScenarioSession.text("conditions.heading"));
        view.setBackground(this::renderConditionBackground);
        children.add(view);
        conditions = view;
        measuredFont = font;
        viewKey = null;
        documentDirty = true;
        return view;
    }

    private void layoutPanel(boolean showTool, boolean showEnchantments, UiDocumentView conditionView) {
        int x = layout.rightPageX() + 4;
        int y = layout.rightPageY();
        int width = layout.rightPageWidth() - 8;
        int headerY = y + 2;
        int iconSize = 16;
        int iconGap = 2;
        int actionWidth = iconSize * 3 + iconGap * 2;
        int actionX = x + Math.max(0, width - actionWidth);
        int readoutX;
        if (showTool) {
            summary.setBounds(x, headerY, 18, 18);
            readoutX = x + 21;
        } else {
            summary.setBounds(0, 0, 0, 0);
            readoutX = x;
        }
        int readoutAreaWidth = Math.max(0, actionX - readoutX - 3);
        if (showEnchantments) {
            int pillGap = 3;
            int luckWidth = Math.max(0, (readoutAreaWidth - pillGap) / 2);
            int enchWidth = Math.max(0, readoutAreaWidth - pillGap - luckWidth);
            luck.setBounds(readoutX, headerY + 1, luckWidth, 16);
            enchantments.setBounds(readoutX + luckWidth + pillGap, headerY + 1, enchWidth, 16);
        } else {
            luck.setBounds(readoutX, headerY + 1, readoutAreaWidth, 16);
            enchantments.setBounds(0, 0, 0, 0);
        }
        probeButton.setBounds(actionX, headerY + 1, iconSize, iconSize);
        paramsButton.setBounds(actionX + iconSize + iconGap, headerY + 1, iconSize, iconSize);
        expandButton.setBounds(actionX + (iconSize + iconGap) * 2, headerY + 1, iconSize, iconSize);
        int barTop = y + 23;
        personalBar.setBounds(x, barTop, width, 16);
        boolean showPersonal = JournalClientConnection.scenario().personal(table) != null;
        int calculateTop = showPersonal ? barTop + PersonalScenarioBar.ROW_STEP : barTop;
        calculateButton.setBounds(x, calculateTop, width, 16);
        int panelTop = calculateTop + 20;
        int contentHeight = Math.max(1, layout.rightPageBottom() - 8 - panelTop);
        conditionView.setBounds(x + 6, panelTop + 6, Math.max(0, width - 12), Math.max(0, contentHeight - 12));
    }

    private void configureUnavailable(Font font, UiDocumentView conditionView) {
        conditionTree = List.of(new UiNode.Row(ScenarioSession.text("unavailable"),
                UnsuspiciousUiTheme.PARCHMENT.textScheme().label()));
        conditionView.setContent(conditionTree);
        for (UiControl control : controls) {
            control.configure(font, Component.empty(), UnsuspiciousUiTheme.PARCHMENT.textScheme().body(), null, List.of(), null);
            control.setVisible(false);
        }
    }

    private void configureAvailable(Font font, UiDocumentView conditionView, ScenarioTableSnapshot snapshot,
                                    SimulationOptions options, boolean showTool, boolean showEnchantments,
                                    ItemStack toolStack) {
        var structure = snapshot.structure();
        ResourceLocation currentTable = structure.id();
        var choice = snapshot.choice();
        var params = choice.params();
        for (UiControl control : controls) {
            control.setVisible(true);
        }

        var session = JournalClientConnection.scenario();
        var personal = session.personal(currentTable);
        personalBar.setVisible(personal != null);
        if (personal != null) {
            PersonalScenarioBar.configure(personalBar, font, session, personal, advancedTooltips);
        }

        Consumer<ModifierRowKey> inspectSource = key -> ScenarioExpandedOverlay.openScenario(
                overlays, currentTable, structure.displayName(), locateTarget, viewDrops, itemLookup, key);
        UiAction expand = () -> inspectSource.accept(locatedModifier);
        var sections = new ScenarioPageBuilder.Sections(folded, this::toggleSection, expand, inspectSource);
        conditionTree = ScenarioPageBuilder.buildConditions(snapshot, options,
                () -> JournalClientConnection.scenario().clearNotes(),
                () -> JournalClientConnection.scenario().resetControls(currentTable),
                conditionId -> JournalClientConnection.scenario().toggleCondition(currentTable, conditionId),
                source -> JournalClientConnection.scenario().toggleMod(currentTable, source),
                environment -> JournalClientConnection.scenario().selectEnvironment(currentTable, environment),
                (group, option) -> JournalClientConnection.scenario().selectGroup(currentTable, group, option),
                locateTarget, recommendTarget, sections);
        conditionView.setContent(conditionTree);

        UiAction openParams = () -> overlays.open(new ScenarioParamsOverlay(overlays, currentTable, choice.conditions(),
                options, params));

        summary.setVisible(showTool);
        if (showTool) {
            ResourceLocation toolId = params.toolId();
            Component toolName = Component.literal(toolId.toString());
            for (var tool : options.tools()) {
                if (tool.id().equals(toolId)) {
                    toolName = tool.displayName();
                    break;
                }
            }
            UiIcon toolIcon = toolStack.isEmpty() ? UiAtlas.icon(UiAtlas.Icon.PARAMS) : new UiIcon.Item(toolStack);
            List<Component> summaryTooltip = List.of(
                    toolName.copy().withStyle(TooltipBuilder.BODY),
                    ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT)
            );
            UiControls.configureIcon(summary, font, toolIcon, summaryTooltip, openParams);
            summary.setTextColor(JournalTextColors.NAME);
            summary.setAccessibleName(toolName);
        }

        List<Component> luckTooltip = List.of(
                ScenarioSession.text("params.luck_description").copy().withStyle(TooltipBuilder.LABEL),
                ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT)
        );
        configureValue(font, luck, UiAtlas.LUCK_ICON, "params.luck_short",
                ProbabilityFormat.formatLuck(params.luck()), luckTooltip, openParams);

        enchantments.setVisible(showEnchantments);
        if (showEnchantments) {
            List<Component> enchTooltip = new ArrayList<>();
            if (params.toolEnchantments().isEmpty()) {
                enchTooltip.add(ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT));
            } else {
                params.toolEnchantments().forEach((id, level) -> enchTooltip.add(
                        ScenarioSession.text("params.enchant_level",
                                ScenarioParamsOverlay.enchantmentName(id), level).copy().withStyle(TooltipBuilder.ACCENT)));
                enchTooltip.add(ScenarioSession.text("params.readonly_hint").copy().withStyle(TooltipBuilder.HINT));
            }
            configureValue(font, enchantments, null, "params.enchantments_short",
                    Integer.toString(params.toolEnchantments().size()), List.copyOf(enchTooltip), openParams);
        }

        List<Component> probeTooltip = List.of(
                ScenarioSession.text("probe.button").copy().withStyle(TooltipBuilder.TITLE),
                ScenarioSession.text("probe.hint").copy().withStyle(TooltipBuilder.LABEL)
        );
        UiControls.configureIcon(probeButton, font, UiAtlas.SYNC_PLAYER,
                probeTooltip,
                () -> JournalClientConnection.scenario().requestPlayerProbe(currentTable));
        probeButton.setAccessibleName(ScenarioSession.text("probe.button"));
        probeButton.setEnabled(!JournalClientConnection.scenario().assistPending());

        List<Component> paramsTooltip = List.of(
                ScenarioSession.text("params.title").copy().withStyle(TooltipBuilder.TITLE),
                ScenarioSession.text("params.tooltip_open").copy().withStyle(TooltipBuilder.LABEL)
        );
        UiControls.configureIcon(paramsButton, font, UiAtlas.icon(UiAtlas.Icon.PARAMS),
                paramsTooltip, openParams);
        paramsButton.setAccessibleName(ScenarioSession.text("params.title"));

        configureCalculateButton(font, snapshot);

        List<Component> expandTooltip = List.of(
                ScenarioSession.text("frame.expand").copy().withStyle(TooltipBuilder.TITLE),
                ScenarioSession.text("frame.expand_hint").copy().withStyle(TooltipBuilder.LABEL)
        );
        UiControls.configureIcon(expandButton, font, UiAtlas.icon(UiAtlas.Icon.EXPAND),
                expandTooltip, expand);
        expandButton.setAccessibleName(ScenarioSession.text("frame.expand"));
    }

    private void toggleSection(Heading section) {
        if (!folded.remove(section)) {
            folded.add(section);
        }
        documentDirty = true;
    }

    private void configureCalculateButton(Font font, ScenarioTableSnapshot snapshot) {
        var status = snapshot.status();
        boolean cached = status == ScenarioSession.Status.CACHED;
        boolean canCalculate = status.canCalculate();
        var tooltip = ScenarioControlsView.calculationTooltip(snapshot.calculation());
        UiAction action = cached ? () -> viewDrops.run()
                : () -> JournalClientConnection.scenario().request(snapshot.structure().id(), true);
        calculateButton.configure(font, ScenarioSession.text(status.actionKey()), UiAtlas.statusBadge(status), tooltip, action);
        calculateButton.setEnabled(cached || canCalculate);
    }

    private void configureValue(Font font, UiControl control, @Nullable UiIcon icon, String key, String value,
                                List<Component> tooltip, @Nullable UiAction action) {
        Component full = ScenarioSession.text(key, value);
        int iconReserve = icon == null ? 0 : icon.width() + 4;
        Component label = font.width(full) <= control.bounds().width() - 4 - iconReserve
                ? full : Component.literal(value);
        control.configure(font, label, icon, tooltip, action);
    }

    private void renderConditionBackground(GuiGraphics graphics, UiDocumentTarget target, boolean selected) {
        UiRect rect = target.contentBounds();
        Object payload = target.hit().payload();
        selected |= pageFocus.highlights(target);
        if (payload instanceof ScenarioPageBuilder.Heading heading) {
            UiNineSlice pill = switch (heading) {
                case SECTION_NEUTRAL, SECTION_MODIFIERS -> UiAtlas.STAT_PILL;
                case SECTION_AVAILABLE -> UiAtlas.SECTION_PILL_AVAILABLE;
                case SECTION_BLOCKED -> UiAtlas.SECTION_PILL_BLOCKED;
                case SECTION_UNCERTAIN, SECTION_EXCLUDED -> UiAtlas.STAT_PILL_SUBTLE;
                case ENTRY -> null;
            };
            if (pill != null) {
                int expandLeft = Math.min(2, rect.x());
                pill.render(graphics, new UiRect(rect.x() - expandLeft, rect.y(),
                        rect.width() + expandLeft + 2, rect.height()));
            }
        } else if (payload instanceof ScenarioBranch) {
            // 为条件树中的候选掉落物与子表图标绘制内凹物品插槽框
            JournalPalette.drawSlot(graphics, rect.x() - 1, rect.y() - 1, Math.max(rect.width(), rect.height()) + 2, selected);
        }
        if (selected && !(payload instanceof ScenarioBranch)
                || !pageFocus.hasVisibleFocus() && locatedModifier != null && locatedModifier.equals(payload)) {
            ScenarioAtlas.SELECTED.render(graphics, rect);
        }
    }

    private void saveCurrentPosition() {
        if (viewKey == null || conditions == null || renderedSnapshot == null) {
            return;
        }
        remember(conditionPositions, viewKey, conditions.offset());
    }

    private static void remember(Map<String, Integer> positions, String key, int offset) {
        positions.put(key, offset);
        while (positions.size() > MAX_SAVED_POSITIONS) {
            positions.remove(positions.keySet().iterator().next());
        }
    }

    /**
     * 按表捕获条件正文位置，供宿主阅读快照统一持有。
     */
    public Map<String, Integer> captureConditionOffsets() {
        saveCurrentPosition();
        return new LinkedHashMap<>(conditionPositions);
    }

    /**
     * 恢复有界位置表，正文重建后由实际视口钳制偏移。
     */
    public void restoreConditionOffsets(Map<String, Integer> offsets) {
        if (conditionPositions.equals(offsets)) return;
        conditionPositions.clear();
        offsets.forEach((key, value) -> remember(conditionPositions, key, Math.max(0, value)));
        viewKey = null;
        documentDirty = true;
    }
}
