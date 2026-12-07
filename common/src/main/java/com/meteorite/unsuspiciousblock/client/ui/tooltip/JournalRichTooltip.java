package com.meteorite.unsuspiciousblock.client.ui.tooltip;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.render.UiRichTooltip;
import com.meteorite.meteosuikit.api.render.UiRichTooltip.LayoutSnapshot;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.meteosuikit.api.style.UiStyleSource;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import java.util.function.IntFunction;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/** 将笔记提示接入 UI Kit，并提供模组 Tooltip 图像解析。 */
public final class JournalRichTooltip {
    private static final String DEFAULT_OVERFLOW_KEY =
            "screen.unsuspiciousblock.archaeology_journal.tooltip.overflow_more";
    private static final DefaultOverflowHint DEFAULT_OVERFLOW_HINT = new DefaultOverflowHint(DEFAULT_OVERFLOW_KEY);

    private JournalRichTooltip() {
    }

    /** 将非空富提示绑定到命中结果，沿用宿主样式并补充默认的本地化溢出提示。 */
    public static UiPointerHit attach(UiPointerHit hit, @Nullable UiRichTooltipSpec spec, UiStyleSource style) {
        if (spec == null || spec.isEmpty()) {
            return hit;
        }
        return hit.withPresentation(UiRichTooltip.presentation(withDefaultOverflow(spec), style, ModTooltipComponents::create));
    }

    /** 为纯文本提示补充富提示呈现，保留已有的自定义呈现。 */
    public static UiPointerHit attachText(UiPointerHit hit, UiStyleSource style) {
        if (hit.presentation() != null || hit.tooltip() == null || hit.tooltip().tooltip().isEmpty()) {
            return hit;
        }
        return attach(hit, UiRichTooltipSpec.of(hit.tooltip().tooltip()), style);
    }

    /** 从指针命中读取实际生效的提示规格，供探针检查。 */
    @SuppressWarnings("unused") // 战利品界面探针通过 AutoJS 调用。
    public static @Nullable UiRichTooltipSpec extractSpec(@Nullable UiPointerHit hit) {
        return UiRichTooltip.extractSpec(hit);
    }

    /** 使用笔记提示主题和模组图像解析器检查完整 GUI 内的提示布局。 */
    @SuppressWarnings("unused") // 战利品界面探针通过 AutoJS 调用。
    public static @Nullable LayoutSnapshot inspect(Font font, UiRichTooltipSpec spec, int guiWidth, int guiHeight) {
        return UiRichTooltip.inspect(font, new UiRect(0, 0, guiWidth, guiHeight), withDefaultOverflow(spec),
                UnsuspiciousUiTheme.JOURNAL_TOOLTIP, ModTooltipComponents::create);
    }

    /** 返回规格携带的默认溢出提示键，未携带默认提示时返回 {@code null}。 */
    @SuppressWarnings("unused") // 战利品界面探针通过 AutoJS 调用。
    public static @Nullable String overflowHintKey(@Nullable UiRichTooltipSpec spec) {
        return spec != null && spec.overflowHint() instanceof DefaultOverflowHint(var key) ? key : null;
    }

    private static UiRichTooltipSpec withDefaultOverflow(UiRichTooltipSpec spec) {
        if (spec.overflowHint() != null) {
            return spec;
        }
        return new UiRichTooltipSpec(spec.entries(), spec.image(), DEFAULT_OVERFLOW_HINT, spec.clientImage());
    }

    private record DefaultOverflowHint(String key) implements IntFunction<Component> {
        @Override
        public Component apply(int omitted) {
            return Component.translatable(key, omitted).withStyle(TooltipBuilder.ACCENT);
        }
    }
}
