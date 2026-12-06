package com.meteorite.unsuspiciousblock.client.ui;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** 书页背景：384x256 展开书本纹理 + 坐标计算 */
public final class JournalBookBackground {

    public static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "textures/gui/archaeology_journal_book.png");
    private static final UiIcon BACKGROUND = new UiIcon.Sprite(TEXTURE, 0, 0,
            JournalLayout.TEXTURE_WIDTH, JournalLayout.TEXTURE_HEIGHT,
            JournalLayout.TEXTURE_WIDTH, JournalLayout.TEXTURE_HEIGHT);

    private JournalBookBackground() {
    }

    /**
     * 根据屏幕尺寸计算书本位置及各页面内容区。
     *
     * <p>右侧书签从右页右缘向外伸出 {@code bookmarkWidth} 像素，整体按「书本 + 书签」的实际占位居中，
     * 使书签宽度随语言变化时书本仍保持视觉居中。</p>
     */
    public static BookLayout compute(int screenWidth, int screenHeight, int bookmarkWidth) {
        int bookmarkRight = JournalLayout.RIGHT_PAGE_X_OFFSET + JournalLayout.PAGE_WIDTH
                + Math.max(0, bookmarkWidth);
        int occupied = Math.max(JournalLayout.TEXTURE_WIDTH, bookmarkRight);
        int bookX = (screenWidth - occupied) / 2;
        int bookY = (screenHeight - JournalLayout.TEXTURE_HEIGHT) / 2;
        return new BookLayout(
                bookX, bookY,
                bookX + JournalLayout.LEFT_PAGE_X_OFFSET, bookY + JournalLayout.PAGE_Y_OFFSET,
                JournalLayout.PAGE_WIDTH, JournalLayout.PAGE_HEIGHT,
                bookX + JournalLayout.RIGHT_PAGE_X_OFFSET, bookY + JournalLayout.PAGE_Y_OFFSET,
                JournalLayout.PAGE_WIDTH, JournalLayout.PAGE_HEIGHT
        );
    }

    // 渲染书页背景纹理
    public static void render(GuiGraphics guiGraphics, BookLayout layout) {
        BACKGROUND.render(guiGraphics, layout.bookX(), layout.bookY());
    }

    public record BookLayout(
            int bookX, int bookY,
            int leftPageX, int leftPageY, int leftPageWidth, int leftPageHeight,
            int rightPageX, int rightPageY, int rightPageWidth, int rightPageHeight
    ) {
        public int rightPageRight() {
            return rightPageX + rightPageWidth;
        }

        public int rightPageBottom() {
            return rightPageY + rightPageHeight;
        }
    }
}
