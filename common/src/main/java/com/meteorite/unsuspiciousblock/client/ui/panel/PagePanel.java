package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/**
 * 可分页面板的通用契约——统一 render、containsMouse 与分页操作
 */
public interface PagePanel extends UiInputTarget {
    default void prepareUi() {
    }

    default void renderControls(GuiGraphics graphics, Font font,
                                UiPointer pointer) {
    }

    @Override
    default UiPointerHit hitTest(double x, double y) {
        return containsMouse(x, y) ? UiPointerHit.leaf(this, x, y) : null;
    }

    void render(GuiGraphics graphics, Font font, UiPointer pointer);

    boolean containsMouse(double mouseX, double mouseY);

    /** 右页命中使用半开区间，避免相邻控件重复占用右缘和底缘。 */
    static boolean containsPageBounds(double mouseX, double mouseY, int left, int top, int right, int bottom) {
        return new UiRect(left, top, Math.max(0, right - left), Math.max(0, bottom - top)).contains(mouseX, mouseY);
    }

    int pageCount();

    int getPage();

    void setPage(int page);

    void changePage(int delta);
}
