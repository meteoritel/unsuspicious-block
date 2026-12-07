package com.meteorite.unsuspiciousblock.client.ui.overlay;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiOverlay;
import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.control.UiWidgetRow;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiLinearLayout;
import com.meteorite.meteosuikit.api.number.UiNumberField;
import com.meteorite.meteosuikit.api.number.UiNumberPolicy;
import com.meteorite.meteosuikit.api.number.UiScalarSlider;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiLayer;
import com.meteorite.meteosuikit.api.render.UiPixelShapes;
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiSliderRole;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.ScenarioAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ToolOption;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** 编辑模拟幸运与表签发的装备选项，确认时提交或回传场景参数。 */
public final class ScenarioParamsOverlay implements JournalOverlays.Surface, UiInputContainer {
    private static final List<Integer> LUCK_PRESETS = List.of(0, 1, 2, 3);
    private static final int LUCK_ONLY_WIDTH = 280;
    private static final int SINGLE_COLUMN_WIDTH = 300;
    private static final int TWO_COLUMN_WIDTH = 400;
    private static final int MAX_HEIGHT = 268;
    private static final int VIEWPORT_MARGIN = 20;
    private static final int PADDING = 8;
    private static final int COLUMN_GAP = 8;
    private static final int CARD_PADDING = 6;
    private static final int CARD_GAP = 6;
    private static final int SECTION_GAP = 6;
    private static final int HEADING_GAP = 1;
    private static final int HEADER_DIVIDER_GAP = 4;
    private static final int HINT_GAP = 2;
    private static final int STATUS_GAP = 4;
    private static final int FOOTER_GAP = 4;
    private static final int LINE_GAP = 1;
    private static final int STATUS_MAX_LINES = 2;
    private static final int LUCK_HEIGHT = 24;
    private static final int CHIP_HEIGHT = 16;
    private static final int CHIP_GAP = 4;
    private static final int CHIP_PADDING = 6;
    private static final int TOOL_ROW_HEIGHT = 22;
    private static final int FOOTER_BUTTON_HEIGHT = 20;
    private static final int HEADER_BUTTON_HEIGHT = 16;
    private static final int HEADER_BUTTON_PADDING = 4;
    private static final int SUMMARY_HEIGHT = 26;
    private static final int SUMMARY_SLOT = 18;
    private static final int ACCENT_STRIPE_WIDTH = 2;
    private static final UiTextScheme TEXT = UnsuspiciousUiTheme.PARCHMENT.textScheme();

    /** 摘要卡图标缓存键：幸运不参与构栈，拖动滑条时不必重建物品。 */
    private record SummaryKey(ResourceLocation tool, Map<ResourceLocation, Integer> enchantments) {
    }

    private final JournalOverlays owner;
    private final ScenarioSession session;
    private final SimulationOptions options;
    private final ScenarioSession.Draft baseDraft;
    private final @Nullable Consumer<ScenarioParams> onConfirm;
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiLayer layer;
    private final UiControl probeButton;
    private final UiControl primaryButton;
    private final @Nullable UiControl applyOnlyButton;
    private final UiWidgetRow confirmationRow = new UiWidgetRow(CHIP_GAP, UiWidgetRow.Alignment.START);
    private final UiTextInput luckText;
    private final UiNumberField luck;
    private final ScenarioLuckMarkers luckMarkers;
    private final UiWidgetRow presets = new UiWidgetRow(CHIP_GAP, UiWidgetRow.Alignment.START);
    private final UiControl playerPreset;
    private final int fixedPresetsWidth;
    private final @Nullable UiListView<ToolOption> tools;
    private final @Nullable ScenarioEnchantmentEditor enchantments;
    private UiRect bounds = new UiRect(0, 0, 1, 1);
    private UiRect luckCardBounds = new UiRect(0, 0, 0, 0);
    private UiRect summaryBounds = new UiRect(0, 0, 0, 0);
    private int headerDividerY;
    private int luckHintY;
    private int equipmentDividerY;
    private int footerDividerY;
    private int statusTop;
    private @Nullable Component error;
    private List<Component> probeNotes = List.of();
    private @Nullable Runnable cancelProbe;
    private boolean probePending;
    private @Nullable Double playerLuck;
    private boolean discardOnClose;
    private boolean cached;
    private @Nullable SummaryKey summaryKey;
    private @Nullable UiIcon summaryIcon;

    /** 以当前表与最近保留的草稿打开独立参数编辑。 */
    public ScenarioParamsOverlay(JournalOverlays owner, ResourceLocation table, List<String> conditions,
                                 SimulationOptions options, ScenarioParams current) {
        this(owner, options, JournalClientConnection.scenario().editorDraft(table, conditions, current));
    }

    /** 独立编辑参数，应用时提交完整场景草稿。 */
    public ScenarioParamsOverlay(JournalOverlays owner, SimulationOptions options, ScenarioSession.Draft draft) {
        this(owner, options, draft, null);
    }

    /** 以父层草稿打开编辑。提供回调时，确认交回参数，返回结束本层编辑。 */
    public ScenarioParamsOverlay(JournalOverlays owner, SimulationOptions options, ScenarioSession.Draft draft,
                                 @Nullable Consumer<ScenarioParams> onConfirm) {
        this.owner = owner;
        this.options = options;
        this.onConfirm = onConfirm;
        session = JournalClientConnection.scenario();
        baseDraft = draft;
        ScenarioParams current = draft.input().params();
        Font font = Minecraft.getInstance().font;

        UiRect unlaid = new UiRect(0, 0, 0, 0);
        probeButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, text("probe.short"), UiAtlas.SYNC_PLAYER, List.of(text("probe.hint")), this::syncPlayer);
        probeButton.setSkin(UnsuspiciousUiTheme.QUIET_BUTTON_SKIN);
        probeButton.setAccessibleName(text("probe.short"));
        children.add(probeButton);

        luckText = new UiTextInput(() -> UnsuspiciousUiTheme.PARCHMENT, font, text("params.luck"));
        UiScalarSlider slider = new UiScalarSlider(UiNumberPolicy.of(
                LuckGrid.MIN_LUCK, LuckGrid.MAX_LUCK, 1, LuckGrid.SPACING));
        slider.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiSliderRole.COMPACT);
        slider.setLabel(text("params.luck"));
        slider.setFormatter(ignored -> Component.empty());
        slider.setValue(current.luck());
        luck = new UiNumberField(slider, luckText, ScenarioParamsOverlay::parseLuck,
                ProbabilityFormat::formatLuck, () -> error = null, () -> { },
                null, null, new UiNumberField.Metrics(6, 50));
        luck.setInputWidth(56);
        luck.setText(ProbabilityFormat.formatLuck(current.luck()));
        luck.acceptText();
        luckMarkers = new ScenarioLuckMarkers(slider, this::setLuck);
        children.add(luck);
        children.add(luckMarkers);

        int presetsWidth = 0;
        for (int value : LUCK_PRESETS) {
            Component label = Component.literal(value > 0 ? "+" + value : Integer.toString(value));
            Component hint = text("params.luck_short", ProbabilityFormat.formatLuck(value));
            UiControl preset = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                    unlaid, font, label, null, List.of(hint), () -> setLuck(value));
            preset.setSkin(UnsuspiciousUiTheme.QUIET_BUTTON_SKIN);
            int chipWidth = preset.preferredWidth(font, CHIP_PADDING);
            presets.add(preset, UiLinearLayout.Child.fixed(chipWidth));
            presetsWidth += chipWidth + CHIP_GAP;
        }
        fixedPresetsWidth = presetsWidth;
        playerPreset = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, Component.empty(), null);
        playerPreset.setSkin(UnsuspiciousUiTheme.QUIET_BUTTON_SKIN);
        playerPreset.setVisible(false);
        presets.add(playerPreset, UiLinearLayout.Child.fixed(0));
        children.add(presets);

        boolean canSelectTool = options.toolSelectionAllowed() && options.tools().size() > 1;
        boolean hasTools = canSelectTool || !current.toolId().equals(BuiltInRegistries.ITEM.getKey(Items.AIR));
        tools = hasTools ? createToolList(options.tools(), current.toolId(), canSelectTool) : null;
        if (tools != null) children.add(tools);
        enchantments = options.enchantments().isEmpty() ? null
                : new ScenarioEnchantmentEditor(font, options.enchantments(), current.toolEnchantments(),
                        () -> error = null);
        if (enchantments != null) children.add(enchantments);

        Component primaryLabel = onConfirm == null ? text("params.apply_calculate")
                : text("params.confirm_draft");
        primaryButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.PRIMARY,
                unlaid, font, primaryLabel, this::confirm);
        confirmationRow.add(primaryButton, UiLinearLayout.Child.remain());
        if (onConfirm == null) {
            applyOnlyButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, text("params.apply_only"), () -> submitDraft(session::applyDraft));
            confirmationRow.add(applyOnlyButton, UiLinearLayout.Child.remain());
            confirmationRow.add(UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                    unlaid, font, Component.translatable("gui.cancel"), () -> {
                session.discardDraft(baseDraft);
                discardOnClose = true;
                owner.pop();
            }), UiLinearLayout.Child.remain());
        } else {
            applyOnlyButton = null;
            confirmationRow.add(UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                    unlaid, font, text("params.back"), owner::pop), UiLinearLayout.Child.remain());
        }
        children.add(confirmationRow);
        layer = owner.layer(new UiOverlay(this),
                (graphics, rowFont, pointer, depth) -> render(graphics, rowFont, pointer));
    }

    private static UiListView<ToolOption> createToolList(List<ToolOption> options, ResourceLocation current,
                                                        boolean canSelect) {
        UiListView<ToolOption> list = new UiListView<>(() -> UnsuspiciousUiTheme.PARCHMENT,
                (graphics, font, tool, index, row, selected, hovered, focused) -> {
                    if (selected) {
                        UiRect stripeArea = new UiRect(row.x() + 1, row.y() + 3,
                                Math.max(0, row.width() - 1), Math.max(0, row.height() - 6));
                        UiPixelShapes.drawAccentStripe(graphics, stripeArea, ACCENT_STRIPE_WIDTH, JournalPalette.SELECTED_BAR);
                    }
                    JournalPalette.drawSlot(graphics, row.x() + 2, row.y() + 2, 18, hovered || selected);
                    new UiIcon.Item(new ItemStack(BuiltInRegistries.ITEM.get(tool.id())))
                            .render(graphics, row.x() + 3, row.y() + 3);
                    int color = selected ? JournalTextColors.SELECTED : TEXT.body();
                    String name = TextScroll.trimToWidth(font, tool.displayName().getString(),
                            Math.max(0, row.width() - 26), TextScroll.DEFAULT_ELLIPSIS);
                    graphics.drawString(font, name, row.x() + 24, row.y() + 7, color, false);
                });
        List<ToolOption> displayed = canSelect ? options
                : options.stream().filter(tool -> tool.id().equals(current)).toList();
        list.setItems(displayed).setRowHeight(TOOL_ROW_HEIGHT).setEnabled(canSelect);
        list.setEmptyMessage(text("params.no_tool_conditions"));
        for (int i = 0; i < displayed.size(); i++) {
            if (displayed.get(i).id().equals(current)) {
                list.setSelectedIndex(i);
                break;
            }
        }
        return list;
    }

    private static @Nullable Double parseLuck(String text) {
        try {
            double value = Double.parseDouble(text.trim().replace(',', '.'));
            return value >= LuckGrid.MIN_LUCK && value <= LuckGrid.MAX_LUCK ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private void setLuck(double value) {
        luck.commitText(ProbabilityFormat.formatLuck(value));
    }

    /** 当前界面的参数快照；幸运输入非法时返回 {@code null}。 */
    private @Nullable ScenarioParams currentParams() {
        Double value = parseLuck(luckText.value());
        if (value == null) return null;
        ScenarioParams original = baseDraft.input().params();
        ToolOption tool = tools == null ? null : tools.selectedItem();
        var levels = enchantments == null ? original.toolEnchantments() : enchantments.levels();
        return new ScenarioParams(value.floatValue(), tool == null ? original.toolId() : tool.id(), levels);
    }

    private @Nullable ScenarioSession.Draft currentDraft() {
        ScenarioParams params = currentParams();
        return params == null ? null : baseDraft.withChoices(baseDraft.input().enabledConditions(), params);
    }

    /** 以玩家自身状态回填幸运、工具与附魔；只改本层参数，不触碰父层条件。 */
    private void syncPlayer() {
        error = null;
        probeNotes = List.of();
        var draft = currentDraft();
        if (draft == null) {
            probeNotes = List.of(text("luck_invalid"));
            return;
        }
        cancelProbe = session.requestPlayerProbeForDraft(draft, result -> {
            cancelProbe = null;
            probeNotes = result.notes();
            var input = result.input();
            if (input == null) return;
            applyParams(input.params());
        });
    }

    private void applyParams(ScenarioParams params) {
        setLuck(params.luck());
        if (tools != null) {
            var items = tools.items();
            for (int index = 0; index < items.size(); index++) {
                if (items.get(index).id().equals(params.toolId())) {
                    tools.setSelectedIndex(index);
                    break;
                }
            }
        }
        if (enchantments != null) enchantments.setLevels(params.toolEnchantments());
        error = null;
    }

    private void confirm() {
        if (onConfirm == null) {
            submitDraft(cached ? session::applyDraft : session::applyDraftAndSimulate);
            return;
        }
        var draft = currentDraft();
        if (draft == null) {
            error = text("luck_invalid");
            return;
        }
        onConfirm.accept(draft.input().params());
        owner.pop();
    }

    private void submitDraft(Function<ScenarioSession.Draft, ScenarioSession.CommitResult> submit) {
        var draft = currentDraft();
        if (draft == null) {
            error = text("luck_invalid");
            return;
        }
        var result = submit.apply(draft);
        if (!result.applied()) {
            error = result.error();
            return;
        }
        discardOnClose = true;
        owner.pop();
    }

    @Override
    public void closed() {
        if (cancelProbe != null) {
            cancelProbe.run();
            cancelProbe = null;
        }
        if (onConfirm != null || discardOnClose) return;
        var draft = currentDraft();
        if (draft != null && !draft.input().equals(baseDraft.input())) session.preserveDraft(draft);
    }

    @Override
    public boolean dismissOnEscape() {
        return onConfirm != null;
    }

    @Override
    public UiChildren<UiInputTarget> inputChildren() {
        return children;
    }

    @Override
    public UiLayer layer() {
        return layer;
    }

    @Override
    public void prepare(Font font) {
        boolean twoColumns = tools != null && enchantments != null;
        boolean showEquipment = tools != null || enchantments != null;
        int preferredWidth = twoColumns ? TWO_COLUMN_WIDTH : showEquipment ? SINGLE_COLUMN_WIDTH : LUCK_ONLY_WIDTH;
        int width = Math.clamp(owner.width() - VIEWPORT_MARGIN, 0, preferredWidth);
        int innerWidth = Math.max(0, width - PADDING * 2);
        int columnWidth = twoColumns ? Math.max(0, (innerWidth - COLUMN_GAP) / 2) : innerWidth;

        int lineHeight = font.lineHeight;
        int markerHeight = ScenarioLuckMarkers.height(font);
        int contentTop = PADDING + lineHeight * 2 + HEADING_GAP + HEADER_DIVIDER_GAP + SECTION_GAP;
        int luckCardHeight = CARD_PADDING * 2 + lineHeight + SECTION_GAP + LUCK_HEIGHT
                + markerHeight + HINT_GAP + lineHeight + SECTION_GAP + CHIP_HEIGHT;
        int summaryHeight = showEquipment ? SUMMARY_HEIGHT : 0;
        int equipmentTop = showEquipment
                ? contentTop + luckCardHeight + CARD_GAP + summaryHeight + SECTION_GAP
                : contentTop + luckCardHeight;

        int toolsHeight = tools == null ? 0 : tools.contentHeight() + tools.viewportInset();
        int toolSectionHeight = tools == null ? 0 : lineHeight + SECTION_GAP + toolsHeight;
        int enchantmentSectionHeight = enchantments == null ? 0 : enchantments.preferredHeight();
        int equipmentHeight = Math.max(toolSectionHeight, enchantmentSectionHeight);

        int statusLines = statusLineCount(font, innerWidth);
        int statusHeight = statusLines * lineHeight + (statusLines - 1) * LINE_GAP;
        int footerHeight = STATUS_GAP + statusHeight + FOOTER_GAP + FOOTER_BUTTON_HEIGHT + PADDING;

        int height = Math.clamp(owner.height() - VIEWPORT_MARGIN, 0,
                Math.min(MAX_HEIGHT, equipmentTop + equipmentHeight + SECTION_GAP + footerHeight));
        bounds = new UiRect((owner.width() - width) / 2, (owner.height() - height) / 2, width, height);

        int left = bounds.x() + PADDING;
        headerDividerY = bounds.y() + contentTop - SECTION_GAP - HEADER_DIVIDER_GAP / 2;
        int probeWidth = Math.min(innerWidth / 2, probeButton.preferredWidth(font, HEADER_BUTTON_PADDING));
        probeButton.setBounds(bounds.right() - PADDING - probeWidth, bounds.y() + PADDING,
                probeWidth, HEADER_BUTTON_HEIGHT);
        updateProbe(font);

        luckCardBounds = new UiRect(left, bounds.y() + contentTop, innerWidth, luckCardHeight);
        int cardLeft = luckCardBounds.x() + CARD_PADDING;
        int cardWidth = Math.max(0, innerWidth - CARD_PADDING * 2);
        int luckTop = luckCardBounds.y() + CARD_PADDING + lineHeight + SECTION_GAP;
        luck.setBounds(cardLeft, luckTop, cardWidth, LUCK_HEIGHT);
        updatePlayerLuck(font);
        luckMarkers.prepare(session.snapshot(baseDraft.table()), playerLuck, markerHeight);
        luckHintY = luckTop + LUCK_HEIGHT + markerHeight + HINT_GAP;
        int presetsTop = luckHintY + lineHeight + SECTION_GAP;
        int preferredPlayerWidth = playerPreset.preferredWidth(font, CHIP_PADDING);
        int playerWidth = Math.clamp(cardWidth - fixedPresetsWidth, 0, preferredPlayerWidth);
        presets.add(playerPreset, UiLinearLayout.Child.fixed(playerWidth));
        presets.setBounds(cardLeft, presetsTop, cardWidth, CHIP_HEIGHT);

        summaryBounds = showEquipment
                ? new UiRect(left, luckCardBounds.bottom() + CARD_GAP, innerWidth, summaryHeight)
                : new UiRect(0, 0, 0, 0);

        int equipmentY = bounds.y() + equipmentTop;
        equipmentDividerY = equipmentY - SECTION_GAP / 2;
        footerDividerY = bounds.bottom() - footerHeight;
        statusTop = footerDividerY + STATUS_GAP;
        int availableHeight = Math.max(0, footerDividerY - SECTION_GAP - equipmentY);

        if (tools != null) {
            int heading = lineHeight + SECTION_GAP;
            tools.setBounds(left, equipmentY + heading, columnWidth,
                    Math.clamp(availableHeight - heading, 0, toolsHeight));
        }
        if (enchantments != null) {
            int enchantmentX = twoColumns ? left + columnWidth + COLUMN_GAP : left;
            enchantments.setBounds(font, enchantmentX, equipmentY, columnWidth,
                    Math.min(enchantmentSectionHeight, availableHeight));
        }
        updateConfirmation(font, innerWidth);
        confirmationRow.setBounds(left, bounds.bottom() - PADDING - FOOTER_BUTTON_HEIGHT,
                innerWidth, FOOTER_BUTTON_HEIGHT);
    }

    private void updateProbe(Font font) {
        boolean pending = cancelProbe != null;
        if (pending == probePending) return;
        probePending = pending;
        Component label = text(pending ? "probe.syncing" : "probe.short");
        probeButton.configure(font, label, UiAtlas.SYNC_PLAYER, List.of(text("probe.hint")), this::syncPlayer);
        probeButton.setAccessibleName(label);
        probeButton.setEnabled(!pending);
    }

    private void updatePlayerLuck(Font font) {
        var player = Minecraft.getInstance().player;
        Float actual = player == null ? null : player.getLuck();
        Double next = actual != null && actual >= LuckGrid.MIN_LUCK && actual <= LuckGrid.MAX_LUCK
                ? Double.valueOf(Float.toString(LuckGrid.quantize(actual))) : null;
        if (Objects.equals(next, playerLuck)) return;
        playerLuck = next;
        if (next == null || LUCK_PRESETS.stream().anyMatch(preset -> preset.doubleValue() == next)) {
            playerPreset.setVisible(false);
            return;
        }
        Component label = text("params.quick_player_luck", ProbabilityFormat.formatLuck(next));
        playerPreset.configure(font, label, null, List.of(label), () -> setLuck(next));
        playerPreset.setAccessibleName(label);
        playerPreset.setVisible(true);
    }

    private void updateConfirmation(Font font, int width) {
        if (applyOnlyButton == null) return;
        var draft = currentDraft();
        boolean ready = draft != null && session.draftCalculation(draft).status() == ScenarioSession.Status.CACHED;
        if (cached != ready) {
            cached = ready;
            Component label = cached ? text("params.apply") : text("params.apply_calculate");
            primaryButton.configure(font, label, null, List.of(), this::confirm);
            primaryButton.setAccessibleName(label);
        }
        applyOnlyButton.setVisible(!cached);
        int primaryWidth = Math.min(width / 2, primaryButton.preferredWidth(font, CHIP_PADDING));
        confirmationRow.add(primaryButton, cached ? UiLinearLayout.Child.remain() : UiLinearLayout.Child.fixed(primaryWidth));
    }

    /** 状态区当前要展示的文案：提交错误优先，其次是同步玩家状态的回包提示。 */
    private @Nullable Component statusMessage() {
        if (error != null) return error;
        return probeNotes.isEmpty() ? null : probeNotes.getFirst();
    }

    private int statusLineCount(Font font, int width) {
        Component message = statusMessage();
        if (message == null) return 1;
        return Math.clamp(font.split(message, Math.max(1, width)).size(), 1, STATUS_MAX_LINES);
    }

    private void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        ScenarioUi.renderPage(graphics, bounds);
        int left = bounds.x() + PADDING;
        graphics.drawString(font, text("params.title"), left, bounds.y() + PADDING, TEXT.title(), false);
        graphics.drawString(font, text("params.simulation_only"), left,
                bounds.y() + PADDING + font.lineHeight + HEADING_GAP, TEXT.hint(), false);
        drawDivider(graphics, headerDividerY);
        probeButton.render(graphics, font, pointer);

        renderLuckCard(graphics, font, pointer);
        renderSummary(graphics, font);
        if (tools != null || enchantments != null) drawDivider(graphics, equipmentDividerY);
        if (tools != null) {
            int headingY = tools.bounds().y() - font.lineHeight - SECTION_GAP;
            graphics.drawString(font, text("params.tool"), left, headingY, TEXT.label(), false);
            if (tools.contentHeight() > tools.bounds().height()) {
                Component hint = text("params.scroll_hint");
                graphics.drawString(font, hint, tools.bounds().right() - font.width(hint), headingY, TEXT.hint(), false);
            }
            tools.render(graphics, font, pointer);
        }
        if (enchantments != null) enchantments.render(graphics, font, pointer);
        drawDivider(graphics, footerDividerY);
        renderStatus(graphics, font, left, bounds.width() - PADDING * 2);
        confirmationRow.render(graphics, font, pointer);
        UiTooltipPresenter.renderActive(graphics, font, layer.scope(), pointer.x(), pointer.y(),
                UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    private void renderLuckCard(GuiGraphics graphics, Font font, UiPointer pointer) {
        if (luckCardBounds.width() <= 0) return;
        ScenarioAtlas.CARD.render(graphics, luckCardBounds);
        int cardLeft = luckCardBounds.x() + CARD_PADDING;
        int headingY = luckCardBounds.y() + CARD_PADDING;
        UiAtlas.LUCK_ICON.render(graphics, cardLeft, headingY + (font.lineHeight - UiAtlas.ICON_SIZE) / 2);
        graphics.drawString(font, text("params.luck"), cardLeft + UiAtlas.ICON_SIZE + 3, headingY, TEXT.label(), false);
        Component range = text("params.luck_range", ProbabilityFormat.formatLuck(LuckGrid.MIN_LUCK),
                ProbabilityFormat.formatLuck(LuckGrid.MAX_LUCK));
        graphics.drawString(font, range, luckCardBounds.right() - CARD_PADDING - font.width(range), headingY,
                TEXT.hint(), false);

        luck.render(graphics, font, pointer);
        luckMarkers.render(graphics, font, pointer);
        renderGateHint(graphics, font, cardLeft);
        presets.render(graphics, font, pointer);
    }

    /** 门槛文字提示：告诉玩家再往上调多少幸运会跨过下一个已发现门槛。 */
    private void renderGateHint(GuiGraphics graphics, Font font, int left) {
        if (luckMarkers.gateCount() == 0) return;
        Double value = parseLuck(luckText.value());
        if (value == null) return;
        Double next = luckMarkers.nextGateAbove(value);
        Component hint = next == null ? text("params.luck_hint.all_met")
                : text("params.luck_hint.next", ProbabilityFormat.formatLuck(next));
        graphics.drawString(font, hint, left, luckHintY, next == null ? TEXT.positive() : TEXT.hint(), false);
    }

    private void renderSummary(GuiGraphics graphics, Font font) {
        if (summaryBounds.width() <= 0) return;
        ScenarioParams params = currentParams();
        if (params == null) params = baseDraft.input().params();
        ScenarioAtlas.CARD_HERO.render(graphics, summaryBounds);
        int slotY = summaryBounds.y() + (summaryBounds.height() - SUMMARY_SLOT) / 2;
        int slotX = summaryBounds.x() + CARD_PADDING;
        JournalPalette.drawSlot(graphics, slotX, slotY, SUMMARY_SLOT, false);
        summaryIcon(params).render(graphics, slotX + 1, slotY + 1);

        int textY = summaryBounds.y() + (summaryBounds.height() - font.lineHeight) / 2;
        int right = summaryBounds.right() - CARD_PADDING;
        int chipY = textY - 1;
        right = drawChip(graphics, font, text("params.enchantments_short", params.toolEnchantments().size()),
                right, chipY);
        drawChip(graphics, font, text("params.luck_short", ProbabilityFormat.formatLuck(params.luck())),
                right, chipY);
        String name = TextScroll.trimToWidth(font, toolName(params.toolId()).getString(),
                Math.max(0, right - (slotX + SUMMARY_SLOT + CARD_PADDING)), TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(font, name, slotX + SUMMARY_SLOT + CARD_PADDING, textY, TEXT.title(), false);
    }

    /** 右对齐绘制一枚标签芯片，返回其左边界（供下一枚芯片继续向左排）。 */
    private static int drawChip(GuiGraphics graphics, Font font, Component label, int right, int y) {
        int width = font.width(label) + CHIP_PADDING * 2;
        int x = right - width;
        UiPixelShapes.drawTagChip(graphics, new UiRect(x, y, width, font.lineHeight + 1),
                JournalPalette.CHIP_BG, JournalPalette.CHIP_BORDER);
        graphics.drawString(font, label, x + CHIP_PADDING, y, JournalTextColors.SELECTED, false);
        return x - CHIP_GAP;
    }

    private Component toolName(ResourceLocation toolId) {
        for (ToolOption tool : options.tools()) {
            if (tool.id().equals(toolId)) return tool.displayName();
        }
        if (toolId.equals(BuiltInRegistries.ITEM.getKey(Items.AIR))) return text("params.empty_hand");
        return Component.literal(toolId.toString());
    }

    /** 摘要卡图标按工具与附魔缓存，避免每帧重造带附魔组件的物品栈。 */
    private UiIcon summaryIcon(ScenarioParams params) {
        SummaryKey key = new SummaryKey(params.toolId(), params.toolEnchantments());
        if (summaryIcon != null && key.equals(summaryKey)) return summaryIcon;
        var level = Minecraft.getInstance().level;
        ItemStack stack = level == null
                ? new ScenarioParams(params.luck(), params.toolId(), Map.of()).createToolStack(null)
                : params.createToolStack(level.registryAccess());
        summaryKey = key;
        summaryIcon = new UiIcon.Item(stack);
        return summaryIcon;
    }

    private void renderStatus(GuiGraphics graphics, Font font, int left, int width) {
        Component message = statusMessage();
        if (message == null) return;
        int color = error != null ? TEXT.negative() : TEXT.hint();
        int y = statusTop;
        int limit = bounds.bottom() - PADDING - FOOTER_BUTTON_HEIGHT;
        for (var line : font.split(message, Math.max(1, width))) {
            if (y + font.lineHeight > limit) break;
            graphics.drawString(font, line, left, y, color, false);
            y += font.lineHeight + LINE_GAP;
        }
    }

    private void drawDivider(GuiGraphics graphics, int y) {
        graphics.fill(bounds.x() + PADDING, y, bounds.right() - PADDING, y + 1, JournalPalette.SEPARATOR);
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
        if (hit == null) {
            if (summaryBounds.width() <= 0 || !summaryBounds.contains(x, y)) return null;
            return JournalRichTooltip.attachText(UiPointerHit.leaf(this, x, y)
                    .withTextTooltip(summaryTooltip(), summaryBounds), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
        }
        if (tools != null && hit.rowIndex(tools) >= 0) {
            ToolOption tool = tools.items().get(hit.rowIndex(tools));
            List<Component> lines = new ArrayList<>();
            if (tool.predicateText() != null) {
                lines.add(tool.predicateText().copy().withStyle(TooltipBuilder.LABEL));
            }
            if (Minecraft.getInstance().options.advancedItemTooltips) {
                lines.add(Component.literal(tool.id().toString()).withStyle(TooltipBuilder.HINT));
            }
            if (!lines.isEmpty()) hit = hit.withTextTooltip(lines, tools.bounds());
        } else if (hit.owns(luck)) {
            hit = hit.withTextTooltip(List.of(
                    text("params.luck_description").copy().withStyle(TooltipBuilder.LABEL),
                    text("params.luck_slider").copy().withStyle(TooltipBuilder.HINT)), luck.bounds());
        }
        return JournalRichTooltip.attachText(hit, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    private List<Component> summaryTooltip() {
        ScenarioParams params = currentParams();
        if (params == null) params = baseDraft.input().params();
        List<Component> lines = new ArrayList<>();
        lines.add(text("params.simulation_only").copy().withStyle(TooltipBuilder.LABEL));
        if (Minecraft.getInstance().options.advancedItemTooltips) {
            lines.add(Component.literal(params.toolId().toString()).withStyle(TooltipBuilder.HINT));
        }
        return lines;
    }

    /** 读取客户端注册表中附魔的本地化名称，注册表未就绪时显示资源 ID。 */
    public static String enchantmentName(ResourceLocation id) {
        var level = Minecraft.getInstance().level;
        if (level == null) return id.toString();
        var enchantment = level.registryAccess().registry(Registries.ENCHANTMENT).map(registry -> registry.get(id)).orElse(null);
        return enchantment == null ? id.toString() : enchantment.description().getString();
    }

    private static Component text(String key, Object... args) {
        return ScenarioSession.text(key, args);
    }
}
