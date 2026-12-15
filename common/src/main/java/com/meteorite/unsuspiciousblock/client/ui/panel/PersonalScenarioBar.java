package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement.Role;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload.Entry;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload.Status;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;

import static com.meteorite.unsuspiciousblock.client.state.ScenarioSession.text;

/** 网格和场景页共用的个人态摘要、切换动作与分层说明。 */
final class PersonalScenarioBar {
    static final int ROW_STEP = 18;
    private static final int DIGEST_PREFIX = 12;

    private PersonalScenarioBar() {}

    static void configure(UiControl control, Font font, ScenarioSession session, SyncPersonalScenarioPayload personal,
                          boolean advanced) {
        boolean enabled = personal.canCalculate();
        var first = personal.entries().stream().filter(entry -> entry.status() == Status.ACTIVE)
                .findFirst().orElse(personal.entries().getFirst());
        var action = text(session.showingPersonal() ? "personal.public" : "personal.include");
        var heading = enabled ? action : text("personal.equipment");
        var summary = heading.copy().append(" · ").append(status(first));
        var lines = new ArrayList<Component>();
        lines.add(text(session.showingPersonal() ? "personal.view" : "personal.baseline")
                .copy().withStyle(TooltipBuilder.TITLE));
        for (var entry : personal.entries()) {
            var role = text(entry.role() == Role.ATTACKING_ENTITY ? "personal.attacker" : "personal.actor");
            lines.add(text("personal.item", Component.translatable(entry.nameKey()), role, status(entry)));
            lines.add(Component.translatable(entry.scopeKey()).withStyle(TooltipBuilder.HINT));
            if (advanced) {
                lines.add(Component.literal(entry.modifier().toString()).withStyle(TooltipBuilder.HINT));
            }
        }
        if (enabled) {
            lines.add(action);
        }
        if (advanced) {
            String digest = personal.digest();
            var prefix = digest.substring(0, Math.min(DIGEST_PREFIX, digest.length()));
            lines.add(text("personal.revision", personal.revision(), prefix)
                    .copy().withStyle(TooltipBuilder.HINT));
        }
        int width = control.bounds().width() - 6;
        var label = Component.literal(TextScroll.trimToWidth(font, summary.getString(), width, TextScroll.DEFAULT_ELLIPSIS));
        control.configure(font, label, null, lines, enabled ? session::togglePersonal : null);
        control.setAccessibleName(summary);
        control.setFocusable(enabled);
    }

    private static Component status(Entry entry) {
        return switch (entry.status()) {
            case ACTIVE -> Component.literal(entry.value());
            case INACTIVE -> text("personal.inactive");
            case UNREADABLE -> text("personal.unreadable");
        };
    }
}
