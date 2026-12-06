package com.meteorite.unsuspiciousblock.client.ui.theme;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.ui.text.EllipsisText;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;

/**
 * 羊皮纸书页 GUI 的结构色板与共用进度条绘制工具。
 *
 * <p>文本语义色统一使用 {@link UiTextScheme#PARCHMENT} 与 {@link JournalTextColors}；
 * 本类收拢边框、卡片底纹、分隔线、进度条与遮罩等非文本结构色（全部采用显式 8 位 ARGB），
 * 确保各页观感一致，同时避免漏写 Alpha 通道导致 {@code GuiGraphics.fill} 透明失效。</p>
 */
public final class JournalPalette {
    // —— 边框与分隔线 ——
    public static final int BORDER_WARM = 0xFF8B6914;
    public static final int BORDER_SOFT = 0x50C8B090;
    public static final int SEPARATOR = 0x508B6914;
    public static final int GRID_SEPARATOR = 0x408B6914;

    // —— 卡片、行底纹与选中条 ——
    public static final int CARD_BG = 0x18A67C42;
    public static final int CARD_HOVER = 0x30C8A050;
    public static final int CARD_SUBTLE = 0x28A08060;
    public static final int CARD_SUBTLE_LIGHT = 0x18A08060;
    public static final int CARD_SUBTLE_HOVER = 0x22C8B090;
    public static final int CARD_MUTED_HOVER = 0x22776456;
    public static final int NOTE_BADGE_HOVER_BG = 0x60A08060;
    public static final int SELECTED_BAR = 0xC07B3E18;

    // —— 搜索未命中暖色淡化遮罩 ——
    public static final int DIM_MASK = 0x709C8B74;

    // —— 统一进度条（左侧目录 / 介绍页 / 日志详情页共用） ——
    public static final int PROGRESS_BORDER = 0xFF7A5722;
    public static final int PROGRESS_TRACK = 0xFFD8C0A0;
    public static final int PROGRESS_FILL_ACTIVE = 0xFFC89B48;
    public static final int PROGRESS_FILL_DONE = 0xFF98B964;
    public static final int PROGRESS_TEXT = UiTextScheme.PARCHMENT.title();

    // —— 卡片内流式标签、状态微胶囊与附注底纹（不透明预烘焙，适配亮象牙羊皮纸卡） ——
    public static final int CHIP_BG = 0xFFEFE3C8;
    public static final int CHIP_BORDER = 0xFFC5AB78;
    public static final int BADGE_MET_BG = 0xFFE5F0D6;
    public static final int BADGE_MET_BORDER = 0xFF8AA868;
    public static final int BADGE_UNMET_BG = 0xFFF7E4DC;
    public static final int BADGE_UNMET_BORDER = 0xFFC98B74;
    public static final int BADGE_NEUTRAL_BG = 0xFFEDE2CA;
    public static final int BADGE_NEUTRAL_BORDER = 0xFFC0A97E;
    public static final int NOTE_BANNER_BG = 0xFFEDE1C4;
    public static final int NOTE_BANNER_BORDER = 0xFFCBB486;
    public static final int TREE_GUIDE = 0x709A7A48;

    // —— 物品图标前景角标（带原版阴影渲染在物品图标上） ——
    public static final int ITEM_COUNT_NORMAL = 0xFFFFFFFF;
    public static final int ITEM_COUNT_ABBR = 0xFFFFC060;
    public static final int LOOT_BADGE_FULL = 0xFF3A8C3A;
    public static final int LOOT_BADGE_PARTIAL = 0xFFB08C00;

    private JournalPalette() {
    }

    /**
     * 绘制精致羊皮纸风格插槽底框（程序化 9-slice 内凹阴影凹槽 + 底部高光 + 悬停强调）。
     */
    public static void drawSlot(GuiGraphics graphics, int x, int y, int size, boolean hovered) {
        UiNineSlice slice = hovered ? UiAtlas.SLOT_INSET_HOVER : UiAtlas.SLOT_INSET;
        slice.render(graphics, new UiRect(x, y, size, size));
    }

    /**
     * 绘制精致羊皮纸风格状态指标药丸（程序化 9-slice 柔和圆角矩形）。
     */
    public static void drawStatPill(GuiGraphics graphics, int x, int y, int width, int height, boolean subtle) {
        UiNineSlice slice = subtle ? UiAtlas.STAT_PILL_SUBTLE : UiAtlas.STAT_PILL;
        slice.render(graphics, new UiRect(x, y, width, height));
    }

    /**
     * 绘制与 {@code radius=3} 圆角胶囊九宫格严丝合缝的 1px 圆角外描边（用于筛选胶囊选中态，避免直角套圆角）。
     */
    public static void drawRoundedOutline(GuiGraphics graphics, UiRect rect, int color) {
        if (rect.width() < 6 || rect.height() < 6) {
            return;
        }
        int x = rect.x();
        int y = rect.y();
        int r = rect.right();
        int b = rect.bottom();
        graphics.fill(x + 2, y, r - 2, y + 1, color);
        graphics.fill(x + 2, b - 1, r - 2, b, color);
        graphics.fill(x, y + 2, x + 1, b - 2, color);
        graphics.fill(r - 1, y + 2, r, b - 2, color);
        graphics.fill(x + 1, y + 1, x + 2, y + 2, color);
        graphics.fill(r - 2, y + 1, r - 1, y + 2, color);
        graphics.fill(x + 1, b - 2, x + 2, b - 1, color);
        graphics.fill(r - 2, b - 2, r - 1, b - 1, color);
    }

    /**
     * 绘制 1px 切角圆润像素风标签芯片或状态微胶囊（跳过四角像素，视觉柔和且边缘利落）。
     */
    public static void drawTagChip(GuiGraphics graphics, UiRect rect, int fill, int border) {
        if (rect.width() < 4 || rect.height() < 4) {
            return;
        }
        int x = rect.x();
        int y = rect.y();
        int r = rect.right();
        int b = rect.bottom();
        graphics.fill(x + 1, y + 1, r - 1, b - 1, fill);
        graphics.fill(x + 1, y, r - 1, y + 1, border);
        graphics.fill(x + 1, b - 1, r - 1, b, border);
        graphics.fill(x, y + 1, x + 1, b - 1, border);
        graphics.fill(r - 1, y + 1, r, b - 1, border);
    }

    /**
     * 在 {@code radius=3} 圆角卡片内侧绘制左侧状态竖带，上下自动避开圆角避免穿出外框。
     */
    public static void drawCardAccentStripe(GuiGraphics graphics, UiRect cardRect, int stripeWidth, int color) {
        if (stripeWidth <= 0 || cardRect.height() <= 6) {
            return;
        }
        graphics.fill(cardRect.x() + 1, cardRect.y() + 3,
                cardRect.x() + 1 + stripeWidth, cardRect.bottom() - 3, color);
    }

    /**
     * 绘制居中空状态占位卡片（带装饰物品插槽与自动换行说明文本）。
     */
    public static void drawEmptyState(GuiGraphics graphics, Font font, UiRect area,
                                      ItemStack icon, Component message) {
        if (area.width() < 24 || area.height() < 24) {
            return;
        }
        int maxTextWidth = Math.max(20, area.width() - 24);
        var lines = font.split(message, maxTextWidth);
        int textHeight = lines.size() * (font.lineHeight + 2);
        int iconBlock = icon.isEmpty() ? 0 : 26;
        int totalHeight = iconBlock + textHeight;
        int startY = area.y() + Math.max(6, (area.height() - totalHeight) / 2);

        if (!icon.isEmpty()) {
            int slotSize = 20;
            int slotX = area.x() + (area.width() - slotSize) / 2;
            int itemX = slotX + 2;
            int itemY = startY + 2;
            drawSlot(graphics, slotX, startY, slotSize, false);
            UiRenderLayers.item(graphics, new UiRect(itemX, itemY, 16, 16),
                    local -> local.renderItem(icon, itemX, itemY));
            startY += iconBlock;
        }

        for (var line : lines) {
            int lineWidth = font.width(line);
            int lineX = area.x() + (area.width() - lineWidth) / 2;
            graphics.drawString(font, line, lineX, startY, UiTextScheme.PARCHMENT.label(), false);
            startY += font.lineHeight + 2;
        }
    }

    /**
     * 绘制统一羊皮纸风格进度条（内凹槽 + 渐变高光填充 + 居中文本）。
     *
     * @param graphics 绘制上下文
     * @param font     字体
     * @param x        左上角 X
     * @param y        左上角 Y
     * @param width    总宽度
     * @param height   总高度
     * @param current  当前进度值
     * @param total    总进度值
     * @param label    条内显示文案
     * @param hovered  指针是否悬停于进度条文本区（用于超宽走马灯）
     * @param ticks    悬停走马灯计时
     */
    public static void drawProgressBar(GuiGraphics graphics, Font font, int x, int y, int width, int height,
                                       int current, int total, Component label, boolean hovered, int ticks) {
        graphics.fill(x, y, x + width, y + height, PROGRESS_BORDER);
        graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, PROGRESS_TRACK);
        // 凹槽内顶阴影与左侧阴影
        graphics.fill(x + 1, y + 1, x + width - 1, y + 2, 0x30000000);
        graphics.fill(x + 1, y + 1, x + 2, y + height - 1, 0x20000000);

        int innerWidth = Math.max(0, width - 2);
        if (total > 0 && innerWidth > 0) {
            int clamped = Mth.clamp(current, 0, total);
            int filled = Mth.clamp(Math.round(innerWidth * (clamped / (float) total)), 0, innerWidth);
            if (filled > 0) {
                int fillColor = clamped >= total ? PROGRESS_FILL_DONE : PROGRESS_FILL_ACTIVE;
                graphics.fill(x + 1, y + 1, x + 1 + filled, y + height - 1, fillColor);
                // 填充条上沿亮光与下沿微阴影，营造微立体质感
                graphics.fill(x + 1, y + 1, x + 1 + filled, y + 2, 0x40FFFFFF);
                graphics.fill(x + 1, y + height - 2, x + 1 + filled, y + height - 1, 0x30000000);
            }
        }
        int textY = y + (height - font.lineHeight + 1) / 2;
        EllipsisText.draw(graphics, font, label.getString(), x + 3, textY, Math.max(0, width - 6),
                PROGRESS_TEXT, hovered, ticks, true);
    }
}
