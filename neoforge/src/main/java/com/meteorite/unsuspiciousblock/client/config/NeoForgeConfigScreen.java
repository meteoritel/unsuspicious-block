package com.meteorite.unsuspiciousblock.client.config;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiThemedScreen;
import com.meteorite.meteosuikit.api.control.UiWidget;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputScope;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiThemeContext;
import com.meteorite.unsuspiciousblock.client.ui.screen.LootTrackingConfigScreen;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.ArrayList;
import java.util.List;

/** 本模组已注册配置文件的 kit 入口，保留 NeoForge 的加载和可写性边界。 */
public final class NeoForgeConfigScreen extends UiThemedScreen {
    private final Screen parent;
    private final UiChildren<UiWidget> content = new UiChildren<>();
    private final UiInputScope scope = new UiInputScope(content);
    private final UiListView<ModConfig> configs;
    private final UiControl done;
    private final UiControl lootTracking;

    public NeoForgeConfigScreen(ModContainer mod, Screen parent) {
        super(Component.translatable("unsuspiciousblock.config.title"), new UiThemeContext<>(UnsuspiciousUiTheme.DARK));
        this.parent = parent;
        configs = new UiListView<>(theme(), (graphics, font, config, index, row, selected, hovered, focused) -> {
            graphics.drawString(font, config.getFileName(), row.x(), row.y() + 4, theme().get().textScheme().body(), false);
            graphics.drawString(font, status(config), row.x(), row.y() + 17, theme().get().textScheme().label(), false);
        });
        List<ModConfig> registered = new ArrayList<>();
        for (ModConfig.Type type : ModConfig.Type.values()) {
            for (ModConfig config : ModConfigs.getConfigSet(type)) {
                if (config.getModId().equals(mod.getModId())) registered.add(config);
            }
        }
        configs.setItems(registered).setRowHeight(34);
        configs.setActivateOnSingleClick(true);
        configs.setOnActivate(config -> {
            if (canEdit(config)) Minecraft.getInstance().setScreen(new NeoForgeConfigEditor(this, config));
        });
        Font uiFont = Minecraft.getInstance().font;
        UiRect unlaid = new UiRect(0, 0, 0, 0);
        lootTracking = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                Component.translatable("unsuspiciousblock.config.server.open"),
                () -> Minecraft.getInstance().setScreen(new LootTrackingConfigScreen(this)));
        done = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                Component.translatable("gui.done"), this::onClose);
        content.add(configs);
        content.add(lootTracking);
        content.add(done);
        scope.setEscape(this::onClose);
    }

    static boolean canEdit(ModConfig config) {
        Minecraft client = Minecraft.getInstance();
        if (!((ModConfigSpec) config.getSpec()).isLoaded()) return false;
        if (config.getType() != ModConfig.Type.SERVER) return true;
        if (client.getCurrentServer() != null && !client.isSingleplayer()) return false;
        var server = client.getSingleplayerServer();
        return server == null || !server.isPublished();
    }

    static Component status(ModConfig config) {
        Minecraft client = Minecraft.getInstance();
        if (!((ModConfigSpec) config.getSpec()).isLoaded()) return Component.translatable("unsuspiciousblock.config.not_loaded");
        var server = client.getSingleplayerServer();
        if (config.getType() == ModConfig.Type.SERVER && server != null && server.isPublished()) return Component.translatable("unsuspiciousblock.config.lan_read_only");
        return Component.translatable(canEdit(config) ? "unsuspiciousblock.config.editable" : "unsuspiciousblock.config.server_managed");
    }

    @Override protected UiInputScope inputScope() { return scope; }
    @Override protected void layoutUi() {
        int listWidth = Math.clamp(width - 32, 0, 420);
        configs.setBounds((width - listWidth) / 2, 40, listWidth, Math.max(0, height - 107));
        lootTracking.setBounds((width - listWidth) / 2, height - 55, listWidth, 20);
        done.setBounds(width / 2 - 50, height - 28, 100, 20);
    }
    @Override public void onClose() { Minecraft.getInstance().setScreen(parent); }
    @Override protected void renderThemedUi(GuiGraphics graphics, double x, double y, float delta) {
        graphics.drawCenteredString(font, title, width / 2, 18, theme().get().textScheme().title());
        var pointer = scope.pointer(x, y).resolve(content);
        for (UiWidget widget : content) widget.render(graphics, font, pointer);
    }
}
