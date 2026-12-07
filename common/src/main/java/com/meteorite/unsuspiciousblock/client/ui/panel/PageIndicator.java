package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiPageIndicator;
import com.meteorite.meteosuikit.api.control.UiPaginationState;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** 用书页语言键和主题颜色绘制当前页码。 */
public final class PageIndicator {
    private static final String PAGE_KEY = "screen.unsuspiciousblock.archaeology_journal.page";

    private PageIndicator() {
    }

    /** 在页脚范围内居中显示从一开始的页码。 */
    public static void render(GuiGraphics graphics, Font font, UiRect bounds,
                              UiPaginationState pagination, UiTextScheme colors) {
        UiPageIndicator.render(graphics, bounds, font, colors.label(), pagination,
                (page, total) -> Component.translatable(PAGE_KEY, page, total));
    }
}
