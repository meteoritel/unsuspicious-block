package com.meteorite.unsuspiciousblock.client.ui.screen;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiModal;
import com.meteorite.meteosuikit.api.control.UiModalStack;
import com.meteorite.meteosuikit.api.control.UiStatefulWidget;
import com.meteorite.meteosuikit.api.control.UiTextArea;
import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.control.UiWidget;
import com.meteorite.meteosuikit.api.control.UiWidgetRow;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiFocusTarget;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiFormLayout;
import com.meteorite.meteosuikit.api.layout.UiLinearLayout;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.text.TextMeasurer;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState.EditFailure;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState.EditReply;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState.EditRequest;
import com.meteorite.unsuspiciousblock.client.ui.support.LootTableManagementClientState.TrackingResult;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingConfigFile;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingRules;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingRules.Builtin;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingSettings;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.Application;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.EditResult;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTablePattern;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateTrackedLootTablePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootTableManagementPayload.ConfigView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Fabric、NeoForge 与考古笔记共用的服务端世界规则草稿。
 * 所有编辑均保留在客户端草稿中，点击底部「应用」并核对预览后才同步写入并应用到服务端。
 */
public final class LootTrackingConfigScreen extends ConfigFormScreen {
    private static final String KEY = LootTrackingPreviewDialog.KEY;
    private static final int CONTENT_MAX_WIDTH = 440;
    private static final int RULE_ACTION_HEIGHT = 18;
    private static final int RULE_ACTION_GAP = 6;
    private static final int MULTILINE_HEIGHT = 64;
    private static final int COMPONENTS_HEIGHT = 54;
    private static final UiLinearLayout.Child BULK_ACTION_WIDTH = UiLinearLayout.Child.remain(0, 84);
    private static final int CARD_BG = 0x3614181F;
    private static final int CARD_HOVER_BG = 0x56232B38;
    private static final int CARD_BORDER = 0x26FFFFFF;
    private static final int SECTION_DIVIDER = 0x44FFFFFF;
    private static final int ENABLED_ACCENT_BAR = 0xCC78D66A;
    private static final int DISABLED_ACCENT_BAR = 0x55888888;

    private enum RequestStage { IDLE, PREVIEWING, APPLYING }

    private final UiModalStack modals = new UiModalStack(theme());
    private final SectionHeader builtinHeader = new SectionHeader(text("section.builtin"));
    private final UiControl enableAll;
    private final UiControl disableAll;
    private final UiControl reload;
    private final BuiltinRuleList builtinRules = new BuiltinRuleList();
    private final Set<String> disabledBuiltinRules = new TreeSet<>();
    private final SectionHeader customHeader = new SectionHeader(text("section.custom"));
    private final UiTextArea additional;
    private final UiTextArea exclusions;
    private final UiControl advanced;
    private final ToggleFieldRow componentsOverrideRow;
    private final UiControl componentsOverride;
    private final FieldBlock componentsBlock;
    private final UiTextArea components;
    private final FieldBlock logLimitBlock;
    private final UiTextInput logLimit;
    private final FieldBlock timeoutBlock;
    private final UiTextInput timeout;
    private final ToggleFieldRow blackboxProbingRow;
    private final UiControl blackboxProbing;
    private final FieldBlock blacklistBlock;
    private final UiTextArea blacklist;
    private boolean advancedOpen;
    private boolean followBuiltins;
    private boolean overrideComponents;
    private boolean blackboxProbingEnabled;
    private @Nullable Draft baseline;
    private @Nullable UpdateTrackedLootTablePayload.Replace pendingDraft;
    private long draftResources;
    private long draftRevision = -1;
    private @Nullable EditRequest<TrackingResult> pendingRequest;
    private RequestStage requestStage = RequestStage.IDLE;
    private boolean requested;

    public LootTrackingConfigScreen(Screen parent) {
        super(parent, text("title"));
        Font uiFont = Minecraft.getInstance().font;
        UiRect unlaid = new UiRect(0, 0, 0, 0);
        enableAll = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                text("enable_all"), this::enableAllBuiltins);
        disableAll = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont,
                text("disable_all"), this::disableAllBuiltins);
        reload = UiControls.button(theme(), UiControlRole.PRIMARY, unlaid, uiFont,
                text("load_current"), this::reviewLatestVersion);
        advanced = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont, Component.empty(), null);
        componentsOverride = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont, Component.empty(), null);
        reload.setVisible(false);

        addDynamicSection(builtinHeader, builtinHeader);
        NoteBlock builtinNote = new NoteBlock(text("section.builtin_hint"), theme().get().textScheme().hint());
        addDynamicSection(builtinNote, builtinNote);
        addBuiltinRuleControls();

        addDynamicSection(customHeader, customHeader);
        additional = createRuleArea(text("additional_title"), "archaeology/\nminecraft:chests/buried_treasure");
        FieldBlock additionalBlock = new FieldBlock(text("additional_title"), text("additional_hint"), additional, MULTILINE_HEIGHT);
        registerEditor(additional);
        addDynamicSection(additionalBlock, additionalBlock);

        exclusions = createRuleArea(text("excluded_title"), "minecraft:chests/ancient_city");
        FieldBlock excludedBlock = new FieldBlock(text("excluded_title"), text("excluded_hint"), exclusions, MULTILINE_HEIGHT);
        registerEditor(exclusions);
        addDynamicSection(excludedBlock, excludedBlock);

        addField(Component.empty(), advanced, 20);

        componentsOverrideRow = new ToggleFieldRow(text("override_components"), text("override_components_hint"),
                componentsOverride);
        addDynamicSection(componentsOverrideRow, componentsOverrideRow);
        setComponentsOverride(false);

        components = createRuleArea(text("components_title"), "relics:data");
        componentsBlock = new FieldBlock(text("components_title"), text("components_hint"), components, COMPONENTS_HEIGHT);
        registerEditor(components);
        addDynamicSection(componentsBlock, componentsBlock);

        logLimit = new UiTextInput(theme(), uiFont, text("log_limit_title")).setValue("");
        logLimit.setOnCancel(this::onClose);
        logLimitBlock = new FieldBlock(text("log_limit_title"),
                text("log_limit_hint", LootTrackingSettings.DEFAULT_LOG_ENTRIES,
                        LootTrackingSettings.MIN_LOG_ENTRIES, LootTrackingSettings.MAX_LOG_ENTRIES),
                logLimit, 20);
        registerEditor(logLimit);
        addDynamicSection(logLimitBlock, logLimitBlock);

        timeout = new UiTextInput(theme(), uiFont, text("timeout_title")).setValue("");
        timeout.setOnCancel(this::onClose);
        timeoutBlock = new FieldBlock(text("timeout_title"),
                text("timeout_time", LootTrackingSettings.DEFAULT_TIMEOUT_TICKS,
                        formatSeconds(LootTrackingSettings.DEFAULT_TIMEOUT_TICKS)),
                timeout, 20);
        registerEditor(timeout);
        addDynamicSection(timeoutBlock, timeoutBlock);

        blackboxProbing = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid, uiFont, Component.empty(), null);
        blackboxProbingRow = new ToggleFieldRow(text("blackbox_title"), text("blackbox_hint"), blackboxProbing);
        addDynamicSection(blackboxProbingRow, blackboxProbingRow);
        setBlackboxProbing(LootTrackingSettings.DEFAULT_BLACKBOX_PROBING_ENABLED);

        blacklist = createRuleArea(text("blackbox_blacklist_title"), "mod_id\nmod_id:modifier");
        blacklistBlock = new FieldBlock(text("blackbox_blacklist_title"), text("blackbox_blacklist_hint"),
                blacklist, COMPONENTS_HEIGHT);
        registerEditor(blacklist);
        addDynamicSection(blacklistBlock, blacklistBlock);

        installModalStack(modals);
    }

    private void addBuiltinRuleControls() {
        UiWidgetRow actions = new UiWidgetRow(RULE_ACTION_GAP, UiWidgetRow.Alignment.START);
        actions.add(enableAll, BULK_ACTION_WIDTH);
        actions.add(disableAll, BULK_ACTION_WIDTH);
        actions.add(reload, UiLinearLayout.Child.remain(0, 128));
        addRow(actions, RULE_ACTION_HEIGHT);
        addCompactSection(builtinRules, builtinRules.height());
        builtinRules.refreshLabels();
    }

    private UiTextArea createRuleArea(Component label, String example) {
        UiTextArea area = new UiTextArea(theme(), Minecraft.getInstance().font, label).setValue("");
        area.setAccessibleName(label);
        area.setOnCancel(this::onClose);
        area.setMaxLength(UpdateTrackedLootTablePayload.MAX_CONFIG_CHARS);
        area.setHint(Component.literal(example));
        area.setOnOverflow(() -> showFeedback(text("too_large"), FeedbackKind.ERROR));
        return area;
    }

    private void enableAllBuiltins() {
        followBuiltins = true;
        for (Builtin rule : LootTrackingRules.BUILTINS) disabledBuiltinRules.remove(rule.id());
        builtinRules.refreshLabels();
    }

    private void disableAllBuiltins() {
        followBuiltins = false;
        builtinRules.refreshLabels();
    }

    private boolean isBuiltinEnabled(Builtin rule) {
        return followBuiltins && !disabledBuiltinRules.contains(rule.id());
    }

    private int enabledBuiltinCount() {
        int count = 0;
        for (Builtin rule : LootTrackingRules.BUILTINS) {
            if (isBuiltinEnabled(rule)) count++;
        }
        return count;
    }

    private void toggleBuiltin(Builtin rule) {
        if (isBuiltinEnabled(rule)) {
            disabledBuiltinRules.add(rule.id());
        } else {
            // 从全部禁用恢复单条时，其余内置规则继续关闭。
            if (!followBuiltins) {
                followBuiltins = true;
                for (Builtin builtin : LootTrackingRules.BUILTINS) disabledBuiltinRules.add(builtin.id());
            }
            disabledBuiltinRules.remove(rule.id());
        }
        builtinRules.refreshLabels();
    }

    @Override
    public boolean isPauseScreen() {
        // 从考古笔记管理页打开时保持不暂停；从 Esc → Mods 打开时延续父屏暂停以保护单人玩家安全。
        return parentScreen() != null && parentScreen().isPauseScreen();
    }

    @Override
    protected int contentMaxWidth() {
        return CONTENT_MAX_WIDTH;
    }

    @Override
    protected void init() {
        super.init();
        if (!requested && isConnected()) {
            requested = true;
            LootTableManagementClientState.requestConfiguration();
        }
    }

    @Override
    protected void prepareUi() {
        ConfigView snapshot = LootTableManagementClientState.configuration();
        if (draftRevision < 0) loadSnapshot(snapshot);
        var reply = pendingRequest == null ? null : pendingRequest.poll();
        if (reply != null) {
            var edit = pendingDraft;
            pendingRequest = null;
            pendingDraft = null;
            requestStage = RequestStage.IDLE;
            switch (reply) {
                case EditReply.Failed(var reason) -> showFeedback(resultMessage(reason), FeedbackKind.WARNING);
                case EditReply.Finished(var result) -> {
                    if (result.preview() != null) {
                        long revision = draftRevision;
                        long resources = draftResources;
                        LootTrackingPreviewDialog.open(modals, theme(), font, height, result.preview(), () -> {
                            requestStage = RequestStage.APPLYING;
                            pendingRequest = LootTableManagementClientState.submit(revision, resources, edit);
                        });
                    } else {
                        if (result.status() == EditResult.APPLIED || result.status() == EditResult.UNCHANGED
                                || result.status() == EditResult.APPLY_FAILED) {
                            loadSnapshot(LootTableManagementClientState.configuration());
                        }
                        showFeedback(resultMessage(result.status()), feedbackFor(result.status()));
                    }
                }
            }
        }
        super.prepareUi();
        boolean editable = canEdit();
        int enabledBuiltins = enabledBuiltinCount();
        int totalBuiltins = LootTrackingRules.BUILTINS.size();
        builtinHeader.update(
                enabledBuiltins == 0 ? text("section.builtin_all_disabled") : text("section.builtin_count", enabledBuiltins, totalBuiltins),
                enabledBuiltins == 0 ? theme().get().textScheme().accent() : theme().get().textScheme().positive());
        int additionalCount = countNonBlankLines(additional.value());
        int excludedCount = countNonBlankLines(exclusions.value());
        customHeader.update(
                additionalCount == 0 && excludedCount == 0
                        ? text("section.custom_empty")
                        : text("section.custom_count", additionalCount, excludedCount),
                theme().get().textScheme().hint());

        componentsOverrideRow.setVisible(advancedOpen);
        componentsOverride.setEnabled(editable);
        componentsBlock.setVisible(advancedOpen);
        components.setEnabled(editable && overrideComponents);
        logLimitBlock.setVisible(advancedOpen);
        timeoutBlock.setVisible(advancedOpen);
        blackboxProbingRow.setVisible(advancedOpen);
        blackboxProbing.setEnabled(editable);
        blacklistBlock.setVisible(advancedOpen);
        blacklist.setEnabled(editable);
        if (advancedOpen) {
            updateTimeoutHint();
        }
        advanced.configure(font, text(advancedOpen ? "hide_advanced" : "show_advanced"),
                UiAtlas.icon(advancedOpen ? UiAtlas.Icon.CHEVRON_UP : UiAtlas.Icon.CHEVRON_DOWN),
                List.of(), () -> {
                    advancedOpen = !advancedOpen;
                    invalidateBodyLayout();
                });
        enableAll.setEnabled(editable && enabledBuiltins < totalBuiltins);
        disableAll.setEnabled(editable && enabledBuiltins > 0);
        for (UiControl toggle : builtinRules.inputChildren()) toggle.setEnabled(editable);
        reload.setVisible(snapshot != null && snapshot.settingsJson() != null
                && isStale(snapshot) && pendingRequest == null && isConnected());
    }

    private void updateTimeoutHint() {
        String value = timeout.value().trim();
        try {
            long ticks = value.isEmpty() ? LootTrackingSettings.DEFAULT_TIMEOUT_TICKS : Long.parseLong(value);
            boolean outOfRange = ticks < LootTrackingSettings.MIN_TIMEOUT_TICKS
                    || ticks > LootTrackingSettings.MAX_TIMEOUT_TICKS;
            if (outOfRange) {
                timeoutBlock.updateHint(
                        text("timeout_range", LootTrackingSettings.MIN_TIMEOUT_TICKS,
                                LootTrackingSettings.MAX_TIMEOUT_TICKS),
                        theme().get().textScheme().negative());
            } else {
                timeoutBlock.updateHint(
                        text("timeout_time", ticks, formatSeconds(ticks)),
                        theme().get().textScheme().hint());
            }
        } catch (NumberFormatException exception) {
            timeoutBlock.updateHint(
                    text("timeout_range", LootTrackingSettings.MIN_TIMEOUT_TICKS,
                            LootTrackingSettings.MAX_TIMEOUT_TICKS),
                    theme().get().textScheme().negative());
        }
    }

    private static String formatSeconds(long ticks) {
        return String.format(Locale.ROOT, "%.1f", ticks / 20.0);
    }

    private static int countNonBlankLines(String text) {
        int count = 0;
        for (String line : text.lines().toList()) {
            if (!line.trim().isEmpty()) count++;
        }
        return count;
    }

    private boolean isStale(ConfigView snapshot) {
        return draftRevision != snapshot.revision() || draftResources != snapshot.resourceRevision();
    }

    private boolean hasUnsavedChanges() {
        return baseline != null && !readDraft().equals(baseline);
    }

    private boolean hasPendingServerApplication(@Nullable ConfigView snapshot) {
        return snapshot != null && snapshot.application() != Application.APPLIED;
    }

    @Override
    protected boolean canEdit() {
        ConfigView snapshot = LootTableManagementClientState.configuration();
        return isConnected() && draftRevision >= 0 && snapshot != null && snapshot.canEdit()
                && snapshot.isWritable() && snapshot.settingsJson() != null && pendingRequest == null;
    }

    @Override
    protected boolean canSave() {
        ConfigView snapshot = LootTableManagementClientState.configuration();
        return canEdit() && snapshot != null && !isStale(snapshot)
                && (hasUnsavedChanges() || hasPendingServerApplication(snapshot));
    }

    @Override
    protected UiControlRole saveButtonRole() {
        return canSave() ? UiControlRole.PRIMARY : UiControlRole.SECONDARY;
    }

    @Override
    protected Component saveLabel() {
        return text("apply");
    }

    @Override
    protected List<Component> saveTooltip() {
        ConfigView snapshot = LootTableManagementClientState.configuration();
        if (!canEdit()) return List.of();
        if (snapshot != null && isStale(snapshot)) return List.of(text("conflict"));
        if (!hasUnsavedChanges() && !hasPendingServerApplication(snapshot)) return List.of(text("apply_disabled_hint"));
        return List.of(text("apply_hint"));
    }

    @Override
    protected List<Component> resetTooltip() {
        return List.of(text("reset_rules_hint"));
    }

    @Override
    protected Component notice() {
        if (!isConnected()) return text("enter_world");
        ConfigView snapshot = LootTableManagementClientState.configuration();
        if (snapshot == null) return text("loading");
        if (!snapshot.isWritable()) return text("read_error");
        if (snapshot.settingsJson() == null) return text("too_large");
        if (requestStage == RequestStage.PREVIEWING) return text("previewing");
        if (requestStage == RequestStage.APPLYING) return text("applying");
        if (isStale(snapshot) && pendingRequest == null) return text("conflict");
        if (!snapshot.canEdit()) return text("read_only");
        if (snapshot.application() != Application.APPLIED) return applicationMessage(snapshot);
        if (hasUnsavedChanges()) return text("draft_dirty", enabledBuiltinCount(), LootTrackingRules.BUILTINS.size());
        return text("summary_active", enabledBuiltinCount(), LootTrackingRules.BUILTINS.size());
    }

    @Override
    protected int noticeColor() {
        if (!isConnected()) return theme().get().textScheme().label();
        ConfigView snapshot = LootTableManagementClientState.configuration();
        if (snapshot == null) return theme().get().textScheme().label();
        if (!snapshot.isWritable() || snapshot.settingsJson() == null) return theme().get().textScheme().negative();
        if (requestStage != RequestStage.IDLE) return theme().get().textScheme().accent();
        if (isStale(snapshot)) return theme().get().textScheme().accent();
        if (!snapshot.canEdit()) return theme().get().textScheme().label();
        if (snapshot.application() == Application.FAILED) return theme().get().textScheme().negative();
        if (snapshot.application() == Application.PENDING || hasUnsavedChanges()) return theme().get().textScheme().accent();
        return theme().get().textScheme().positive();
    }

    static Component applicationMessage(ConfigView snapshot) {
        return text("application." + snapshot.application().name().toLowerCase(Locale.ROOT),
                snapshot.revision(), snapshot.appliedRevision());
    }

    @Override
    protected void renderThemedUi(GuiGraphics graphics, double x, double y, float delta) {
        super.renderThemedUi(graphics, x, y, delta);
        modals.render(graphics, font, UiPointer.at(x, y));
    }

    @Override
    protected Component resetLabel() {
        return text("reset_rules");
    }

    @Override
    protected void resetDraft() {
        disabledBuiltinRules.clear();
        enableAllBuiltins();
        additional.setValue("");
        exclusions.setValue("");
    }

    @Override
    protected boolean saveDraft() {
        ConfigView snapshot = LootTableManagementClientState.configuration();
        if (snapshot == null || isStale(snapshot)) {
            showFeedback(text("conflict"), FeedbackKind.WARNING);
            return false;
        }
        if (!hasUnsavedChanges() && !hasPendingServerApplication(snapshot)) {
            showFeedback(text("unchanged"), FeedbackKind.INFO);
            return false;
        }
        Draft draft = readDraft();
        try {
            List<String> additionalRules = validateLines(draft.additional(), "additional_title", true);
            List<String> excludedTables = validateLines(draft.excluded(), "excluded_title", false);
            List<String> signatureExclusions = draft.overrideComponents()
                    ? validateLines(draft.components(), "components_title", false) : null;
            LootTrackingSettings settings = new LootTrackingSettings(draft.followBuiltins(), draft.disabled(),
                    additionalRules, excludedTables, signatureExclusions,
                    draft.logLimit().isBlank() ? null : Integer.valueOf(draft.logLimit().trim()),
                    draft.timeout().isBlank() ? null : Long.valueOf(draft.timeout().trim()),
                    draft.blackboxProbingEnabled(), draft.blacklist().lines().map(String::trim)
                    .filter(line -> !line.isEmpty()).toList());
            String encoded = LootTrackingConfigFile.encodeSettings(settings);
            if (encoded.length() > UpdateTrackedLootTablePayload.MAX_CONFIG_CHARS) {
                showFeedback(text("too_large"), FeedbackKind.ERROR);
                return false;
            }
            showFeedback(Component.empty(), FeedbackKind.INFO);
            pendingDraft = new UpdateTrackedLootTablePayload.Replace(encoded);
            requestStage = RequestStage.PREVIEWING;
            pendingRequest = LootTableManagementClientState.requestPreview(draftRevision, draftResources, pendingDraft);
        } catch (InvalidLine exception) {
            showFeedback(exception.message, FeedbackKind.ERROR);
        } catch (NumberFormatException exception) {
            showFeedback(Component.translatable("unsuspiciousblock.config.invalid_number"), FeedbackKind.ERROR);
        } catch (IllegalArgumentException exception) {
            showFeedback(text("invalid_value", exception.getMessage()), FeedbackKind.ERROR);
        }
        return false;
    }

    private static List<String> validateLines(String value, String field, boolean selector) {
        List<String> result = new ArrayList<>();
        List<String> lines = value.lines().toList();
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index).trim();
            if (line.isEmpty()) continue;
            var pattern = selector ? LootTablePattern.parse(line) : null;
            var exact = selector ? null : ResourceLocation.tryParse(line);
            boolean valid = selector ? pattern != null && pattern.isValidSelector()
                    : exact != null && !exact.getPath().isEmpty() && line.equals(exact.toString());
            if (!valid) throw new InvalidLine(text("invalid_line", text(field), index + 1, line));
            result.add(line);
        }
        return List.copyOf(result);
    }

    private static final class InvalidLine extends RuntimeException {
        private final Component message;

        private InvalidLine(Component message) { this.message = message; }
    }

    @Override
    public void removed() {
        if (pendingRequest != null) pendingRequest.close();
        pendingRequest = null;
        pendingDraft = null;
        requestStage = RequestStage.IDLE;
        if (requested) {
            LootTableManagementClientState.closeSnapshot();
            requested = false;
        }
        super.removed();
    }

    @Override
    public void onClose() {
        if (!isConnected() || !hasUnsavedChanges()) {
            super.onClose();
            return;
        }
        modals.push(UiModal.create(theme(), font).title(text("discard_title"))
                .message(text("discard_message"))
                .confirm(text("discard"), super::onClose)
                .cancel(text("continue_editing")));
    }

    private static FeedbackKind feedbackFor(EditResult result) {
        return switch (result) {
            case APPLIED, SAVED, PREVIEWED -> FeedbackKind.SUCCESS;
            case UNCHANGED -> FeedbackKind.INFO;
            case CONFLICT, SUPERSEDED, READ_ONLY -> FeedbackKind.WARNING;
            case INVALID, WRITE_FAILED, PREVIEW_FAILED, APPLY_FAILED -> FeedbackKind.ERROR;
        };
    }

    static Component resultMessage(EditResult result) {
        return text(result.name().toLowerCase(Locale.ROOT));
    }

    static Component resultMessage(EditFailure reason) {
        return switch (reason) {
            case EXPIRED -> text("edit_expired");
            case DISCONNECTED -> text("edit_disconnected");
            case INVALID_BATCH -> resultMessage(EditResult.INVALID);
        };
    }

    private void reviewLatestVersion() {
        ConfigView snapshot = LootTableManagementClientState.configuration();
        if (snapshot == null || snapshot.settingsJson() == null) return;
        Draft recent = Draft.from(LootTrackingConfigFile.decodeSettings(snapshot.settingsJson()));
        Draft draft = readDraft();
        Draft initial = baseline;
        if (initial == null || draft.equals(initial)) {
            loadSnapshot(snapshot);
            return;
        }
        modals.push(UiModal.create(theme(), font).title(text("conflict_title"))
                .message(text("rebase_message"))
                .confirm(text("keep_changes"), () -> {
                    Draft merged = draft.merge(initial, recent);
                    loadSnapshot(snapshot);
                    writeDraft(merged);
                })
                .confirm(text("load_without_draft"), () -> loadSnapshot(snapshot))
                .cancel(text("continue_editing")));
    }

    private void loadSnapshot(@Nullable ConfigView snapshot) {
        if (snapshot == null || snapshot.settingsJson() == null) return;
        draftRevision = snapshot.revision();
        draftResources = snapshot.resourceRevision();
        baseline = Draft.from(LootTrackingConfigFile.decodeSettings(snapshot.settingsJson()));
        writeDraft(baseline);
        showFeedback(Component.empty(), FeedbackKind.INFO);
    }

    private Draft readDraft() {
        return new Draft(followBuiltins, List.copyOf(disabledBuiltinRules), additional.value(), exclusions.value(),
                overrideComponents, components.value(), logLimit.value(), timeout.value(),
                blackboxProbingEnabled, blacklist.value());
    }

    private void writeDraft(Draft draft) {
        followBuiltins = draft.followBuiltins();
        disabledBuiltinRules.clear();
        disabledBuiltinRules.addAll(draft.disabled());
        builtinRules.refreshLabels();
        additional.setValue(draft.additional());
        exclusions.setValue(draft.excluded());
        setComponentsOverride(draft.overrideComponents());
        components.setValue(draft.components());
        logLimit.setValue(draft.logLimit());
        timeout.setValue(draft.timeout());
        setBlackboxProbing(draft.blackboxProbingEnabled());
        blacklist.setValue(draft.blacklist());
    }

    private record Draft(boolean followBuiltins, List<String> disabled, String additional, String excluded,
                         boolean overrideComponents, String components, String logLimit, String timeout,
                         boolean blackboxProbingEnabled, String blacklist) {
        private static Draft from(LootTrackingSettings settings) {
            return new Draft(settings.followBuiltinRules(), settings.disabledBuiltinRules(),
                    String.join("\n", settings.additionalTrackingRules()), String.join("\n", settings.excludedLootTables()),
                    settings.signatureExcludedComponents() != null, String.join("\n", settings.signatureExclusions()),
                    Objects.toString(settings.maxLogEntriesPerTable(), ""),
                    Objects.toString(settings.trackingTimeoutTicks(), ""), settings.blackboxProbingEnabled(),
                    String.join("\n", settings.blackboxProbingBlacklist()));
        }

        private Draft merge(Draft initial, Draft recent) {
            return new Draft(keep(followBuiltins, initial.followBuiltins, recent.followBuiltins),
                    keep(disabled, initial.disabled, recent.disabled),
                    keep(additional, initial.additional, recent.additional), keep(excluded, initial.excluded, recent.excluded),
                    keep(overrideComponents, initial.overrideComponents, recent.overrideComponents),
                    keep(components, initial.components, recent.components), keep(logLimit, initial.logLimit, recent.logLimit),
                    keep(timeout, initial.timeout, recent.timeout),
                    keep(blackboxProbingEnabled, initial.blackboxProbingEnabled, recent.blackboxProbingEnabled),
                    keep(blacklist, initial.blacklist, recent.blacklist));
        }

        private static <T> T keep(T draft, T initial, T recent) {
            return draft.equals(initial) ? recent : draft;
        }
    }

    private void setComponentsOverride(boolean selected) {
        overrideComponents = selected;
        Component state = text(selected ? "override_custom" : "override_default");
        componentsOverride.setSelected(selected);
        componentsOverride.configure(Minecraft.getInstance().font, state,
                selected ? theme().get().textScheme().positive() : theme().get().textScheme().label(),
                UiAtlas.icon(selected ? UiAtlas.Icon.DARK_TRACKED : UiAtlas.Icon.DARK_UNTRACKED),
                List.of(text("override_components_hint")),
                () -> setComponentsOverride(!overrideComponents));
        componentsOverride.setAccessibleName(text("toggle", text("override_components"), state));
    }

    private void setBlackboxProbing(boolean enabled) {
        blackboxProbingEnabled = enabled;
        Component state = text(enabled ? "blackbox_on" : "blackbox_off");
        blackboxProbing.setSelected(enabled);
        blackboxProbing.configure(Minecraft.getInstance().font, state,
                enabled ? theme().get().textScheme().positive() : theme().get().textScheme().label(),
                UiAtlas.icon(enabled ? UiAtlas.Icon.DARK_TRACKED : UiAtlas.Icon.DARK_UNTRACKED),
                List.of(text("blackbox_hint")), () -> setBlackboxProbing(!blackboxProbingEnabled));
        blackboxProbing.setAccessibleName(text("toggle", text("blackbox_title"), state));
    }

    /** 分区标题 + 右侧轻量统计 + 底部细分隔线。 */
    private final class SectionHeader implements UiWidget, UiFormLayout.Control {
        private static final int HEIGHT = 15;
        private final Component title;
        private Component badge = Component.empty();
        private int badgeColor = theme().get().textScheme().hint();
        private UiRect bounds = new UiRect(0, 0, 0, 0);

        private SectionHeader(Component title) {
            this.title = title;
        }

        private void update(Component nextBadge, int nextColor) {
            this.badge = nextBadge;
            this.badgeColor = nextColor;
        }

        @Override public int preferredWidth(int availableWidth) { return availableWidth; }
        @Override public int measureHeight(int width) { return HEIGHT; }
        @Override public UiRect bounds() { return bounds; }
        @Override public void setBounds(int x, int y, int width, int height) { bounds = new UiRect(x, y, width, height); }

        @Override
        public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
            String badgeText = badge.getString();
            int badgeWidth = badgeText.isEmpty() ? 0 : font.width(badgeText);
            int maxTitleWidth = Math.max(0, bounds.width() - (badgeWidth > 0 ? badgeWidth + 8 : 0));
            graphics.drawString(font, TextScroll.trimToWidth(font, title.getString(), maxTitleWidth, TextScroll.DEFAULT_ELLIPSIS),
                    bounds.x(), bounds.y() + 1, theme().get().textScheme().title(), false);
            if (badgeWidth > 0) {
                graphics.drawString(font, badgeText, bounds.right() - badgeWidth, bounds.y() + 1, badgeColor, false);
            }
            graphics.fill(bounds.x(), bounds.bottom() - 2, bounds.right(), bounds.bottom() - 1, SECTION_DIVIDER);
        }
    }

    /** 自动按宽度折行的只读说明块。 */
    private static final class NoteBlock implements UiWidget, UiFormLayout.Control {
        private final Component message;
        private final int color;
        private List<Component> lines = List.of();
        private UiRect bounds = new UiRect(0, 0, 0, 0);

        private NoteBlock(Component message, int color) {
            this.message = message;
            this.color = color;
        }

        @Override public int preferredWidth(int availableWidth) { return availableWidth; }

        @Override
        public int measureHeight(int width) {
            TextMeasurer measurer = TextMeasurer.of(Minecraft.getInstance().font);
            lines = measurer.wrap(message, Math.max(40, width));
            return Math.max(1, lines.size()) * (measurer.lineHeight() + 2);
        }

        @Override public UiRect bounds() { return bounds; }
        @Override public void setBounds(int x, int y, int width, int height) { bounds = new UiRect(x, y, width, height); }

        @Override
        public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
            int y = bounds.y();
            for (Component line : lines) {
                graphics.drawString(font, line, bounds.x(), y, color, false);
                y += font.lineHeight + 2;
            }
        }
    }

    /** 紧凑字段块：标题 + 可自动折行的说明文字 + 下方实际输入控件。 */
    private final class FieldBlock implements UiWidget, UiInputContainer, UiFormLayout.Control {
        private static final int TITLE_GAP = 2;
        private static final int EDITOR_GAP = 4;
        private final Component title;
        private Component hint;
        private int hintColor = theme().get().textScheme().hint();
        private final UiWidget editor;
        private final int editorHeight;
        private final UiChildren<UiInputTarget> children = new UiChildren<>();
        private List<Component> wrappedHint = List.of();
        private boolean visible = true;
        private UiRect bounds = new UiRect(0, 0, 0, 0);

        private FieldBlock(Component title, Component hint, UiWidget editor, int editorHeight) {
            this.title = title;
            this.hint = hint;
            this.editor = editor;
            this.editorHeight = editorHeight;
            children.add(editor);
        }

        private void setVisible(boolean nextVisible) {
            if (this.visible == nextVisible) return;
            this.visible = nextVisible;
            if (editor instanceof UiStatefulWidget stateful) {
                stateful.setVisible(nextVisible);
            }
            invalidateBodyLayout();
        }

        private void updateHint(Component nextHint, int nextColor) {
            if (this.hint.equals(nextHint) && this.hintColor == nextColor) return;
            this.hint = nextHint;
            this.hintColor = nextColor;
            invalidateBodyLayout();
        }

        @Override public boolean isVisible() { return visible; }
        @Override public int preferredWidth(int availableWidth) { return availableWidth; }

        @Override
        public int measureHeight(int width) {
            TextMeasurer measurer = TextMeasurer.of(Minecraft.getInstance().font);
            wrappedHint = hint.getString().isEmpty() ? List.of() : measurer.wrap(hint, Math.max(40, width));
            int headerHeight = measurer.lineHeight() + TITLE_GAP
                    + wrappedHint.size() * (measurer.lineHeight() + 1) + EDITOR_GAP;
            return headerHeight + editorHeight;
        }

        @Override public UiRect bounds() { return bounds; }

        @Override
        public void setBounds(int x, int y, int width, int height) {
            bounds = new UiRect(x, y, width, height);
            int editorY = bounds.bottom() - editorHeight;
            editor.setBounds(x, editorY, width, editorHeight);
        }

        @Override public UiChildren<UiInputTarget> inputChildren() { return children; }
        @Override public @Nullable UiPointerHit hitTest(double x, double y) { return UiInputContainer.super.hitTest(x, y); }
        @Override public long focusRevision() { return UiInputContainer.super.focusRevision(); }
        @Override public void addFocusTargets(Consumer<UiFocusTarget> out) { UiInputContainer.super.addFocusTargets(out); }

        @Override
        public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
            if (!visible) return;
            int y = bounds.y();
            graphics.drawString(font, title, bounds.x(), y, theme().get().textScheme().body(), false);
            y += font.lineHeight + TITLE_GAP;
            for (Component line : wrappedHint) {
                graphics.drawString(font, line, bounds.x(), y, hintColor, false);
                y += font.lineHeight + 1;
            }
            editor.render(graphics, font, pointer.resolve(this));
        }
    }

    /** 左侧标题+副说明、右侧紧凑开关的高级设置行。 */
    private final class ToggleFieldRow implements UiWidget, UiInputContainer, UiFormLayout.Control {
        private static final int TOGGLE_WIDTH = 76;
        private static final int TOGGLE_HEIGHT = 18;
        private static final int GAP = 10;
        private final Component title;
        private final Component subtitle;
        private final UiControl toggle;
        private final UiChildren<UiInputTarget> children = new UiChildren<>();
        private boolean visible = true;
        private UiRect bounds = new UiRect(0, 0, 0, 0);

        private ToggleFieldRow(Component title, Component subtitle, UiControl toggle) {
            this.title = title;
            this.subtitle = subtitle;
            this.toggle = toggle;
            children.add(toggle);
        }

        private void setVisible(boolean nextVisible) {
            if (this.visible == nextVisible) return;
            this.visible = nextVisible;
            toggle.setVisible(nextVisible);
            invalidateBodyLayout();
        }

        @Override public boolean isVisible() { return visible; }
        @Override public int preferredWidth(int availableWidth) { return availableWidth; }
        @Override public int measureHeight(int width) { return 26; }
        @Override public UiRect bounds() { return bounds; }

        @Override
        public void setBounds(int x, int y, int width, int height) {
            bounds = new UiRect(x, y, width, height);
            int toggleWidth = Math.min(width, TOGGLE_WIDTH);
            toggle.setBounds(bounds.right() - toggleWidth - 4, y + (height - TOGGLE_HEIGHT) / 2, toggleWidth, TOGGLE_HEIGHT);
        }

        @Override public UiChildren<UiInputTarget> inputChildren() { return children; }
        @Override public @Nullable UiPointerHit hitTest(double x, double y) { return UiInputContainer.super.hitTest(x, y); }
        @Override public long focusRevision() { return UiInputContainer.super.focusRevision(); }
        @Override public void addFocusTargets(Consumer<UiFocusTarget> out) { UiInputContainer.super.addFocusTargets(out); }

        @Override
        public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
            if (!visible) return;
            UiPointer resolved = pointer.resolve(this);
            boolean hovered = resolved.contains(bounds);
            graphics.fill(bounds.x(), bounds.y(), bounds.right(), bounds.bottom(), hovered ? CARD_HOVER_BG : CARD_BG);
            graphics.fill(bounds.x(), bounds.bottom() - 1, bounds.right(), bounds.bottom(), CARD_BORDER);
            int textWidth = Math.max(0, toggle.bounds().x() - bounds.x() - GAP - 6);
            graphics.drawString(font, TextScroll.trimToWidth(font, title.getString(), textWidth, TextScroll.DEFAULT_ELLIPSIS),
                    bounds.x() + 6, bounds.y() + 3, theme().get().textScheme().body(), false);
            graphics.drawString(font, TextScroll.trimToWidth(font, subtitle.getString(), textWidth, TextScroll.DEFAULT_ELLIPSIS),
                    bounds.x() + 6, bounds.y() + 14, theme().get().textScheme().hint(), false);
            toggle.render(graphics, font, resolved);
        }
    }

    private final class BuiltinRuleList implements UiWidget, UiInputContainer {
        private static final int ROW_HEIGHT = 26;
        private static final int ROW_GAP = 3;
        private static final int TOGGLE_WIDTH = 68;
        private static final int TOGGLE_HEIGHT = 18;
        private static final int TOGGLE_GAP = 10;
        private static final int TEXT_LEFT_PADDING = 8;
        private final UiChildren<UiControl> toggles = new UiChildren<>();
        private final List<Component> labels = LootTrackingRules.BUILTINS.stream()
                .map(rule -> text("builtin." + rule.id())).toList();
        private final List<UiRect> rowBounds = new ArrayList<>();
        private UiRect bounds = new UiRect(0, 0, 0, 0);

        private BuiltinRuleList() {
            Font font = Minecraft.getInstance().font;
            UiRect unlaid = new UiRect(0, 0, 0, 0);
            for (Builtin rule : LootTrackingRules.BUILTINS) {
                UiControl toggle = UiControls.button(theme(), UiControlRole.SECONDARY, unlaid,
                        font, Component.empty(), null);
                toggle.setLayoutKey("loot-tracking/builtin/" + rule.id());
                toggles.add(toggle);
                rowBounds.add(unlaid);
            }
        }

        private int height() {
            return toggles.size() * (ROW_HEIGHT + ROW_GAP) - ROW_GAP;
        }

        private void refreshLabels() {
            Font uiFont = Minecraft.getInstance().font;
            for (int index = 0; index < toggles.size(); index++) {
                Builtin rule = LootTrackingRules.BUILTINS.get(index);
                boolean enabled = isBuiltinEnabled(rule);
                Component label = labels.get(index);
                Component state = text(enabled ? "rule_enabled" : "rule_disabled");
                UiControl toggle = toggles.get(index);
                toggle.setSelected(enabled);
                toggle.configure(uiFont, state,
                        enabled ? theme().get().textScheme().positive() : theme().get().textScheme().hint(),
                        UiAtlas.icon(enabled ? UiAtlas.Icon.DARK_TRACKED : UiAtlas.Icon.DARK_UNTRACKED),
                        rowTooltip(rule, label, state),
                        () -> toggleBuiltin(rule));
                toggle.setAccessibleName(text("toggle", label, state));
            }
        }

        private List<Component> rowTooltip(Builtin rule, Component label, Component state) {
            return List.of(
                    label,
                    text("builtin_selector_tip", rule.selector()),
                    text("builtin_state_tip", state)
            );
        }

        @Override
        public UiRect bounds() {
            return bounds;
        }

        @Override
        public void setBounds(int x, int y, int width, int height) {
            bounds = new UiRect(x, y, width, height);
            int toggleWidth = Math.min(width, TOGGLE_WIDTH);
            for (int index = 0; index < toggles.size(); index++) {
                int rowY = y + index * (ROW_HEIGHT + ROW_GAP);
                rowBounds.set(index, new UiRect(x, rowY, width, ROW_HEIGHT));
                toggles.get(index).setBounds(bounds.right() - toggleWidth - 4,
                        rowY + (ROW_HEIGHT - TOGGLE_HEIGHT) / 2, toggleWidth, TOGGLE_HEIGHT);
            }
        }

        @Override
        public UiChildren<UiControl> inputChildren() {
            return toggles;
        }

        @Override
        public @Nullable UiPointerHit hitTest(double x, double y) {
            UiPointerHit childHit = UiInputContainer.super.hitTest(x, y);
            if (childHit != null) return childHit;
            for (int index = 0; index < rowBounds.size(); index++) {
                UiRect row = rowBounds.get(index);
                if (!row.contains(x, y)) continue;
                Builtin rule = LootTrackingRules.BUILTINS.get(index);
                Component state = text(isBuiltinEnabled(rule) ? "rule_enabled" : "rule_disabled");
                return UiPointerHit.leaf(this, x, y)
                        .withTextTooltip(rowTooltip(rule, labels.get(index), state), row)
                        .preservingFocus();
            }
            return null;
        }

        @Override
        public long focusRevision() {
            return UiInputContainer.super.focusRevision();
        }

        @Override
        public void addFocusTargets(Consumer<UiFocusTarget> out) {
            UiInputContainer.super.addFocusTargets(out);
        }

        @Override
        public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
            UiPointer resolved = pointer.resolve(this);
            for (int index = 0; index < toggles.size(); index++) {
                Builtin rule = LootTrackingRules.BUILTINS.get(index);
                boolean enabled = isBuiltinEnabled(rule);
                UiRect row = rowBounds.get(index);
                UiControl toggle = toggles.get(index);
                UiRect button = toggle.bounds();
                boolean hovered = resolved.contains(row);
                graphics.fill(row.x(), row.y(), row.right(), row.bottom(), hovered ? CARD_HOVER_BG : CARD_BG);
                graphics.fill(row.x(), row.y(), row.x() + 2, row.bottom(),
                        enabled ? ENABLED_ACCENT_BAR : DISABLED_ACCENT_BAR);
                graphics.fill(row.x(), row.bottom() - 1, row.right(), row.bottom(), CARD_BORDER);
                int labelWidth = Math.max(0, button.x() - row.x() - TEXT_LEFT_PADDING - TOGGLE_GAP);
                String name = TextScroll.trimToWidth(font, labels.get(index).getString(), labelWidth, TextScroll.DEFAULT_ELLIPSIS);
                String selector = TextScroll.trimToWidth(font, rule.selector(), labelWidth, TextScroll.DEFAULT_ELLIPSIS);
                graphics.drawString(font, name, row.x() + TEXT_LEFT_PADDING, row.y() + 3,
                        enabled ? theme().get().textScheme().title() : theme().get().textScheme().hint(), false);
                graphics.drawString(font, selector, row.x() + TEXT_LEFT_PADDING, row.y() + 14,
                        theme().get().textScheme().hint(), false);
                toggle.render(graphics, font, resolved);
            }
        }
    }

    private static boolean isConnected() {
        return Minecraft.getInstance().level != null;
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }
}
