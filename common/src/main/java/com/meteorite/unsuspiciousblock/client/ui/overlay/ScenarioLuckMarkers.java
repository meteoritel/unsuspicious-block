package com.meteorite.unsuspiciousblock.client.ui.overlay;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInteractionSession;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.number.UiScalarSlider;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.DoubleConsumer;

/** 模拟幸运轨道下方的门槛和玩家标记，共用滑条的数值投影。 */
final class ScenarioLuckMarkers implements UiInteractionSession.Target {
    private static final int GOLD_Y = 3;
    private static final int PLAYER_Y = 8;
    private static final int ZERO_LABEL_Y = 11;
    private static final int HIT_RADIUS = 6;
    private static final int PLAYER_BLUE = 0xFF336EAD;
    private static final double ZERO = ScenarioParams.DEFAULT_LUCK;

    private enum Kind {
        GATE("params.luck_marker.gate"),
        BONUS("params.luck_marker.bonus"),
        PLAYER("params.luck_marker.player");

        private final String key;

        Kind(String key) {
            this.key = key;
        }
    }

    private record Mark(double value, boolean gold, boolean player, List<Component> tooltip) {
    }

    private final UiScalarSlider slider;
    private final DoubleConsumer applyLuck;
    private @Nullable ScenarioTableSnapshot snapshot;
    private @Nullable Double playerLuck;
    private List<Mark> marks = List.of(new Mark(ZERO, false, false, zeroTooltip()));
    private @Nullable Mark pressed;
    private int trackLeft;
    private int trackWidth;
    private UiRect bounds = new UiRect(0, 0, 0, 0);

    ScenarioLuckMarkers(UiScalarSlider slider, DoubleConsumer applyLuck) {
        this.slider = slider;
        this.applyLuck = applyLuck;
    }

    static int height(Font font) {
        return ZERO_LABEL_Y + font.lineHeight + 1;
    }

    void prepare(@Nullable ScenarioTableSnapshot nextSnapshot, @Nullable Double nextPlayerLuck, int height) {
        trackLeft = slider.trackLeft();
        trackWidth = slider.trackWidth();
        bounds = new UiRect(slider.bounds().x(), slider.bounds().bottom(),
                slider.bounds().width(), height);
        if (nextSnapshot == snapshot && Objects.equals(nextPlayerLuck, playerLuck)) return;
        snapshot = nextSnapshot;
        playerLuck = nextPlayerLuck;

        var byValue = new TreeMap<Double, EnumSet<Kind>>();
        byValue.put(ZERO, EnumSet.noneOf(Kind.class));
        if (nextSnapshot != null) {
            for (var branch : nextSnapshot.descriptor().branches()) {
                var gate = branch.luck();
                if (gate.isTrivial() || !nextSnapshot.target(branch.kind(), branch.target()).visible()) continue;
                gate.minLuck().ifPresent(value -> add(byValue, value, Kind.GATE));
                gate.bonusRollsGate().ifPresent(value -> add(byValue, value, Kind.BONUS));
            }
        }
        if (nextPlayerLuck != null) add(byValue, nextPlayerLuck, Kind.PLAYER);

        var updated = new ArrayList<Mark>(byValue.size());
        byValue.forEach((value, kinds) -> {
            String display = ProbabilityFormat.formatLuck(value);
            List<Component> tooltip = kinds.isEmpty() ? zeroTooltip()
                    : kinds.stream().map(kind -> ScenarioSession.text(kind.key, display)).toList();
            updated.add(new Mark(value, kinds.contains(Kind.GATE) || kinds.contains(Kind.BONUS),
                    kinds.contains(Kind.PLAYER), tooltip));
        });
        marks = List.copyOf(updated);
    }

    /** 已发现的可见门槛数量；0 刻度与玩家标记不计入。 */
    int gateCount() {
        return (int) marks.stream().filter(Mark::gold).count();
    }

    /** 高于给定幸运的最近门槛；没有更高门槛时返回 {@code null}。 */
    @Nullable Double nextGateAbove(double value) {
        return marks.stream().filter(Mark::gold).map(Mark::value)
                .filter(gate -> gate > value).min(Double::compareTo).orElse(null);
    }

    private static void add(TreeMap<Double, EnumSet<Kind>> byValue, double value, Kind kind) {
        if (value >= LuckGrid.MIN_LUCK && value <= LuckGrid.MAX_LUCK) {
            byValue.computeIfAbsent(value == ZERO ? ZERO : value, ignored -> EnumSet.noneOf(Kind.class)).add(kind);
        }
    }

    private static List<Component> zeroTooltip() {
        return List.of(ScenarioSession.text("params.luck_short", ProbabilityFormat.formatLuck(ZERO)));
    }

    void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        int zero = (int) Math.round(markX(ZERO));
        int top = bounds.y();
        int referenceColor = UnsuspiciousUiTheme.PARCHMENT.textScheme().label();
        graphics.fill(zero, top + 1, zero + 1, top + ZERO_LABEL_Y - 1, referenceColor);
        graphics.drawString(font, "0", zero - font.width("0") / 2, top + ZERO_LABEL_Y, referenceColor, false);

        UiPointer local = pointer.forTarget(this);
        Mark hovered = local.contains(bounds) ? markerAt(local.x(), local.y()) : null;
        for (Mark mark : marks) {
            int x = (int) Math.round(markX(mark.value()));
            int radius = mark.equals(hovered) ? 2 : 1;
            if (mark.gold()) drawPoint(graphics, x, top + GOLD_Y, radius, JournalPalette.LOOT_BADGE_PARTIAL);
            if (mark.player()) drawPoint(graphics, x, top + PLAYER_Y, radius, PLAYER_BLUE);
        }
    }

    private static void drawPoint(GuiGraphics graphics, int x, int y, int radius, int color) {
        graphics.fill(x - radius, y - radius, x + radius + 1, y + radius + 1, color);
    }

    private double markX(double value) {
        return trackLeft + slider.window().fraction(value) * trackWidth;
    }

    private @Nullable Mark markerAt(double x, double y) {
        if (!bounds.contains(x, y)) return null;
        Mark closest = null;
        double bestDistance = HIT_RADIUS * HIT_RADIUS;
        double localY = y - bounds.y();
        for (Mark mark : marks) {
            double dx = x - markX(mark.value());
            double dy = Double.POSITIVE_INFINITY;
            if (mark.gold()) dy = Math.abs(localY - GOLD_Y);
            if (mark.player()) dy = Math.min(dy, Math.abs(localY - PLAYER_Y));
            if (mark.value() == ZERO) dy = Math.min(dy, Math.abs(localY - ZERO_LABEL_Y - 3));
            double distance = dx * dx + dy * dy;
            if (distance < bestDistance) {
                closest = mark;
                bestDistance = distance;
            }
        }
        return closest;
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        Mark mark = markerAt(x, y);
        return mark == null ? null : UiPointerHit.leaf(this, x, y).withTextTooltip(mark.tooltip(), bounds);
    }

    @Override
    public boolean mousePressed(UiInputContext context) {
        if (context.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        Mark mark = markerAt(context.pointerX(), context.pointerY());
        if (mark == null) return false;
        context.scope().interaction().begin(this, UiInteractionSession.Source.POINTER, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        pressed = mark;
        return true;
    }

    @Override
    public boolean mouseReleased(UiInputContext context) {
        Mark mark = markerAt(context.pointerX(), context.pointerY());
        if (mark != null && mark.equals(pressed)) applyLuck.accept(mark.value());
        return true;
    }

    @Override
    public void interactionEnded(UiInteractionSession.EndReason reason) {
        pressed = null;
    }
}
