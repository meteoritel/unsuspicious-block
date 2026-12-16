package com.meteorite.unsuspiciousblock.client.ui.screen;


import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiTextArea;
import com.meteorite.meteosuikit.api.control.UiThemedScreen;
import com.meteorite.meteosuikit.api.control.UiWidget;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputScope;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiThemeContext;
import com.meteorite.unsuspiciousblock.client.network.ClientNetwork;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogNotePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalLogEditResultPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/** 日志备注草稿由稳定的 kit 编辑器持有，明确保存后才发送更新请求。 */
public final class JournalLogNoteEditScreen extends UiThemedScreen {
    private static final int NOTE_MAX_LENGTH = JournalLogMutation.MAX_NOTE_LENGTH;
    private @Nullable UUID pending;
    private final Screen parent;
    private final ResourceLocation tableId;
    private final UUID entryId;
    private final UiChildren<UiWidget> content = new UiChildren<>();
    private final UiInputScope scope = new UiInputScope(content);
    private final UiTextArea editor;
    private final UiControl save;
    private final UiControl cancel;
    private boolean initialized;
    private @Nullable Component validationMessage;

    public JournalLogNoteEditScreen(@Nullable Screen parent, ResourceLocation tableId, UUID entryId, String initialNote) {
        super(Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_note_editor_title"),
                new UiThemeContext<>(UnsuspiciousUiTheme.DARK));
        this.parent = parent;
        this.tableId = tableId;
        this.entryId = entryId;
        editor = new UiTextArea(theme(), Minecraft.getInstance().font,
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_note_placeholder"));
        editor.setMaxLength(NOTE_MAX_LENGTH).setValue(initialNote == null ? "" : initialNote)
                .setOnOverflow(this::showLengthError);
        editor.setOnCancel(this::onClose);
        Font uiFont = Minecraft.getInstance().font;
        UiRect unlaid = new UiRect(0, 0, 0, 0);
        save = UiControls.button(theme(), UiControlRole.PRIMARY, unlaid, uiFont,
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_note_save"), this::saveNote);
        cancel = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_note_cancel"), this::onClose);
        content.addAll(List.of(editor, save, cancel));
        scope.setEscape(this::onClose);
    }

    @Override protected void init() {
        if (!initialized) {
            initialized = true;
            scope.refreshFocus();
            scope.focus().focusOn(editor);
        }
    }

    @Override protected UiInputScope inputScope() { return scope; }

    @Override protected void layoutUi() {
        int editorWidth = Math.clamp(width - 24, 0, 300);
        int buttonsY = Math.max(48, height - 36);
        editor.setBounds((width - editorWidth) / 2, 44, editorWidth, Math.max(0, buttonsY - 52));
        int buttonWidth = Math.clamp((editorWidth - 8) / 2, 0, 100);
        save.setBounds(width / 2 - buttonWidth - 4, buttonsY, buttonWidth, 20);
        cancel.setBounds(width / 2 + 4, buttonsY, buttonWidth, 20);
    }

    private void showLengthError() {
        validationMessage = Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_note_too_long", NOTE_MAX_LENGTH);
    }

    private void saveNote() {
        // 协议与服务端按 UTF-16 单元限长，kit 编辑器按 Unicode 码点限长。
        if (editor.value().length() > NOTE_MAX_LENGTH) {
            showLengthError();
            return;
        }
        UUID id = UUID.randomUUID();
        if (!JournalClientConnection.expectEdit(id, JournalLogEditResultPayload.Operation.NOTE, tableId, this::finish)) return;
        pending = id;
        validationMessage = null;
        editor.setEditable(false);
        save.setEnabled(false);
        ClientNetwork.sendToServer(new UpdateJournalLogNotePayload(id, tableId, entryId, editor.value()));
    }

    private void finish(JournalLogEditResultPayload result) {
        pending = null;
        if (result.result() == JournalLogEditResultPayload.Result.APPLIED
                || result.result() == JournalLogEditResultPayload.Result.UNCHANGED) {
            onClose();
            return;
        }
        validationMessage = JournalClientConnection.editMessage(result);
        editor.setEditable(true);
        save.setEnabled(true);
    }

    @Override public void removed() {
        JournalClientConnection.abandonEdit(pending);
        pending = null;
        super.removed();
    }

    @Override public void onClose() { Minecraft.getInstance().setScreen(parent); }

    @Override protected void renderThemedUi(GuiGraphics graphics, double x, double y, float delta) {
        graphics.drawCenteredString(font, title, width / 2, 20, theme().get().textScheme().title());
        var pointer = scope.pointer(x, y).resolve(content);
        for (UiWidget widget : content) widget.render(graphics, font, pointer);
        if (validationMessage != null) graphics.drawCenteredString(font, validationMessage,
                width / 2, height - 13, theme().get().textScheme().negative());
    }

    @Override public boolean isPauseScreen() { return false; }
}
