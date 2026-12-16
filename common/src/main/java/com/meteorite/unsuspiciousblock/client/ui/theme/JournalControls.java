package com.meteorite.unsuspiciousblock.client.ui.theme;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiControlSkin;
import com.meteorite.meteosuikit.api.style.UiControlStyle;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 笔记按钮的图集与皮肤配方；输入、焦点和按压均由返回的 kit 控件持有。 */
public final class JournalControls {
    private static final UiTextScheme TEXT_COLORS = UnsuspiciousUiTheme.PARCHMENT.textScheme();
    private JournalControls() {
    }

    /** 动态行按本次布局从上到下、从左到右导航，绘制与命中仍沿用控件组的层序。 */
    public static void finishRows(UiControlGroup group) {
        group.endUpdate();
        var children = group.inputChildren();
        var order = new ArrayList<>(children);
        order.sort(Comparator.comparingInt((UiControl button) -> button.bounds().y())
                .thenComparingInt(button -> button.bounds().x()));
        for (int index = 0; index < order.size(); index++) {
            children.setTabOrder(order.get(index), index);
        }
    }

    /** 构造书本左侧阶梯标签按钮，悬停/焦点使用贴合剪影的亮态底板。 */
    public static UiControl sideTab(int x, int y, int width, int height, UiAtlas.SideTabKind kind,
                                    UiAtlas.Icon icon, List<Component> tooltip, Runnable action) {
        UiControl button = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(x, y, width, height), Minecraft.getInstance().font, null, tooltip, action::run);
        UiIcon glyph = UiAtlas.icon(icon);
        button.setSkin(new UiControlSkin(UiControlStyle.PARCHMENT, (graphics, frame) -> {
            UiRect r = frame.bounds();
            boolean highlighted = frame.focused()
                    || frame.state() == UiControlStyle.State.HOVER
                    || frame.state() == UiControlStyle.State.PRESSED;
            UiAtlas.sideTabPlate(kind, highlighted).render(graphics, r.x(), r.y());
            glyph.render(graphics, r.x() + 7, r.y() + (r.height() - glyph.height()) / 2);
        }, TEXT_COLORS.body(), TEXT_COLORS.hint()));
        return button;
    }

    /** 右页书签高度（像素）。 */
    public static final int BOOKMARK_HEIGHT = 22;

    /** 书签未展开时只露出贴近书页的窄条宽度（像素）。 */
    public static final int BOOKMARK_COLLAPSED_WIDTH = 14;

    /** 书签标签左右内边距之和：避开左侧高光凹槽与右端斜切收尖。 */
    private static final int BOOKMARK_LABEL_PADDING = 10;

    /** 书签展开态最小宽度：短标签也要保持可辨识的标签外形。 */
    private static final int BOOKMARK_MIN_WIDTH = 26;

    /** 计算书签展开态宽度，容纳完整标签文本且不做省略号。 */
    public static int bookmarkWidth(Font font, Component label) {
        return Math.max(BOOKMARK_MIN_WIDTH, font.width(label) + BOOKMARK_LABEL_PADDING);
    }

    /** 构造右页书签 Tab 控件；底板为可横向拉伸的九宫格，宽度由调用方按文本设置。 */
    public static UiControl bookmark(int x, int y, Component label, Runnable action) {
        Font font = Minecraft.getInstance().font;
        UiControl button = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(x, y, bookmarkWidth(font, label), BOOKMARK_HEIGHT), font, null, List.of(label), action::run);
        button.setSkin(new UiControlSkin(UiControlStyle.PARCHMENT, (graphics, frame) -> {
            UiRect r = frame.bounds();
            boolean selected = button.isSelected();
            boolean expanded = selected || frame.focused()
                    || frame.state() == UiControlStyle.State.HOVER
                    || frame.state() == UiControlStyle.State.PRESSED;
            UiRect plate = expanded ? r
                    : new UiRect(r.x(), r.y(), Math.min(BOOKMARK_COLLAPSED_WIDTH, r.width()), r.height());
            UiNineSlice skin = selected ? UiAtlas.BOOKMARK_SELECTED
                    : expanded ? UiAtlas.BOOKMARK_HOVER : UiAtlas.BOOKMARK_NORMAL;
            skin.render(graphics, plate);
            if (expanded) {
                int labelColor = selected
                        ? TEXT_COLORS.title()
                        : TEXT_COLORS.body();
                int labelWidth = font.width(label);
                int labelX = plate.x() + Math.max(BOOKMARK_LABEL_PADDING / 2, (plate.width() - labelWidth) / 2);
                graphics.drawString(font, label, labelX, r.y() + 7, labelColor, false);
            }
        }, TEXT_COLORS.body(), TEXT_COLORS.hint()));
        return button;
    }

    /** 构造右页底部 23×13 羊皮纸翻页箭头按钮。 */
    public static UiControl page(int x, int y, boolean forward, Runnable action) {
        UiControl button = UiControls.iconButton(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                new UiRect(x, y, JournalLayout.PAGE_BUTTON_WIDTH, JournalLayout.PAGE_BUTTON_HEIGHT),
                Minecraft.getInstance().font, null, List.of(), action::run);
        button.setAccessibleName(Component.translatable(forward
                ? "screen.unsuspiciousblock.navigation.next_page"
                : "screen.unsuspiciousblock.navigation.previous_page"));
        button.setSkin(new UiControlSkin(UiControlStyle.PARCHMENT, (graphics, frame) -> {
            UiRect r = frame.bounds();
            boolean disabled = frame.state() == UiControlStyle.State.DISABLED;
            boolean highlighted = !disabled && (frame.focused()
                    || frame.state() == UiControlStyle.State.HOVER
                    || frame.state() == UiControlStyle.State.PRESSED);
            UiAtlas.pageArrow(forward, disabled, highlighted).render(graphics, r.x(), r.y());
        }, TEXT_COLORS.body(), TEXT_COLORS.hint()));
        return button;
    }
}
