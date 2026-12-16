package com.meteorite.unsuspiciousblock.client.modmenu;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiThemedScreen;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputScope;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiThemeContext;
import com.meteorite.unsuspiciousblock.client.ui.screen.LootTrackingConfigScreen;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** ModMenu 配置首页，按全局与当前世界配置归属提供入口。 */
public final class ModMenuConfigScreen extends UiThemedScreen {
    private final Screen parent;
    private final UiChildren<UiControl> controls = new UiChildren<>();
    private final UiInputScope scope = new UiInputScope(controls);

    public ModMenuConfigScreen(Screen parent) {
        super(Component.translatable("unsuspiciousblock.config.title"), new UiThemeContext<>(UnsuspiciousUiTheme.DARK));
        this.parent = parent;
        Font uiFont = Minecraft.getInstance().font;
        UiRect unlaid = new UiRect(0, 0, 0, 0);
        controls.add(UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                Component.translatable("unsuspiciousblock.config.common.open"),
                () -> Minecraft.getInstance().setScreen(new SpiritCatConfigScreen(this))));
        controls.add(UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                Component.translatable("unsuspiciousblock.config.server.open"),
                () -> Minecraft.getInstance().setScreen(new LootTrackingConfigScreen(this))));
        controls.add(UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                Component.translatable("gui.done"), this::onClose));
        scope.setEscape(this::onClose);
    }
    @Override protected UiInputScope inputScope() { return scope; }
    @Override protected void layoutUi() {
        int buttonWidth = Math.clamp(width - 40, 0, 280);
        int y = Math.max(42, height / 2 - 38);
        for (UiControl control : controls) {
            control.setBounds((width - buttonWidth) / 2, y, buttonWidth, 20);
            y += 40;
        }
    }
    @Override public void onClose() { Minecraft.getInstance().setScreen(parent); }
    @Override protected void renderThemedUi(GuiGraphics graphics, double x, double y, float delta) {
        graphics.drawCenteredString(font, title, width / 2, 18, theme().get().textScheme().title());
        graphics.drawCenteredString(font, Component.translatable("unsuspiciousblock.config.common.scope"),
                width / 2, controls.get(0).bounds().bottom() + 4, theme().get().textScheme().label());
        graphics.drawCenteredString(font, Component.translatable("unsuspiciousblock.config.server.scope"),
                width / 2, controls.get(1).bounds().bottom() + 4, theme().get().textScheme().label());
        UiPointer pointer = scope.pointer(x, y).resolve(controls);
        for (UiControl control : controls) control.render(graphics, font, pointer);
    }
}
