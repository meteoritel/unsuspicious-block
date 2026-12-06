package com.meteorite.unsuspiciousblock.client.ui.overlay;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiDocumentView;
import com.meteorite.meteosuikit.api.control.UiOverlay;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiNode;
import com.meteorite.meteosuikit.api.render.UiLayer;
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.meteosuikit.api.text.TextMeasurer;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.network.payload.ScenarioSelection;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.TreeSet;

import static com.meteorite.unsuspiciousblock.client.state.ScenarioSession.text;

/**
 * 推荐输入的模态预览：请求和应用分离，关闭、过期及切表后不接收旧答复。
 */
public final class ScenarioRecommendationOverlay implements JournalOverlays.Surface, UiInputContainer {
    private final JournalOverlays owner;
    private final ResourceLocation table;
    private final SimulationAssistTarget target;
    private ScenarioSelection original;
    private final ScenarioSession session;
    private final UiDocumentView document;
    private final UiControlGroup controls = new UiControlGroup();
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiLayer layer;
    private UiRect bounds = new UiRect(0, 0, 1, 1);
    @Nullable
    private ScenarioSelection displayed;
    private List<Component> displayedNotes = List.of();
    @Nullable
    private Component error;
    private String language = "";
    @Nullable
    private Font measuredFont;
    private boolean wasPending;
    private boolean wasStale;
    private boolean dirty = true;

    private ScenarioRecommendationOverlay(JournalOverlays owner, ResourceLocation table,
                                          SimulationAssistTarget target, ScenarioSelection original) {
        this.owner = owner;
        this.table = table;
        this.target = target;
        this.original = original;
        session = JournalClientConnection.scenario();
        document = new UiDocumentView(TextMeasurer.of(Minecraft.getInstance().font),
                () -> UnsuspiciousUiTheme.PARCHMENT, text("recommend.title"));
        document.setScrollStep(24);
        children.add(document);
        children.add(controls);
        layer = owner.layer(new UiOverlay(this),
                (graphics, font, pointer, depth) -> render(graphics, font, pointer));
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT);
    }

    /** 以当前选择为推荐基准，仅在会话可以构造该表的选择时打开预览。 */
    public static void open(JournalOverlays owner, ResourceLocation table, SimulationAssistTarget target) {
        var original = JournalClientConnection.scenario().requestOf(table);
        if (original == null) {
            return;
        }
        var overlay = new ScenarioRecommendationOverlay(owner, table, target, original);
        owner.open(overlay);
        overlay.session.requestAssist(table, target);
    }

    /** 在当前覆盖面上打开推荐预览，关闭时恢复下层。 */
    public static void push(JournalOverlays owner, ResourceLocation table, SimulationAssistTarget target) {
        var original = JournalClientConnection.scenario().requestOf(table);
        if (original == null) return;
        var overlay = new ScenarioRecommendationOverlay(owner, table, target, original);
        owner.push(overlay);
        overlay.session.requestAssist(table, target);
    }

    private void sync(Font font) {
        int width = Math.clamp(owner.width() - 20, 1, 300);
        int height = Math.clamp(owner.height() - 20, 1, 230);
        UiRect nextBounds = new UiRect((owner.width() - width) / 2, (owner.height() - height) / 2, width, height);
        boolean pending = session.assistPending();
        var current = session.requestOf(table);
        boolean stale = !original.equals(current);
        var recommendation = stale ? null : session.recommendation(table);
        List<Component> notes = session.notesFor(table);
        String nextLanguage = Minecraft.getInstance().getLanguageManager().getSelected();
        if (!dirty && bounds.equals(nextBounds) && displayed == recommendation && displayedNotes.equals(notes)
                && wasPending == pending && wasStale == stale && language.equals(nextLanguage) && measuredFont == font) {
            return;
        }
        dirty = false;
        displayed = recommendation;
        displayedNotes = notes;
        wasPending = pending;
        wasStale = stale;
        language = nextLanguage;
        measuredFont = font;
        bounds = nextBounds;
        document.setBounds(bounds.x() + 8, bounds.y() + 26, Math.max(1, width - 16), Math.max(1, height - 55));
        updateDocument(recommendation, notes, pending, stale);
        updateControls(font, recommendation != null && !pending && error == null, !pending && current != null);
    }

    private void updateDocument(@Nullable ScenarioSelection recommendation, List<Component> notes,
                                boolean pending, boolean stale) {
        List<Component> content = new ArrayList<>();
        var snapshot = session.snapshot(table);
        String kind = target.kind() == SimulationAssistTarget.Kind.CHILD_TABLE ? "table" : "item";
        String value = target.value();
        boolean advanced = JournalTooltipSpec.showAdvancedIds();
        if (target.kind() == SimulationAssistTarget.Kind.BRANCH && snapshot != null) {
            var branch = snapshot.descriptor().branches().stream().filter(b -> b.reference().equals(target.value())).findFirst().orElse(null);
            if (branch != null) {
                kind = branch.kind();
                value = branch.target();
            }
            if (advanced) {
                content.add(text("recommend.branch_scope", target.value()));
            }
        }
        if (snapshot != null) {
            var display = snapshot.target(kind, value);
            content.add(text("recommend.target", display.visible() ? display.name() : text("conditions.undiscovered")));
        }
        var witness = recommendation == null ? null : session.recommendationWitness(table);
        if (witness != null) {
            if (advanced) {
                content.add(text("recommend.path", witness.branchReference(), witness.pathId()));
            }
            if (!witness.itemSignature().isEmpty() && snapshot != null) {
                var display = snapshot.target("item", witness.itemSignature());
                content.add(text("recommend.actual_item", display.visible() ? display.name() : text("conditions.undiscovered")));
            }
        }
        if (error != null) {
            content.add(error);
        }
        if (stale) {
            content.add(text("assist_stale"));
        } else if (pending) {
            content.add(text("assist_pending"));
        } else if (recommendation != null) {
            appendComparison(content, Objects.requireNonNull(Objects.requireNonNull(snapshot).descriptor().options()), recommendation);
        } else if (notes.isEmpty()) {
            content.add(text("assist_invalid"));
        }
        if (!pending && !stale) {
            content.addAll(notes);
        }
        document.setContent(content.stream()
                .<UiNode>map(line -> new UiNode.Row(line, UiTextScheme.PARCHMENT.body()))
                .toList());
    }

    private void updateControls(Font font, boolean ready, boolean canRequest) {
        controls.beginUpdate();
        int x = bounds.x() + 8;
        int y = bounds.bottom() - 22;
        int gap = 4;
        int width = Math.max(0, bounds.width() - 16);
        int secondaryWidth = Math.max(0, (width - gap * 2) / 4);
        if (ready) {
            int primaryWidth = Math.max(0, width - (secondaryWidth + gap) * 2);
            UiControl apply = button(font, "apply", text("recommend.apply_calculate"), x, y, primaryWidth,
                    () -> submit(session::applyRecommendationAndSimulate));
            apply.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.PRIMARY);
            button(font, "save", text("params.apply_only"), x + primaryWidth + gap, y, secondaryWidth,
                    () -> submit(session::applyRecommendation));
        } else {
            int retryWidth = Math.max(0, width - secondaryWidth - gap);
            button(font, "retry", text("recommend.retry"), x, y, retryWidth, this::retry).setEnabled(canRequest);
        }
        button(font, "cancel", Component.translatable("gui.cancel"), x + width - secondaryWidth, y, secondaryWidth,
                owner::pop);
        controls.endUpdate();
    }

    private void retry() {
        var current = session.requestOf(table);
        if (current == null) return;
        original = current;
        error = null;
        session.requestAssist(table, target);
        dirty = true;
    }

    private void submit(Function<ResourceLocation, ScenarioSession.CommitResult> apply) {
        var result = apply.apply(table);
        if (result.applied()) {
            owner.pop();
        } else {
            error = result.error();
            dirty = true;
        }
    }

    private UiControl button(Font font, String key, Component label, int x, int y, int width, UiAction action) {
        UiControl control = controls.obtain(key);
        control.setBounds(x, y, width, 16);
        control.configure(font, label, null, List.of(), action);
        control.setFocusable(true);
        control.setAccessibleName(label);
        return control;
    }

    private void appendComparison(List<Component> content, SimulationOptions options, ScenarioSelection recommendation) {
        content.add(text("recommend.compare"));
        boolean anyDiff = appendConditionDiff(content, options.conditions(),
                original.enabledConditions(), recommendation.enabledConditions(), original.disabledMods(), recommendation.disabledMods());
        for (var source : options.controls().mods().entrySet()) {
            if (original.disabledMods().contains(source.getKey()) && !recommendation.disabledMods().contains(source.getKey())) {
                anyDiff = true;
                content.add(text("scope.recommend_include", source.getValue()));
            }
        }
        if (!original.toolId().equals(recommendation.toolId())) {
            anyDiff = true;
            content.add(text("recommend.change", text("params.tool"),
                    toolName(original.toolId()), toolName(recommendation.toolId())));
        }
        if (Float.compare(original.luck(), recommendation.luck()) != 0) {
            anyDiff = true;
            content.add(text("recommend.change", text("params.luck"),
                    ProbabilityFormat.formatLuck(original.luck()),
                    ProbabilityFormat.formatLuck(recommendation.luck())));
        }
        Set<ResourceLocation> enchantments = new TreeSet<>(Comparator.comparing(ResourceLocation::toString));
        enchantments.addAll(original.toolEnchantments().keySet());
        enchantments.addAll(recommendation.toolEnchantments().keySet());
        for (var enchantment : enchantments) {
            int before = original.toolEnchantments().getOrDefault(enchantment, 0);
            int after = recommendation.toolEnchantments().getOrDefault(enchantment, 0);
            if (before != after) {
                anyDiff = true;
                content.add(text("recommend.change", ScenarioParamsOverlay.enchantmentName(enchantment),
                        before, after));
            }
        }
        if (!anyDiff) {
            content.add(text("recommend.already_satisfied"));
        }
    }

    private static boolean appendConditionDiff(List<Component> content, List<ConditionOption> conditions,
                                               List<String> current, List<String> recommended,
                                               List<String> originallyDisabled, List<String> disabled) {
        if (conditions.isEmpty()) {
            return false;
        }
        Set<String> currentSet = new LinkedHashSet<>(current);
        Set<String> recommendedSet = new LinkedHashSet<>(recommended);
        boolean anyDiff = false;
        for (ConditionOption option : conditions) {
            if (option.inverted() || !option.active(disabled)) continue;
            Boolean was = option.active(originallyDisabled) ? option.outcome(currentSet) : null;
            Boolean will = option.outcome(recommendedSet);
            if (Objects.equals(was, will)) {
                continue;
            }
            anyDiff = true;
            content.add(text("recommend.change", ScenarioLabel.optionLabel(option),
                    ScenarioControlsView.state(was), ScenarioControlsView.state(will)));
        }
        return anyDiff;
    }

    private static Component toolName(ResourceLocation id) {
        return new ItemStack(BuiltInRegistries.ITEM.get(id)).getHoverName();
    }

    private void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        ScenarioUi.renderPage(graphics, bounds);
        graphics.drawString(font, text("recommend.title"), bounds.x() + 8, bounds.y() + 8, UiTextScheme.PARCHMENT.title(), false);
        document.render(graphics, font, pointer);
        controls.render(graphics, font, pointer);
        if (pointer.allowsTooltip() && pointer.hit() != null) UiTooltipPresenter.render(graphics, font, pointer.hit(),
                UnsuspiciousUiTheme.PARCHMENT.tooltipSkin(), (int) pointer.x(), (int) pointer.y());
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        var hit = UiInputContainer.super.hitTest(x, y);
        return hit == null ? null : JournalRichTooltip.attachText(hit);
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
        sync(font);
    }

    @Override
    public void invalidateResources() {
        dirty = true;
        document.invalidateLayout();
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN) {
            int direction = key == GLFW.GLFW_KEY_PAGE_DOWN ? 1 : -1;
            document.setOffset(document.offset() + direction * document.bounds().height());
            return true;
        }
        return UiInputContainer.super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void closed() {
        session.cancelAssist();
    }
}
