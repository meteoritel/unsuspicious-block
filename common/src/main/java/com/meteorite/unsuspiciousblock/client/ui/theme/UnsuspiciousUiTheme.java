package com.meteorite.unsuspiciousblock.client.ui.theme;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.style.UiControlPainter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiControlSkin;
import com.meteorite.meteosuikit.api.style.UiControlStyle;
import com.meteorite.meteosuikit.api.style.UiSliderPainter;
import com.meteorite.meteosuikit.api.style.UiSliderRole;
import com.meteorite.meteosuikit.api.style.UiSliderSkin;
import com.meteorite.meteosuikit.api.style.UiSliderStyle;
import com.meteorite.meteosuikit.api.style.UiStyleSource;
import com.meteorite.meteosuikit.api.style.UiStyles;
import com.meteorite.meteosuikit.api.style.UiSurfaceRole;
import com.meteorite.meteosuikit.api.style.UiSurfaceSkin;
import com.meteorite.meteosuikit.api.style.UiSurfaceStyle;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.meteosuikit.api.style.UiThemes;
import net.minecraft.client.gui.GuiGraphics;

/** 模组暗色页面与书本共用的主题来源，宿主提供语义色与图集控件皮肤。 */
public enum UnsuspiciousUiTheme implements UiStyles.Forwarding {
    DARK(buildDarkTheme()),
    PARCHMENT(buildParchmentTheme());

    /** 内嵌控件使用轻量图集底板，文字沿用羊皮纸主题。 */
    public static final UiControlSkin QUIET_BUTTON_SKIN = UiAtlas.QUIET_BUTTON_IMAGES.control(
            PARCHMENT.controlSkin(UiControlRole.SECONDARY));

    /** 笔记 Tooltip 沿用羊皮纸主题的深色外框，并使用适合深底的文字配色。 */
    public static final UiStyleSource JOURNAL_TOOLTIP = UiThemes.builder(PARCHMENT)
            .textScheme(UiTextScheme.DARK)
            .build();

    /** 保留内容自绘的控件组使用透明底板，焦点沿用羊皮纸主题。 */
    public static final UiStyleSource PARCHMENT_HOTSPOTS = UiThemes.builder(PARCHMENT)
            .control(UiControlRole.SECONDARY, skin -> skin.withPainter((graphics, frame) -> { }))
            .control(UiControlRole.DISABLED, skin -> skin.withPainter((graphics, frame) -> { }))
            .build();

    private final UiStyleSource delegate;

    UnsuspiciousUiTheme(UiStyleSource delegate) {
        this.delegate = delegate;
    }

    private static UiStyleSource buildDarkTheme() {
        return UiThemes.builder()
                .colors(UiSurfaceStyle.MINECRAFT.withText(UiTextScheme.DARK))
                .textScheme(UiTextScheme.DARK)
                .build();
    }

    private static UiStyleSource buildParchmentTheme() {
        UiTextScheme colors = UiTextScheme.PARCHMENT;
        UiSliderSkin sliderSkin = buildParchmentSliderSkin(colors);
        UiControlSkin body = new UiControlSkin(
                UiControlStyle.PARCHMENT, UiControlPainter.FILL, colors.body(), colors.hint());
        UiControlSkin parchmentButton = UiAtlas.PARCHMENT_BUTTON_IMAGES.control(body);
        UiControlStyle readoutStyle = new UiControlStyle(
                0, 0, 0, 0, 0, UiControlStyle.PARCHMENT.focusOutline(),
                UiControlStyle.PARCHMENT.scrollbarTrack(), UiControlStyle.PARCHMENT.scrollbarThumb());
        UiControlSkin readout = new UiControlSkin(readoutStyle, UiControlPainter.FILL, colors.body(), colors.hint());
        UiSurfaceSkin windowSkin = UiSurfaceSkin.panel(0xFFF2E6CE, 0xFF8B6914, 0x50FFFFFF);
        UiSurfaceSkin panelSkin = UiSurfaceSkin.panel(0xFFF0E3C4, 0xFF8B6914, 0x45FFFFFF);
        UiSurfaceSkin headerSkin = UiSurfaceSkin.header(0xFFE5D5B2, 0xFFD9C59C, 0x808B6914);
        UiSurfaceSkin insetSkin = UiSurfaceSkin.inset(0xFFF5EAD0, 0xFF8B6914, 0x25000000, 0x35FFFFFF);

        return UiThemes.builder()
                .colors(UiSurfaceStyle.MINECRAFT.withText(colors)
                        .withInput(0xFFF5EAD0, 0xFF8B6914, colors.body())
                        .withPanel(0xFFF0E3C4, 0xFF8B6914)
                        .withHeader(0xFFE0CEAA, colors.title())
                        .withSelection(0x38C89B48, 0x70000000)
                        .withTooltip(0xFF1C1814, 0xD0A67C38, 0xD05E4318, 0xFFFFFFFF))
                .textScheme(UiTextScheme.PARCHMENT)
                .control(UiControlRole.SECONDARY, parchmentButton)
                .control(UiControlRole.PRIMARY,
                        UiAtlas.ACCENT_BUTTON_IMAGES.control(body.withTextColors(colors.title(), colors.hint())))
                .control(UiControlRole.DANGER, parchmentButton)
                .control(UiControlRole.DISABLED, UiAtlas.PARCHMENT_DISABLED_IMAGES.control(body))
                .control(UiControlRole.LABEL, readout)
                .surface(UiSurfaceRole.WINDOW, windowSkin)
                .surface(UiSurfaceRole.PANEL, panelSkin)
                .surface(UiSurfaceRole.HEADER, headerSkin)
                .surface(UiSurfaceRole.INSET, insetSkin)
                .surface(UiSurfaceRole.DIVIDER, UiSurfaceSkin.fill(0x508B6914))
                .surface(UiSurfaceRole.SCROLL_TRACK, UiSurfaceSkin.fill(0x288B6914))
                .surface(UiSurfaceRole.SCROLL_THUMB, UiSurfaceSkin.fill(0x908B6914))
                .surface(UiSurfaceRole.SELECT_MARKER, UiSurfaceSkin.fill(0xFF8B6914).withPainter((g, r, state, skin) -> {
                    if (r.width() >= 3 && r.height() > 4) {
                        g.fill(r.x() + 1, r.y() + 2, r.x() + 3, r.bottom() - 2, skin.style().background(state));
                    }
                }))
                .surface(UiSurfaceRole.FOCUS, UiSurfaceSkin.fill(0xFFC89B48).withPainter((g, r, state, skin) ->
                        g.renderOutline(r.x(), r.y(), r.width(), r.height(), skin.style().background(state))))
                .slider(UiSliderRole.COMPACT, sliderSkin)
                .slider(UiSliderRole.ROOMY, sliderSkin)
                .build();
    }

    private static UiSliderSkin buildParchmentSliderSkin(UiTextScheme colors) {
        UiSliderStyle style = new UiSliderStyle(
                0x608B6914, // trackColor 柔和古铜底轨
                0xFFA67C42, // fillColor 进度填充暖棕
                0xFF8B6914, // thumbColor 手柄金铜
                0xFFC89B48, // thumbHoverColor 手柄悬停金光
                0x408B6914, // disabledColor
                0xFFC89B48, // focusColor
                0xFF9A3520, // errorColor
                0xFFFFAA00, // overflowColor
                0x00000000, // textSlotColor
                colors.label(),
                colors.body(),
                colors.hint(),
                colors.negative(),
                4, 6, 3
        );
        return new UiSliderSkin(style, new UiSliderPainter() {
            @Override
            public void paint(GuiGraphics graphics, Frame frame) {
                UiSliderStyle s = frame.style();
                UiRect track = frame.track();
                // 绘制内凹轨道
                graphics.fill(track.x(), track.y(), track.right(), track.bottom(), s.resolveTrack(frame.enabled()));
                graphics.fill(track.x(), track.y(), track.right(), track.y() + 1, 0x40000000);
                graphics.fill(track.x(), track.bottom() - 1, track.right(), track.bottom(), 0x20FFFFFF);

                UiRect filled = frame.filled();
                if (filled.width() > 0 && filled.height() > 0) {
                    graphics.fill(filled.x(), filled.y(), filled.right(), filled.bottom(), s.resolveFill(frame.enabled()));
                    graphics.fill(filled.x(), filled.y(), filled.right(), filled.y() + 1, 0x40FFFFFF);
                }

                paintThumb(graphics, frame);
            }

            @Override
            public void paintThumb(GuiGraphics graphics, Frame frame) {
                UiRect thumb = frame.thumb();
                if (thumb.width() <= 0 || thumb.height() <= 0) {
                    return;
                }
                boolean highlight = frame.hovered() || frame.pressed() || frame.dragging();
                int base = frame.style().resolveThumb(frame.enabled(), highlight);

                // 绘制手柄本体及立体高光边
                graphics.fill(thumb.x(), thumb.y(), thumb.right(), thumb.bottom(), base);
                graphics.fill(thumb.x(), thumb.y(), thumb.right(), thumb.y() + 1, highlight ? 0x90FFFFFF : 0x50FFFFFF);
                graphics.fill(thumb.x(), thumb.y(), thumb.x() + 1, thumb.bottom(), highlight ? 0x70FFFFFF : 0x40FFFFFF);
                graphics.fill(thumb.x(), thumb.bottom() - 1, thumb.right(), thumb.bottom(), 0x60000000);
                graphics.fill(thumb.right() - 1, thumb.y(), thumb.right(), thumb.bottom(), 0x60000000);
            }
        });
    }

    /** 返回承载该主题的皮肤、尺寸和语义色的样式源。 */
    @Override
    public UiStyleSource delegate() {
        return delegate;
    }
}
