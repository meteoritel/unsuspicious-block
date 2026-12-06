package com.meteorite.unsuspiciousblock.client.ui.screen;

import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiModal;
import com.meteorite.meteosuikit.api.control.UiModalStack;
import com.meteorite.meteosuikit.api.style.UiStyleSource;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.ui.text.EllipsisText;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.Preview;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** 规则页与单表操作共用的服务端收录预览。 */
final class LootTrackingPreviewDialog {
    static final String KEY = "unsuspiciousblock.config.loot_tracking.";

    private record PreviewRow(Component text, int color) {}

    private LootTrackingPreviewDialog() {}

    static void open(UiModalStack modals, Supplier<? extends UiStyleSource> theme, Font font,
                     int screenHeight, Preview preview, Runnable apply) {
        UiTextScheme colors = theme.get() == UnsuspiciousUiTheme.PARCHMENT ? UiTextScheme.PARCHMENT : UiTextScheme.DARK;
        List<PreviewRow> rows = new ArrayList<>();
        if (!preview.added().isEmpty() || !preview.removed().isEmpty() || !preview.changedPositions().isEmpty()) {
            rows.add(new PreviewRow(Component.translatable(KEY + "preview.summary",
                    preview.added().size(), preview.removed().size(), preview.changedPositions().size()),
                    colors.title()));
        }
        append(rows, "preview.added", preview.added(), colors.positive());
        append(rows, "preview.removed", preview.removed(), colors.negative());
        append(rows, "preview.positions", preview.changedPositions(), colors.accent());
        append(rows, "preview.parents", preview.parents(), colors.label());
        preview.foldedHosts().forEach(host -> rows.add(new PreviewRow(Component.translatable(
                "screen.unsuspiciousblock.loot_table_management.folded_host", host.toString()), colors.label())));
        append(rows, "preview.unmatched", preview.unmatchedSelectors(), colors.accent());
        append(rows, "preview.merged", preview.mergedVariants(), colors.accent());
        if (rows.isEmpty()) {
            rows.add(new PreviewRow(Component.translatable(KEY + "preview.no_change"), colors.label()));
        }
        UiListView<PreviewRow> changes = new UiListView<>(theme, (graphics, rowFont, row, index, bounds, selected, hovered, focused) ->
                graphics.drawString(rowFont, EllipsisText.fit(rowFont, row.text().getString(), bounds.width()),
                        bounds.x(), bounds.y() + 4, row.color(), false));
        changes.setItems(rows);
        changes.setRowHeight(16);
        int maxListHeight = Math.max(26, screenHeight - 92);
        modals.push(UiModal.create(theme, font)
                .title(Component.translatable(KEY + "preview.title"))
                .preferredWidth(430)
                .contentWidget(changes, Math.clamp(rows.size() * 16L + 8L, 26, maxListHeight))
                .confirm(Component.translatable(KEY + "apply"), apply::run)
                .cancel(Component.translatable("gui.cancel")));
    }

    private static void append(List<PreviewRow> rows, String key, List<?> values, int color) {
        values.forEach(value -> rows.add(new PreviewRow(Component.translatable(KEY + key, value.toString()), color)));
    }
}
