package com.meteorite.unsuspiciousblock.client.ui.theme;

import com.meteorite.meteosuikit.api.control.UiProgressBar;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * 羊皮纸书页的结构色、进度条样式与图集绘制。
 *
 * <p>文字颜色由羊皮纸主题和 {@link JournalTextColors} 提供。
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
    public static final int PROGRESS_TEXT = UnsuspiciousUiTheme.PARCHMENT.textScheme().title();
    /** 未知总量进度条的动画区段色（确定性进度条使用纯色静态填充）。 */
    private static final int PROGRESS_HIGHLIGHT = 0xFFD6B376;
    /** 目录、介绍和日志详情共用羊皮纸色系。 */
    public static final UiProgressBar.Style PROGRESS_STYLE = new UiProgressBar.Style(
            PROGRESS_TRACK, PROGRESS_FILL_ACTIVE, PROGRESS_BORDER, PROGRESS_HIGHLIGHT);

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
     * 绘制带物品插槽的居中空状态，说明文字按区域宽度换行。
     * @param colors 当前表面的语义色，用于保持说明文字的对比度
     */
    public static void drawEmptyState(GuiGraphics graphics, Font font, UiRect area,
                                      ItemStack icon, Component message, UiTextScheme colors) {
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
            graphics.drawString(font, line, lineX, startY, colors.label(), false);
            startY += font.lineHeight + 2;
        }
    }
}
