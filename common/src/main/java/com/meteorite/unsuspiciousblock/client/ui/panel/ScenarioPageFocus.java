package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiDocumentView;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiFocusState;
import com.meteorite.meteosuikit.api.input.UiFocusTarget;
import com.meteorite.meteosuikit.api.layout.UiDocumentTarget;
import com.meteorite.meteosuikit.api.layout.UiNode;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModifierRowKey;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.function.Consumer;

/** 书页的行与行首图标共用一个 Tab 位置，独立的行内动作各有自己的停靠点。 */
final class ScenarioPageFocus {
    private record Position(int row, int icon) {}

    private final class Target implements UiFocusTarget {
        private final UiFocusState state = new UiFocusState();
        private UiAction action;
        private Component name;
        private UiRect content;

        @Override public UiFocusState focusState() { return state; }
        @Override public Component accessibleName() { return name; }
        @Override public boolean activate() { action.run(); return true; }

        @Override
        public UiRect bounds() {
            return new UiRect(view.bounds().x() + content.x(), view.bounds().y() + content.y() - view.offset(),
                    content.width(), content.height());
        }

        @Override
        public void focusChanged(boolean focused) {
            if (focused) {
                selected = this;
                reveal();
            } else if (selected == this) {
                selected = null;
            }
        }

        void reveal() {
            int offset = view.offset();
            if (content.y() < offset || content.height() >= view.bounds().height()) {
                view.setOffset(content.y());
            } else if (content.bottom() > offset + view.bounds().height()) {
                view.setOffset(content.bottom() - view.bounds().height());
            }
        }
    }

    private UiDocumentView view;
    private SequencedMap<Object, Target> targets = new LinkedHashMap<>();
    private final Map<Object, Integer> anchors = new LinkedHashMap<>();
    private @Nullable Target selected;
    private long revision;

    void update(UiDocumentView document, List<UiNode> nodes, boolean sameTable) {
        view = document;
        Map<Object, Target> previous = sameTable ? targets : Map.of();
        targets = new LinkedHashMap<>();
        revision++;
        anchors.clear();
        // 文档排版会折行并略过留白，行标签对象在本次布局中保持身份。
        var layout = new IdentityHashMap<Component, UiRect>();
        for (var block : document.layoutNodes().getFirst().children()) {
            layout.put(block.text(), block.rect());
        }
        for (int i = 0; i < nodes.size(); i++) {
            if (!(nodes.get(i) instanceof UiNode.Row row)) continue;
            var screen = layout.get(row.text());
            if (screen == null) continue;
            var content = new UiRect(screen.x() - view.bounds().x(), screen.y() - view.bounds().y() + view.offset(),
                    screen.width(), screen.height());
            if (row.payload() instanceof ModifierRowKey || row.payload() == ScenarioPageBuilder.Heading.SECTION_MODIFIERS) {
                anchors.put(row.payload(), content.y());
            }
            if (row.action() != null) {
                Object key = row.payload() instanceof ModifierRowKey || row.payload() instanceof ScenarioPageBuilder.Heading heading
                        && heading != ScenarioPageBuilder.Heading.ENTRY ? row.payload() : new Position(i, -1);
                add(previous, key, content, row.text(), row.action());
            }
            for (int j = 0; j < row.icons().size(); j++) {
                var icon = row.icons().get(j);
                if (icon.action() == null || icon.action() == row.action()) continue;
                var name = icon.tooltip().isEmpty() ? row.text() : icon.tooltip().getFirst();
                add(previous, new Position(i, j), content, name, icon.action());
            }
        }
        if (selected != null && selected.isFocusVisible() && targets.containsValue(selected)) selected.reveal();
    }

    private void add(Map<Object, Target> previous, Object key, UiRect rect, Component label, UiAction action) {
        var target = previous.get(key);
        if (target == null) target = new Target();
        target.name = label;
        target.action = action;
        target.content = rect;
        targets.put(key, target);
    }

    long revision() { return revision; }
    boolean hasFocus() { return selected != null; }
    boolean hasVisibleFocus() { return selected != null && selected.isFocusVisible(); }

    void addTargets(Consumer<UiFocusTarget> out) {
        if (targets.isEmpty() && view != null) out.accept(view);
        targets.values().forEach(out);
    }

    boolean locate(Object key) {
        Integer offset = anchors.get(key);
        if (offset == null) return false;
        if (key instanceof ModifierRowKey && (!targets.containsKey(key) || !targets.get(key).focusState().request())) {
            return false;
        }
        view.setOffset(Math.max(0, offset - 2));
        return true;
    }

    boolean highlights(UiDocumentTarget target) {
        return selected != null && selected.isFocusVisible() && target.hit().action() == selected.action
                && target.contentBounds().y() >= selected.content.y()
                && target.contentBounds().y() < selected.content.bottom();
    }

    boolean keyPressed(int key) {
        if (selected == null) return false;
        var scope = selected.focusState().scope();
        if (scope == null) return false;
        return switch (key) {
            case GLFW.GLFW_KEY_UP -> scope.focus().moveFocus(-1);
            case GLFW.GLFW_KEY_DOWN -> scope.focus().moveFocus(1);
            case GLFW.GLFW_KEY_HOME -> targets.firstEntry().getValue().focusState().request();
            case GLFW.GLFW_KEY_END -> targets.lastEntry().getValue().focusState().request();
            case GLFW.GLFW_KEY_PAGE_UP, GLFW.GLFW_KEY_PAGE_DOWN -> {
                int step = key == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1;
                view.setOffset(view.offset() + step * view.bounds().height());
                yield true;
            }
            default -> false;
        };
    }
}
