package com.meteorite.unsuspiciousblock.client.ui.overlay;

import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiOverlay;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.render.UiLayer;
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.ui.support.ClientLootTableLanguageStore;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.meteorite.unsuspiciousblock.client.state.ScenarioSession.text;

/** 在同一目录条目中选择当代签发的调用，列表行身份用于实际点击与键盘导航。 */
public final class LootInvocationOverlay implements JournalOverlays.Surface, UiInputContainer {
    private static final int WIDTH = 274;
    private static final int ROW_HEIGHT = 27;
    private static final int INSET = 8;
    private static final int HEADER_HEIGHT = 24;
    private final JournalOverlays owner;
    private final Component tableName;
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiListView<Choice> choices;
    private final UiLayer layer;
    private UiRect bounds = new UiRect(0, 0, 1, 1);

    /** 可选的签发引用及该调用在父级抽取中的单次入口概率。 */
    public record Choice(String key, LootInvocationRef ref, @Nullable Probability probability) {
    }

    public LootInvocationOverlay(JournalOverlays owner, Component tableName, List<Choice> available,
                                 Consumer<LootInvocationRef> select) {
        this.owner = owner;
        this.tableName = tableName;
        choices = new UiListView<>(() -> UnsuspiciousUiTheme.PARCHMENT, this::renderChoice);
        choices.setLayoutKey("invocation:choices");
        choices.setItemKey(Choice::key).setItems(available).setRowHeight(ROW_HEIGHT);
        choices.setActivateOnSingleClick(true);
        choices.setOnActivate(choice -> {
            owner.close();
            select.accept(choice.ref());
        });
        children.add(choices);
        layer = new UiOverlay(this).layer(() -> new UiRect(0, 0, owner.width(), owner.height()), 0x88000000,
                (graphics, font, pointer, depth) -> render(graphics, font, pointer));
    }

    @Override
    public UiLayer layer() {
        return layer;
    }

    @Override
    public UiChildren<UiInputTarget> inputChildren() {
        return children;
    }

    @Override
    public void prepare(Font font) {
        int height = Math.min(owner.height() - INSET * 2,
                HEADER_HEIGHT + choices.items().size() * ROW_HEIGHT + INSET * 2);
        bounds = new UiRect((owner.width() - WIDTH) / 2, (owner.height() - height) / 2, WIDTH, height);
        choices.setBounds(bounds.x() + INSET, bounds.y() + HEADER_HEIGHT, WIDTH - INSET * 2,
                height - HEADER_HEIGHT - INSET);
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        var hit = UiInputContainer.super.hitTest(x, y);
        if (hit == null) return null;
        for (var row : hit.rows()) {
            if (row.owner() == choices) {
                var choice = choices.items().get(row.index());
                return JournalRichTooltip.attach(hit, JournalTooltipSpec.of(describe(choice.ref().address(), choice.probability())));
            }
        }
        return hit;
    }

    private void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        ScenarioUi.renderPage(graphics, bounds);
        var title = text("invocation.choose_table", tableName);
        graphics.drawString(font, font.plainSubstrByWidth(title.getString(), WIDTH - INSET * 2),
                bounds.x() + INSET, bounds.y() + INSET, UiTextScheme.PARCHMENT.title(), false);
        choices.render(graphics, font, pointer);
        if (pointer.allowsTooltip() && pointer.hit() != null) {
            UiTooltipPresenter.render(graphics, font, pointer.hit(), UnsuspiciousUiTheme.PARCHMENT.tooltipSkin(),
                    (int) pointer.x(), (int) pointer.y());
        }
    }

    private void renderChoice(GuiGraphics graphics, Font font, Choice choice, int index, UiRect row,
                              boolean selected, boolean hovered, boolean focused) {
        var address = choice.ref().address();
        Component label = address.path().isEmpty() ? mode(address)
                : text("invocation.call", index + 1, mode(address));
        if (choice.probability() != null) label = text("invocation.with_probability", label,
                JournalProbability.card(choice.probability()));
        int color = selected ? JournalTextColors.SELECTED : UiTextScheme.PARCHMENT.body();
        int width = row.width() - INSET;
        graphics.drawString(font, font.plainSubstrByWidth(label.getString(), width),
                row.x() + INSET / 2, row.y() + 3, color, false);
        graphics.drawString(font, font.plainSubstrByWidth(route(address).getString(), width),
                row.x() + INSET / 2, row.y() + 15, UiTextScheme.PARCHMENT.hint(), false);
    }

    /** 调用的出栈阶段短名。 */
    public static Component mode(LootInvocationAddress address) {
        if (address.kind() == LootInvocationAddress.Kind.PREVIEW && !address.path().isEmpty()) {
            return text("invocation.mode.preview_child");
        }
        return text("invocation.mode." + address.mode().name().toLowerCase(Locale.ROOT));
    }

    /** 当前口径、物理路径和可用的入口测量。 */
    public static List<Component> describe(LootInvocationAddress address, @Nullable Probability probability) {
        var result = JournalTooltipSpec.builder();
        result.line(mode(address), TooltipBuilder.TITLE);
        var scope = address.kind() == LootInvocationAddress.Kind.PREVIEW ? "preview"
                : address.path().isEmpty() ? "final" : "child";
        result.line(text("invocation.scope." + scope), TooltipBuilder.LABEL);
        result.line(route(address), TooltipBuilder.BODY);
        for (var edge : address.path()) {
            result.line(text("invocation.position", ClientLootTableLanguageStore.displayName(edge.source()),
                    edge.position()), TooltipBuilder.HINT);
        }
        if (probability != null) JournalProbability.appendSummary(result, JournalProbability.Scope.CHILD, probability);
        return result.build().lines();
    }

    private static Component route(LootInvocationAddress address) {
        if (address.path().isEmpty()) return ClientLootTableLanguageStore.displayName(address.rootTable());
        var parents = address.path().stream().map(edge -> ClientLootTableLanguageStore.displayName(edge.source()).getString())
                .collect(Collectors.joining(" → "));
        return Component.literal(parents + " → ").append(ClientLootTableLanguageStore.displayName(address.tableId()));
    }
}
