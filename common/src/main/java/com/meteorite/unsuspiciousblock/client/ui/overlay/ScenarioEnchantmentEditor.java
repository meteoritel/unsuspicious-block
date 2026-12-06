package com.meteorite.unsuspiciousblock.client.ui.overlay;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 可搜索的模拟附魔列表，等级动作跟随所属行滚动。 */
final class ScenarioEnchantmentEditor implements UiInputContainer {
    private static final int ROW_HEIGHT = 22;
    private static final int HEADING_HEIGHT = 16;
    private static final int SEARCH_HEIGHT = 19;
    private static final int ROW_GAP = 4;
    private static final int STEPPER_SIZE = 16;
    private static final int STEPPER_GAP = 3;
    private static final int CHIP_PADDING = 3;
    private static final int CLEAR_BUTTON_PADDING = 4;
    private static final int ACCENT_STRIPE_WIDTH = 2;

    private record Steppers(UiControl decrease, UiControl increase) {
        void setVisible(boolean visible) {
            decrease.setVisible(visible);
            increase.setVisible(visible);
        }
    }

    private final Map<ResourceLocation, Integer> maxLevels;
    private final Map<ResourceLocation, Integer> levels;
    private final Map<ResourceLocation, Steppers> steppers = new LinkedHashMap<>();
    private final Runnable changed;
    private final UiControl clearButton;
    private final UiTextInput search;
    private final UiListView<ResourceLocation> list;
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiChildren<UiControl> rowActions = new UiChildren<>();
    private final String widestLevel;
    private int readoutWidth;

    ScenarioEnchantmentEditor(Font font, Map<ResourceLocation, Integer> maxLevels,
                              Map<ResourceLocation, Integer> currentLevels, Runnable changed) {
        this.maxLevels = maxLevels;
        levels = new LinkedHashMap<>(currentLevels);
        this.changed = changed;
        int max = maxLevels.values().stream().max(Integer::compareTo).orElseThrow();
        widestLevel = levelLabel(max, max);

        search = new UiTextInput(() -> UnsuspiciousUiTheme.PARCHMENT, font, ScenarioSession.text("params.search"));
        list = new UiListView<>(() -> UnsuspiciousUiTheme.PARCHMENT, this::renderRow);
        list.setRowHeight(ROW_HEIGHT);
        for (ResourceLocation id : maxLevels.keySet()) {
            UiControl decrease = stepper(font, id, -1, UiAtlas.Icon.MINUS, "params.decrease");
            UiControl increase = stepper(font, id, 1, UiAtlas.Icon.PLUS, "params.increase");
            Steppers pair = new Steppers(decrease, increase);
            steppers.put(id, pair);
            updateAvailability(id);
            rowActions.add(decrease);
            rowActions.add(increase);
        }
        clearButton = new UiControl();
        clearButton.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY);
        clearButton.setSkin(UiAtlas.QUIET_BUTTON_SKIN);
        clearButton.setFocusable(true);
        Component clearLabel = ScenarioSession.text("params.clear_enchantments");
        clearButton.configure(font, Component.empty(), UiAtlas.icon(UiAtlas.Icon.RESET), List.of(clearLabel), this::clear);
        clearButton.setAccessibleName(clearLabel);

        children.add(clearButton);
        children.add(search);
        children.add(list);
        children.add(rowActions);
        search.setOnValueChanged(this::filter);
        filter();
    }

    private UiControl stepper(Font font, ResourceLocation id, int delta, UiAtlas.Icon icon, String tooltipKey) {
        UiControl button = new UiControl();
        button.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY);
        button.setSkin(UiAtlas.QUIET_BUTTON_SKIN);
        Component label = ScenarioSession.text(tooltipKey);
        button.configure(font, Component.empty(), UiAtlas.icon(icon), List.of(label), () -> {
            list.setSelectedIndex(list.items().indexOf(id));
            changeLevel(id, delta);
        });
        button.setAccessibleName(label);
        return button;
    }

    Map<ResourceLocation, Integer> levels() {
        return levels;
    }

    /** 当前已选附魔数量，用于分区标题的计数胶囊。 */
    int selectedCount() {
        return levels.size();
    }

    /** 静默回填等级（同步玩家状态时使用），不触发宿主变更通知。 */
    void setLevels(Map<ResourceLocation, Integer> next) {
        levels.clear();
        next.forEach((id, level) -> {
            if (id != null && level != null && level > 0) {
                levels.put(id, Math.clamp(level, 0, maxLevels.getOrDefault(id, level)));
            }
        });
        maxLevels.keySet().forEach(this::updateAvailability);
    }

    /** 清空全部已选等级并通知宿主。 */
    void clear() {
        if (levels.isEmpty()) return;
        levels.clear();
        maxLevels.keySet().forEach(this::updateAvailability);
        changed.run();
    }

    int preferredHeight() {
        // 以完整清单预留列表高度，避免搜索过程中输入框随过滤结果移动。
        return HEADING_HEIGHT + ROW_GAP + SEARCH_HEIGHT + ROW_GAP
                + maxLevels.size() * ROW_HEIGHT + list.viewportInset();
    }

    void setBounds(Font font, int x, int y, int width, int height) {
        readoutWidth = font.width(widestLevel);
        int clearWidth = clearButton.preferredWidth(font, CLEAR_BUTTON_PADDING);
        clearButton.setBounds(x + width - clearWidth, y, clearWidth, HEADING_HEIGHT);
        int searchTop = y + HEADING_HEIGHT + ROW_GAP;
        search.setBounds(x, searchTop, width, SEARCH_HEIGHT);
        list.setBounds(x, search.bounds().bottom() + ROW_GAP, width,
                Math.max(0, height - HEADING_HEIGHT - ROW_GAP - SEARCH_HEIGHT - ROW_GAP));
        layoutSteppers();
    }

    private void filter() {
        ResourceLocation selected = list.selectedItem();
        String needle = search.value().trim().toLowerCase(Locale.ROOT);
        var filtered = maxLevels.keySet().stream()
                .filter(id -> id.toString().contains(needle)
                        || ScenarioParamsOverlay.enchantmentName(id).toLowerCase(Locale.ROOT).contains(needle))
                .sorted(Comparator.comparing(ScenarioParamsOverlay::enchantmentName).thenComparing(ResourceLocation::compareTo))
                .toList();
        list.setItems(filtered);
        list.setSelectedIndex(selected == null ? 0 : Math.max(0, filtered.indexOf(selected)));
        list.setEmptyMessage(filtered.isEmpty()
                ? ScenarioSession.text("params.search_empty")
                : Component.empty());
        steppers.values().forEach(pair -> pair.setVisible(false));
        layoutSteppers();
    }

    private void changeLevel(ResourceLocation id, int delta) {
        int next = Math.clamp(levels.getOrDefault(id, 0) + delta, 0, maxLevels.get(id));
        if (next == 0) levels.remove(id);
        else levels.put(id, next);
        updateAvailability(id);
        changed.run();
    }

    private void updateAvailability(ResourceLocation id) {
        Steppers pair = steppers.get(id);
        int level = levels.getOrDefault(id, 0);
        pair.decrease().setEnabled(level > 0);
        pair.increase().setEnabled(level < maxLevels.get(id));
    }

    private void layoutSteppers() {
        clearButton.setEnabled(!levels.isEmpty());
        List<ResourceLocation> visibleItems = list.items();
        for (int index = 0; index < visibleItems.size(); index++) {
            Steppers pair = steppers.get(visibleItems.get(index));
            UiRect row = Objects.requireNonNull(list.rowBounds(index));
            UiRect visible = list.visibleRowBounds(index);
            int x = steppersLeft(row);
            int y = row.y() + (row.height() - STEPPER_SIZE) / 2;
            boolean fits = visible != null && x >= visible.x()
                    && y >= visible.y() && y + STEPPER_SIZE <= visible.bottom();
            pair.setVisible(fits);
            if (fits) {
                pair.decrease().setBounds(x, y, STEPPER_SIZE, STEPPER_SIZE);
                pair.increase().setBounds(row.right() - STEPPER_GAP - STEPPER_SIZE, y, STEPPER_SIZE, STEPPER_SIZE);
            }
        }
    }

    private int steppersLeft(UiRect row) {
        return row.right() - STEPPER_SIZE * 2 - readoutWidth - STEPPER_GAP * 3;
    }

    private static String levelLabel(int level, int maxLevel) {
        return level + "/" + maxLevel;
    }

    private void renderRow(GuiGraphics graphics, Font font, ResourceLocation id, int index, UiRect row,
                           boolean selected, boolean hovered, boolean focused) {
        int level = levels.getOrDefault(id, 0);
        var colors = UiTextScheme.PARCHMENT;
        // 已选行整行提亮并带左侧强调条，让「哪些附魔已生效」在长列表里一眼可辨。
        if (level > 0) {
            graphics.fill(row.x() + 1, row.y() + 1, row.right() - 1, row.bottom() - 1, JournalPalette.CARD_SUBTLE_LIGHT);
            graphics.fill(row.x() + 1, row.y() + 2, row.x() + 1 + ACCENT_STRIPE_WIDTH, row.bottom() - 2,
                    JournalPalette.SELECTED_BAR);
        }
        int textY = row.y() + (row.height() - font.lineHeight) / 2;
        int nameX = row.x() + ROW_GAP + ACCENT_STRIPE_WIDTH;
        int steppersX = steppersLeft(row);
        int nameWidth = Math.max(0, steppersX - nameX - ROW_GAP);
        String name = ScenarioLabel.clipWithEllipsis(font, ScenarioParamsOverlay.enchantmentName(id), nameWidth);
        graphics.drawString(font, name, nameX, textY, selected || level > 0 ? JournalTextColors.SELECTED : colors.body(), false);

        String readout = levelLabel(level, maxLevels.get(id));
        int readoutLeft = steppersX + STEPPER_SIZE + STEPPER_GAP;
        if (level > 0) {
            int chipWidth = Math.max(readoutWidth, font.width(readout)) + CHIP_PADDING * 2;
            int chipX = readoutLeft + (readoutWidth - font.width(readout)) / 2 - CHIP_PADDING;
            JournalPalette.drawTagChip(graphics, new UiRect(chipX, textY - 1, chipWidth, font.lineHeight + 1),
                    JournalPalette.CHIP_BG, JournalPalette.CHIP_BORDER);
        }
        int readoutX = readoutLeft + (readoutWidth - font.width(readout)) / 2;
        graphics.drawString(font, readout, readoutX, textY, level > 0 ? JournalTextColors.SELECTED : colors.label(), false);
    }

    void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        drawHeading(graphics, font);
        clearButton.render(graphics, font, pointer);
        search.render(graphics, font, pointer);
        list.render(graphics, font, pointer);
        for (UiControl action : rowActions) action.render(graphics, font, pointer);
    }

    /** 分区标题与「已选 n」计数胶囊；清空按钮由控件自身绘制在标题行右端。 */
    private void drawHeading(GuiGraphics graphics, Font font) {
        UiRect heading = clearButton.bounds();
        int textY = heading.y() + (heading.height() - font.lineHeight) / 2;
        int left = search.bounds().x();
        Component title = ScenarioSession.text("params.attribute.enchantments");
        graphics.drawString(font, title, left, textY, UiTextScheme.PARCHMENT.label(), false);
        Component count = ScenarioSession.text("params.enchantments_selected", selectedCount());
        int countWidth = font.width(count) + CHIP_PADDING * 2;
        int chipX = heading.x() - ROW_GAP - countWidth;
        if (chipX > left + font.width(title) + ROW_GAP) {
            JournalPalette.drawTagChip(graphics, new UiRect(chipX, textY - 1, countWidth, font.lineHeight + 1),
                    levels.isEmpty() ? JournalPalette.BADGE_NEUTRAL_BG : JournalPalette.CHIP_BG,
                    levels.isEmpty() ? JournalPalette.BADGE_NEUTRAL_BORDER : JournalPalette.CHIP_BORDER);
            graphics.drawString(font, count, chipX + CHIP_PADDING, textY,
                    levels.isEmpty() ? UiTextScheme.PARCHMENT.label() : JournalTextColors.SELECTED, false);
        }
    }

    @Override
    public UiChildren<UiInputTarget> inputChildren() {
        return children;
    }

    @Override
    public void advanceFrame(long nowMillis) {
        UiInputContainer.super.advanceFrame(nowMillis);
        layoutSteppers();
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
        if (hit == null) return null;
        int index = hit.rowIndex(list);
        if (index < 0) return hit;
        ResourceLocation id = list.items().get(index);
        int level = levels.getOrDefault(id, 0);
        List<Component> lines = new ArrayList<>();
        lines.add(ScenarioSession.text("params.enchant_level", ScenarioParamsOverlay.enchantmentName(id),
                        levelLabel(level, maxLevels.get(id)))
                .copy().withStyle(level > 0 ? TooltipBuilder.ACCENT : TooltipBuilder.BODY));
        if (JournalTooltipSpec.showAdvancedIds()) {
            lines.add(Component.literal(id.toString()).withStyle(TooltipBuilder.HINT));
        }
        return hit.withTextTooltip(lines, list.bounds());
    }

    @Override
    public boolean mouseScrolled(UiInputContext context, double scrollX, double scrollY) {
        if (context.hits(rowActions)) return list.mouseScrolled(context, scrollX, scrollY);
        return UiInputContainer.super.mouseScrolled(context, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        ResourceLocation selected = list.selectedItem();
        if (list.hasFocus() && selected != null) {
            boolean plus = key == GLFW.GLFW_KEY_KP_ADD
                    || key == GLFW.GLFW_KEY_EQUAL && (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
            boolean minus = key == GLFW.GLFW_KEY_KP_SUBTRACT || key == GLFW.GLFW_KEY_MINUS;
            if (plus || minus) {
                changeLevel(selected, plus ? 1 : -1);
                return true;
            }
        }
        return UiInputContainer.super.keyPressed(key, scan, modifiers);
    }
}
