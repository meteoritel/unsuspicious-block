package com.meteorite.unsuspiciousblock.client.ui.text;

import com.meteorite.meteosuikit.api.text.TextScroll;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/**
 * 固定宽度文本行的统一收尾：非悬停时以省略号裁剪，悬停时交回 kit 走马灯滚动看全文。
 *
 * <p>kit 的 {@code TextScroll.draw} 在超宽时只做 scissor 硬裁且非悬停不滚动，会把单词腰斩成半个；
 * 这里在绘制前把文本裁到可用宽度内，使 {@code TextScroll} 始终落在「宽度足够」分支，
 * 居中参数不再被丢弃，悬停滚动语义保持不变。</p>
 */
public final class EllipsisText {
    /** 统一省略号：单字符，与图集像素风格一致（kit 的 {@code trimToWidth} 用 ASCII 三点，此处不混用）。 */
    public static final String ELLIPSIS = "…";

    private EllipsisText() {
    }

    /**
     * 按像素宽度裁剪纯文本，超宽时在末尾追加省略号。
     *
     * @param maxWidth 可用宽度；{@code <= 0} 时返回空串
     */
    public static String fit(Font font, String text, int maxWidth) {
        if (maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        int ellipsisWidth = font.width(ELLIPSIS);
        if (maxWidth <= ellipsisWidth) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, maxWidth - ellipsisWidth) + ELLIPSIS;
    }

    /**
     * 绘制一行固定宽度文本：悬停走马灯滚动全文，非悬停以省略号收尾。
     *
     * @param measured 调用方已测得的全文与宽度
     * @param centered 宽度足够时是否在可用宽度内居中
     */
    public static void draw(GuiGraphics graphics, Font font, PanelTextMetrics metrics,
                            PanelTextMetrics.Measured measured, int x, int y, int maxWidth, int color,
                            boolean hovered, int scrollTicks, boolean centered) {
        if (maxWidth <= 0) {
            return;
        }
        if (hovered) {
            TextScroll.draw(graphics, font, measured.text(), measured.width(), x, y, maxWidth, color,
                    true, scrollTicks, centered);
            return;
        }
        PanelTextMetrics.Measured fitted = metrics.fit(measured.text(), maxWidth, font);
        TextScroll.draw(graphics, font, fitted.text(), fitted.width(), x, y, maxWidth, color,
                false, scrollTicks, centered);
    }

    /** 绘制一行固定宽度文本（无度量缓存的调用点）：宽度按当前字体现测。 */
    public static void draw(GuiGraphics graphics, Font font, String text, int x, int y, int maxWidth, int color,
                            boolean hovered, int scrollTicks, boolean centered) {
        if (maxWidth <= 0) {
            return;
        }
        if (hovered) {
            TextScroll.draw(graphics, font, text, font.width(text), x, y, maxWidth, color,
                    true, scrollTicks, centered);
            return;
        }
        String fitted = fit(font, text, maxWidth);
        TextScroll.draw(graphics, font, fitted, font.width(fitted), x, y, maxWidth, color,
                false, scrollTicks, centered);
    }
}
