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
    private static final int SEARCH_HEIGHT = 19;
    private static final int ROW_GAP = 4;
    private static final int STEPPER_SIZE = 16;
    private static final int STEPPER_GAP = 3;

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

    int preferredHeight() {
        // 以完整清单预留列表高度，避免搜索过程中输入框随过滤结果移动。
        return SEARCH_HEIGHT + ROW_GAP + maxLevels.size() * ROW_HEIGHT + list.viewportInset();
    }

    void setBounds(Font font, int x, int y, int width, int height) {
        readoutWidth = font.width(widestLevel);
        search.setBounds(x, y, width, SEARCH_HEIGHT);
        list.setBounds(x, search.bounds().bottom() + ROW_GAP, width, Math.max(0, height - SEARCH_HEIGHT - ROW_GAP));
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
        int textY = row.y() + (row.height() - font.lineHeight) / 2;
        int nameX = row.x() + ROW_GAP;
        int steppersX = steppersLeft(row);
        int nameWidth = Math.max(0, steppersX - nameX - ROW_GAP);
        String name = font.plainSubstrByWidth(ScenarioParamsOverlay.enchantmentName(id), nameWidth);
        var colors = UiTextScheme.PARCHMENT;
        graphics.drawString(font, name, nameX, textY, selected ? JournalTextColors.SELECTED : colors.body(), false);

        int level = levels.getOrDefault(id, 0);
        String readout = levelLabel(level, maxLevels.get(id));
        int readoutX = steppersX + STEPPER_SIZE + STEPPER_GAP + (readoutWidth - font.width(readout)) / 2;
        graphics.drawString(font, readout, readoutX, textY, level > 0 ? JournalTextColors.SELECTED : colors.label(), false);
    }

    void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        search.render(graphics, font, pointer);
        list.render(graphics, font, pointer);
        for (UiControl action : rowActions) action.render(graphics, font, pointer);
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
