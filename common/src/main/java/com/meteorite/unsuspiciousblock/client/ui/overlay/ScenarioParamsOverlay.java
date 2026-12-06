package com.meteorite.unsuspiciousblock.client.ui.overlay;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiOverlay;
import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.control.UiWidgetRow;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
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
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiSliderRole;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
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
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** 编辑模拟幸运与表签发的装备选项，确认时提交或回传场景参数。 */
public final class ScenarioParamsOverlay implements JournalOverlays.Surface, UiInputContainer {
    private static final List<Integer> LUCK_PRESETS = List.of(0, 1, 2, 3);
    private static final int LUCK_ONLY_WIDTH = 258;
    private static final int SINGLE_COLUMN_WIDTH = 288;
    private static final int TWO_COLUMN_WIDTH = 370;
    private static final int MAX_HEIGHT = 232;
    private static final int VIEWPORT_MARGIN = 20;
    private static final int PADDING = 8;
    private static final int COLUMN_GAP = 8;
    private static final int LUCK_TOP = 27;
    private static final int LUCK_HEIGHT = 24;
    private static final int CHIP_HEIGHT = 16;
    private static final int CHIP_GAP = 4;
    private static final int CHIP_PADDING = 6;
    private static final int TOOL_ROW_HEIGHT = 22;
    private static final int FOOTER_BUTTON_HEIGHT = 20;
    private static final UiTextScheme TEXT = UiTextScheme.PARCHMENT;

    private final JournalOverlays owner;
    private final ScenarioSession session;
    private final ScenarioSession.Draft baseDraft;
    private final @Nullable Consumer<ScenarioParams> onConfirm;
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiLayer layer;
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
    private int equipmentDividerY;
    private int footerDividerY;
    private @Nullable Component error;
    private @Nullable Double playerLuck;
    private boolean discardOnClose;
    private boolean cached;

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
        this.onConfirm = onConfirm;
        session = JournalClientConnection.scenario();
        baseDraft = draft;
        ScenarioParams current = draft.input().params();
        Font font = Minecraft.getInstance().font;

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
        luck.setInputWidth(62);
        luck.setText(ProbabilityFormat.formatLuck(current.luck()));
        luck.acceptText();
        luckMarkers = new ScenarioLuckMarkers(slider, this::setLuck);
        children.add(luck);
        children.add(luckMarkers);

        int presetsWidth = 0;
        for (int value : LUCK_PRESETS) {
            Component label = Component.literal(value > 0 ? "+" + value : Integer.toString(value));
            UiControl preset = button(font, label, UiControlRole.SECONDARY, () -> setLuck(value));
            preset.setSkin(UiAtlas.QUIET_BUTTON_SKIN);
            int chipWidth = preset.preferredWidth(font, CHIP_PADDING);
            presets.add(preset, UiLinearLayout.Child.fixed(chipWidth));
            presetsWidth += chipWidth + CHIP_GAP;
        }
        fixedPresetsWidth = presetsWidth;
        playerPreset = button(font, Component.empty(), UiControlRole.SECONDARY, () -> { });
        playerPreset.setSkin(UiAtlas.QUIET_BUTTON_SKIN);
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
        primaryButton = button(font, primaryLabel, UiControlRole.PRIMARY, this::confirm);
        confirmationRow.add(primaryButton, UiLinearLayout.Child.remain());
        if (onConfirm == null) {
            applyOnlyButton = button(font, text("params.apply_only"), UiControlRole.SECONDARY,
                    () -> submitDraft(session::applyDraft));
            confirmationRow.add(applyOnlyButton, UiLinearLayout.Child.remain());
            confirmationRow.add(button(font, Component.translatable("gui.cancel"), UiControlRole.SECONDARY, () -> {
                session.discardDraft(baseDraft);
                discardOnClose = true;
                owner.pop();
            }), UiLinearLayout.Child.remain());
        } else {
            applyOnlyButton = null;
            confirmationRow.add(button(font, text("params.back"),
                    UiControlRole.SECONDARY, owner::pop), UiLinearLayout.Child.remain());
        }
        children.add(confirmationRow);
        layer = owner.layer(new UiOverlay(this),
                (graphics, rowFont, pointer, depth) -> render(graphics, rowFont, pointer));
    }

    private static UiListView<ToolOption> createToolList(List<ToolOption> options, ResourceLocation current,
                                                        boolean canSelect) {
        UiListView<ToolOption> list = new UiListView<>(() -> UnsuspiciousUiTheme.PARCHMENT,
                (graphics, font, tool, index, row, selected, hovered, focused) -> {
                    JournalPalette.drawSlot(graphics, row.x() + 2, row.y() + 2, 18, hovered || selected);
                    new UiIcon.Item(new ItemStack(BuiltInRegistries.ITEM.get(tool.id())))
                            .render(graphics, row.x() + 3, row.y() + 3);
                    int color = selected ? JournalTextColors.SELECTED : TEXT.body();
                    String name = font.plainSubstrByWidth(tool.displayName().getString(), Math.max(0, row.width() - 26));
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

    private static UiControl button(Font font, Component label, UiControlRole role, UiAction action) {
        UiControl button = new UiControl();
        button.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, role);
        button.setFocusable(true);
        button.configure(font, label, null, List.of(), action);
        button.setAccessibleName(label);
        return button;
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

    private @Nullable ScenarioSession.Draft currentDraft() {
        Double value = parseLuck(luckText.value());
        if (value == null) return null;
        ScenarioParams original = baseDraft.input().params();
        ToolOption tool = tools == null ? null : tools.selectedItem();
        var levels = enchantments == null ? original.toolEnchantments() : enchantments.levels();
        ScenarioParams params = new ScenarioParams(value.floatValue(), tool == null ? original.toolId() : tool.id(), levels);
        return baseDraft.withChoices(baseDraft.input().enabledConditions(), params);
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

        int markerHeight = ScenarioLuckMarkers.height(font);
        int presetsTop = LUCK_TOP + LUCK_HEIGHT + markerHeight + 2;
        int equipmentTop = presetsTop + CHIP_HEIGHT + PADDING;
        int toolsHeight = tools == null ? 0 : tools.contentHeight() + tools.viewportInset();
        int toolHeadingHeight = font.lineHeight + CHIP_GAP;
        int toolSectionHeight = tools == null ? 0 : toolHeadingHeight + toolsHeight;
        int enchantmentSectionHeight = enchantments == null ? 0 : enchantments.preferredHeight();
        int equipmentHeight = Math.max(toolSectionHeight, enchantmentSectionHeight);
        int footerHeight = PADDING * 2 + font.lineHeight + CHIP_GAP + FOOTER_BUTTON_HEIGHT;
        int height = Math.clamp(owner.height() - VIEWPORT_MARGIN, 0,
                Math.min(MAX_HEIGHT, equipmentTop + equipmentHeight + footerHeight));

        bounds = new UiRect((owner.width() - width) / 2, (owner.height() - height) / 2, width, height);
        int left = bounds.x() + PADDING;
        int equipmentY = bounds.y() + equipmentTop;
        equipmentDividerY = equipmentY - CHIP_GAP;
        footerDividerY = bounds.bottom() - footerHeight + CHIP_GAP;
        int availableHeight = Math.max(0, footerDividerY - CHIP_GAP - equipmentY);

        luck.setBounds(left, bounds.y() + LUCK_TOP, innerWidth, LUCK_HEIGHT);
        updatePlayerLuck(font);
        luckMarkers.prepare(session.snapshot(baseDraft.table()), playerLuck, markerHeight);
        int preferredPlayerWidth = playerPreset.preferredWidth(font, CHIP_PADDING);
        int playerWidth = Math.clamp(innerWidth - fixedPresetsWidth, 0, preferredPlayerWidth);
        presets.add(playerPreset, UiLinearLayout.Child.fixed(playerWidth));
        presets.setBounds(left, bounds.y() + presetsTop, innerWidth, CHIP_HEIGHT);

        if (tools != null) {
            tools.setBounds(left, equipmentY + toolHeadingHeight, columnWidth,
                    Math.clamp(availableHeight - toolHeadingHeight, 0, toolsHeight));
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

    private void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        ScenarioUi.renderPage(graphics, bounds);
        int left = bounds.x() + PADDING;
        graphics.drawString(font, text("params.title"), left, bounds.y() + 9, TEXT.title(), false);
        drawDivider(graphics, bounds.y() + 23);
        luck.render(graphics, font, pointer);
        luckMarkers.render(graphics, font, pointer);
        presets.render(graphics, font, pointer);
        if (tools != null || enchantments != null) drawDivider(graphics, equipmentDividerY);
        if (tools != null) {
            graphics.drawString(font, text("params.tool"), left,
                    tools.bounds().y() - font.lineHeight - CHIP_GAP, TEXT.label(), false);
            tools.render(graphics, font, pointer);
        }
        if (enchantments != null) enchantments.render(graphics, font, pointer);
        drawDivider(graphics, footerDividerY);
        if (error != null) {
            String message = font.plainSubstrByWidth(error.getString(), Math.max(0, bounds.width() - PADDING * 2));
            graphics.drawString(font, message, left, footerDividerY + CHIP_GAP, TEXT.negative(), false);
        }
        confirmationRow.render(graphics, font, pointer);
        if (pointer.allowsTooltip() && pointer.hit() != null) {
            UiTooltipPresenter.render(graphics, font, pointer.hit(), UnsuspiciousUiTheme.PARCHMENT.tooltipSkin(),
                    (int) pointer.x(), (int) pointer.y());
        }
    }

    private void drawDivider(GuiGraphics graphics, int y) {
        graphics.fill(bounds.x() + PADDING, y, bounds.right() - PADDING, y + 1, JournalPalette.SEPARATOR);
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
        if (hit == null) return null;
        if (tools != null && hit.rowIndex(tools) >= 0) {
            ToolOption tool = tools.items().get(hit.rowIndex(tools));
            List<Component> lines = new ArrayList<>();
            if (tool.predicateText() != null) {
                lines.add(tool.predicateText().copy().withStyle(TooltipBuilder.LABEL));
            }
            if (JournalTooltipSpec.showAdvancedIds()) {
                lines.add(Component.literal(tool.id().toString()).withStyle(TooltipBuilder.HINT));
            }
            if (!lines.isEmpty()) hit = hit.withTextTooltip(lines, tools.bounds());
        } else if (hit.owns(luck)) {
            hit = hit.withTextTooltip(List.of(
                    text("params.luck_description").copy().withStyle(TooltipBuilder.LABEL),
                    text("params.luck_slider").copy().withStyle(TooltipBuilder.HINT)), luck.bounds());
        }
        return JournalRichTooltip.attachText(hit);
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
