package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiLightbox;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioRecommendationOverlay;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.TooltipData;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModifierRowKey;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 考古笔记灯箱统一装配器：提供宽屏交互条件工作台与物品完整获取详情视图，并支持在同灯箱内无缝切换。
 */
final class ScenarioExpandedOverlay {
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    /** 灯箱通用文案：外壳的按钮与 tooltip 全部经由它取本地化文本；实例无状态，可复用。 */
    static final UiLightbox.Labels LABELS = new UiLightbox.Labels() {
        @Override
        public Component close() {
            return text("close");
        }

        @Override
        public Component zoomIn() {
            return text("zoom_in");
        }

        @Override
        public Component zoomOut() {
            return text("zoom_out");
        }

        @Override
        public Component fit() {
            return ScenarioSession.text("frame.reset");
        }

        @Override
        public Component panLock() {
            return ScenarioSession.text("frame.pan_lock");
        }

        @Override
        public Component panUnlock() {
            return ScenarioSession.text("frame.pan_unlock");
        }

        @Override
        public Component previous() {
            return text("previous");
        }

        @Override
        public Component next() {
            return text("next");
        }

        @Override
        public Component position(int index, int total) {
            return text("position", index, total);
        }
    };

    private ScenarioExpandedOverlay() {
    }

    /**
     * 打开宽屏交互式条件工作台灯箱；点击已发现的复杂候选物品可在同一灯箱内切换至物品详情并返回。
     */
    static void openScenario(JournalOverlays overlays,
                             ResourceLocation tableId,
                             Component tableDisplayName,
                             BiConsumer<String, String> locateTarget,
                             Runnable viewDrops,
                             Function<String, @Nullable TooltipData> itemLookup,
                             @Nullable ModifierRowKey source) {
        var view = new ScenarioView(overlays, tableId, tableDisplayName, locateTarget, viewDrops, itemLookup);
        if (source != null) view.board.focusModifier(source);
        view.open();
    }

    private static final class ScenarioView {
        private final JournalOverlays overlays;
        private final ResourceLocation tableId;
        private final Component tableDisplayName;
        private final BiConsumer<String, String> locateTarget;
        private final Function<String, @Nullable TooltipData> itemLookup;
        private final Consumer<SimulationAssistTarget> recommendTarget;
        private final ScenarioLightboxContent board;
        private final UiLightbox lightbox;
        private boolean inspectingItem;

        private ScenarioView(JournalOverlays overlays, ResourceLocation tableId, Component tableDisplayName,
                             BiConsumer<String, String> locateTarget, Runnable viewDrops,
                             Function<String, @Nullable TooltipData> itemLookup) {
            this.overlays = overlays;
            this.tableId = tableId;
            this.tableDisplayName = tableDisplayName;
            this.locateTarget = locateTarget;
            this.itemLookup = itemLookup;
            this.recommendTarget = target -> ScenarioRecommendationOverlay.push(overlays, tableId, target);
            board = new ScenarioLightboxContent(
                    tableId, overlays, locateTarget, viewDrops, itemLookup, this::inspectItem, recommendTarget);
            lightbox = createLightbox(overlays, board, boardTitle());
        }

        private void open() {
            overlays.open(lightbox, this::handleEscape);
        }

        private Component boardTitle() {
            return ScenarioSession.text("conditions.title", tableDisplayName);
        }

        private void inspectItem(TooltipData itemData) {
            String storedKey = itemData.signature() != null ? itemData.signature().toStoredKey() : null;
            UiAction locateAction = storedKey != null
                    ? () -> locateTarget.accept("item", storedKey)
                    : null;
            lightbox.setContent(itemDetail(tableId, itemData, itemLookup, recommendTarget, this::back, locateAction));
            lightbox.setText(itemLightboxTitle(tableDisplayName, itemData), null);
            lightbox.inputScope().invalidateFocus();
            inspectingItem = true;
        }

        private void back() {
            board.retainPositionOnNextFit();
            lightbox.setContent(board);
            lightbox.setText(boardTitle(), null);
            lightbox.inputScope().invalidateFocus();
            inspectingItem = false;
        }

        private boolean handleEscape() {
            if (inspectingItem) {
                back();
                return true;
            }
            return board.handleEscape();
        }
    }

    /**
     * 从物品网格直接打开物品完整获取详情灯箱。
     */
    static void openItemDetail(JournalOverlays overlays,
                               ResourceLocation tableId,
                               Component tableDisplayName,
                               TooltipData initialData,
                               Function<String, @Nullable TooltipData> itemLookup) {
        ItemDetailLightboxContent detail = itemDetail(tableId, initialData, itemLookup,
                target -> ScenarioRecommendationOverlay.push(overlays, tableId, target), null, null);
        overlays.open(createLightbox(overlays, detail, itemLightboxTitle(tableDisplayName, initialData)));
    }

    private static ItemDetailLightboxContent itemDetail(ResourceLocation tableId, TooltipData initialData,
                                                         Function<String, @Nullable TooltipData> itemLookup,
                                                         Consumer<SimulationAssistTarget> recommendTarget,
                                                         @Nullable UiAction backAction, @Nullable UiAction locateAction) {
        String storedKey = initialData.signature() != null ? initialData.signature().toStoredKey() : null;
        Supplier<@Nullable TooltipData> supplier = storedKey != null
                ? () -> itemLookup.apply(storedKey)
                : () -> initialData;
        UiAction recommendAction = storedKey != null
                ? () -> recommendTarget.accept(SimulationAssistTarget.item(storedKey))
                : null;

        return new ItemDetailLightboxContent(tableId, supplier, recommendAction, backAction, locateAction);
    }

    private static UiLightbox createLightbox(JournalOverlays overlays, LightboxBoardContent content, Component title) {
        UiLightbox lightbox = new UiLightbox(LABELS, content, overlays::close);
        ScenarioUi.styleLightbox(lightbox);
        lightbox.setText(title, null);
        return lightbox;
    }

    private static Component itemLightboxTitle(Component tableDisplayName, TooltipData data) {
        Component itemName = data.displayName() != null ? data.displayName() : data.stack().getHoverName();
        return Component.translatable(KEY_PREFIX + "lightbox.item_detail.title", itemName, tableDisplayName);
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("screen.unsuspiciousblock.lightbox." + key, args);
    }
}
