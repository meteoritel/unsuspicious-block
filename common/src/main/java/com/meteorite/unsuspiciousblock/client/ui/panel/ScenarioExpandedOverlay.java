package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiLightbox;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.TooltipData;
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
                             Consumer<SimulationAssistTarget> recommendTarget) {
        UiLightbox[] boxRef = new UiLightbox[1];
        ScenarioLightboxContent[] scenarioRef = new ScenarioLightboxContent[1];

        Consumer<TooltipData> inspectFromScenario = itemData -> {
            UiLightbox box = boxRef[0];
            ScenarioLightboxContent board = scenarioRef[0];
            if (box == null || board == null) {
                return;
            }
            String storedKey = itemData.signature() != null ? itemData.signature().toStoredKey() : null;
            Supplier<@Nullable TooltipData> supplier = storedKey != null
                    ? () -> {
                        TooltipData latest = itemLookup.apply(storedKey);
                        return latest != null ? latest : itemData;
                    }
                    : () -> itemData;
            UiAction recommendAction = storedKey != null
                    ? () -> recommendTarget.accept(SimulationAssistTarget.item(storedKey))
                    : null;
            UiAction locateAction = storedKey != null
                    ? () -> locateTarget.accept("item", storedKey)
                    : null;
            UiAction backAction = () -> {
                box.setContent(board);
                box.setText(ScenarioSession.text("conditions.title", tableDisplayName), null);
            };
            ItemDetailLightboxContent detail = new ItemDetailLightboxContent(
                    tableId, supplier, recommendAction, backAction, locateAction);
            box.setContent(detail);
            box.setText(itemLightboxTitle(tableDisplayName, itemData), null);
        };

        ScenarioLightboxContent board = new ScenarioLightboxContent(
                tableId, overlays, locateTarget, viewDrops, itemLookup, inspectFromScenario);
        UiLightbox lightbox = new UiLightbox(LABELS, board, overlays::close);
        ScenarioUi.styleLightbox(lightbox);
        lightbox.setText(ScenarioSession.text("conditions.title", tableDisplayName), null);
        lightbox.setMaskClickCloses(false);
        boxRef[0] = lightbox;
        scenarioRef[0] = board;
        overlays.open(lightbox);
    }

    /**
     * 从物品网格直接打开物品完整获取详情灯箱。
     */
    static void openItemDetail(JournalOverlays overlays,
                               ResourceLocation tableId,
                               Component tableDisplayName,
                               TooltipData initialData,
                               Function<String, @Nullable TooltipData> itemLookup,
                               Consumer<SimulationAssistTarget> recommendTarget) {
        String storedKey = initialData.signature() != null ? initialData.signature().toStoredKey() : null;
        Supplier<@Nullable TooltipData> supplier = storedKey != null
                ? () -> {
                    TooltipData latest = itemLookup.apply(storedKey);
                    return latest != null ? latest : initialData;
                }
                : () -> initialData;
        UiAction recommendAction = storedKey != null
                ? () -> recommendTarget.accept(SimulationAssistTarget.item(storedKey))
                : null;

        ItemDetailLightboxContent detail = new ItemDetailLightboxContent(
                tableId, supplier, recommendAction, null, null);
        UiLightbox lightbox = new UiLightbox(LABELS, detail, overlays::close);
        ScenarioUi.styleLightbox(lightbox);
        lightbox.setText(itemLightboxTitle(tableDisplayName, initialData), null);
        lightbox.setMaskClickCloses(false);
        overlays.open(lightbox);
    }

    private static Component itemLightboxTitle(Component tableDisplayName, TooltipData data) {
        Component itemName = data.displayName() != null ? data.displayName() : data.stack().getHoverName();
        return Component.translatable(KEY_PREFIX + "lightbox.item_detail.title", itemName, tableDisplayName);
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("screen.unsuspiciousblock.lightbox." + key, args);
    }
}
