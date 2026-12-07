package com.meteorite.tools.probe.client;

import com.google.gson.JsonParser;
import com.meteorite.meteosuikit.api.control.UiDocumentView;
import com.meteorite.meteosuikit.api.layout.UiLayoutNode;
import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.ClientHooks;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 活动场景控件与同步测量的客户端探针。 */
public final class ScenarioClientProbe {
    private ScenarioClientProbe() {}

    /** 通过活动条件文档的实际指针输入选择环境和条件。 */
    public static String select(Minecraft client, ResourceLocation id, String expectedJson) {
        var expected = JsonParser.parseString(expectedJson).getAsJsonObject();
        var wanted = new HashSet<String>();
        expected.getAsJsonArray("conditions").forEach(value -> wanted.add(value.getAsString()));
        var environment = Environment.valueOf(expected.get("environment").getAsString());
        var screen = (ArchaeologyJournalScreen) client.screen;
        var session = JournalClientConnection.scenario();
        var descriptor = session.descriptor(id);
        if (descriptor == null || descriptor.options() == null) throw new IllegalStateException("Missing scenario controls: " + id);
        var options = descriptor.options();
        var document = document(screen.layoutNodes(), ScenarioSession.text("conditions.heading").getString());
        if (document == null) throw new IllegalStateException("Scenario conditions document is closed: " + id);
        if (session.selection(id).environment() != environment && ScenarioControlsView.hasEnvironmentSelector(options)) {
            click(screen, document, index(rows(document), ScenarioControlsView.environmentLabel(environment).getString(), 0));
        }
        int groupRow = 0;
        for (var group : ScenarioControlsView.groups(options)) {
            var visible = rows(document);
            var title = ScenarioLabel.groupTitle(group).getString();
            groupRow = index(visible, title, groupRow) + 1;
            var choices = ScenarioControlsView.groupChoices(group);
            for (int i = 0; i < choices.size(); i++) {
                var choice = choices.get(i);
                if (!wanted.contains(choice.id()) || ScenarioControlsView.selected(group, choice, session.selection(id).input())) continue;
                int target = groupRow + i;
                if (!visible.get(target).text().getString().equals(ScenarioLabel.groupOptionLabel(group, choice).getString())) {
                    throw new IllegalStateException("Unexpected group option row: " + title);
                }
                click(screen, document, target);
                break;
            }
            groupRow += choices.size();
        }
        for (var row : ScenarioControlsView.rows(options)) {
            var option = row.condition();
            if (option == null) continue;
            boolean positive = wanted.contains(option.id());
            if (!positive && !wanted.contains(ConditionOption.negativeId(option.id()))) continue;
            for (int attempt = 0; attempt < 2; attempt++) {
                var input = session.selection(id).input();
                var state = row.state(options, input, options.worldSelection(input));
                if (Boolean.valueOf(positive).equals(state.outcome())) break;
                click(screen, document, index(rows(document), row.styledLabel(state).getString(), groupRow));
            }
        }
        var actual = CatalogClientProbe.resolvedInput(session, id).key();
        if (!actual.equals(expected.get("key").getAsString())) throw new IllegalStateException("Unexpected scenario input: " + actual);
        return actual;
    }

    private static UiDocumentView document(List<UiLayoutNode> nodes, String title) {
        for (var node : nodes) {
            if (node.target() instanceof UiDocumentView view && node.text().getString().equals(title)) return view;
            var nested = document(node.children(), title);
            if (nested != null) return nested;
        }
        return null;
    }

    private static List<UiLayoutNode> rows(UiDocumentView document) {
        return document.layoutNodes().getFirst().children().stream()
                .filter(node -> node.kind() == UiLayoutNode.Kind.ROW).toList();
    }

    private static int index(List<UiLayoutNode> rows, String label, int start) {
        for (int i = start; i < rows.size(); i++) {
            if (rows.get(i).text().getString().equals(label)) return i;
        }
        throw new IllegalStateException("Missing scenario row: " + label);
    }

    private static void click(ArchaeologyJournalScreen screen, UiDocumentView document, int index) {
        var row = rows(document).get(index);
        if (row.visibleRect().height() < row.rect().height()) {
            document.setOffset(document.offset() + row.rect().y() - document.bounds().y());
            row = rows(document).get(index);
        }
        var clip = screen.viewport().project(row.visibleRect());
        if (clip.width() <= 0 || clip.height() <= 0) throw new IllegalStateException("Scenario row is outside the viewport");
        double x = clip.x() + clip.width() / 2.0;
        double y = clip.y() + clip.height() / 2.0;
        boolean released = false;
        try {
            if (!ClientHooks.onScreenMouseClickedPre(screen, x, y, 0)) {
                ClientHooks.onScreenMouseClickedPost(screen, x, y, 0, screen.mouseClicked(x, y, 0));
            }
        } finally {
            if (!ClientHooks.onScreenMouseReleasedPre(screen, x, y, 0)) {
                released = screen.mouseReleased(x, y, 0);
                ClientHooks.onScreenMouseReleasedPost(screen, x, y, 0, released);
            }
        }
        if (!released) throw new IllegalStateException("Scenario row did not receive click: " + row.text().getString());
        screen.inspectPointerHit(x, y);
    }

    /** 返回已完成场景的卡片证据与实际网格渲染文案。 */
    public static String cards(Minecraft client, ResourceLocation id, String key) {
        var session = JournalClientConnection.scenario();
        var input = CatalogClientProbe.resolvedInput(session, id);
        if (input == null || !key.equals(input.key())) return "null";
        var result = session.result(id, key);
        if (result == null || result.evaluationStatus() != EvaluationStatus.COMPLETE) return "null";
        var rendered = JournalUiProbe.renderedProbabilities(client);
        var counts = new LinkedHashMap<String, Integer>();
        var items = new LinkedHashMap<String, Map<String, Object>>();
        result.items().forEach((signature, item) -> {
            var name = signature.itemId().toString();
            counts.merge(name, 1, Integer::sum);
            items.computeIfAbsent(name, ignored -> {
                var values = new LinkedHashMap<String, Object>(bounds(item.probability(), false));
                values.put("text", rendered.get("item:" + signature.toStoredKey()));
                return values;
            });
        });
        counts.forEach((name, count) -> items.get(name).put("signatures", count));
        var groups = new LinkedHashMap<String, Map<String, Object>>();
        result.sourceGroups().forEach((source, probability) -> groups.put(source, bounds(probability, false)));
        return JournalSnapshot.json(Map.of("excludedEntries", result.excludedEntries(), "items", items, "groups", groups));
    }

    /** 返回活动调用的测量、子调用和概率归因，等待同步时返回 JSON null。 */
    public static String observation() {
        var session = JournalClientConnection.scenario();
        var ref = session.visibleInvocation();
        if (ref == null) return "null";
        var address = ref.address();
        var snapshot = session.snapshot(address.tableId());
        if (snapshot == null || snapshot.measurement() == null) return "null";
        var measurement = snapshot.measurement();
        var items = new LinkedHashMap<String, Object>();
        measurement.identities().forEach((key, evidence) -> items.put(key.toString(), bounds(evidence, true)));
        var variants = session.presentation(address.tableId()).items().stream().map(item -> new Variant(
                item.id().toString(), item.displayName().getString(), item.signature().toStoredKey(),
                item.signature().data(), bounds(item.probability(), true))).toList();
        var children = new LinkedHashMap<String, Object>();
        measurement.children().forEach((table, child) -> {
            var calls = new ArrayList<Map<String, Object>>();
            child.calls().forEach((call, evidence) -> calls.add(Map.of("path", path(call), "probability", bounds(evidence, true))));
            children.put(table.toString(), Map.of("probability", bounds(child.probability(), true), "calls", calls));
        });
        var causes = new LinkedHashMap<String, Integer>();
        measurement.causes().values().forEach(values -> values.forEach(value ->
                causes.merge(JournalSnapshot.json(cause(value)), 1, Integer::sum)));
        return JournalSnapshot.json(Map.ofEntries(Map.entry("id", address.tableId().toString()),
                Map.entry("mode", address.mode().toString()), Map.entry("path", path(address)),
                Map.entry("generation", ref.generation()), Map.entry("input", snapshot.inputKey()),
                Map.entry("status", measurement.evaluationStatus().toString()), Map.entry("items", items),
                Map.entry("children", children), Map.entry("variants", variants), Map.entry("causes", causes),
                Map.entry("luck", snapshot.choice().params().luck())));
    }

    private static Map<String, Object> bounds(Probability probability, boolean range) {
        var kind = probability.getClass().getSimpleName();
        double lower = probability.lowerBound();
        double upper = probability.upperBound();
        return range ? Map.of("kind", kind, "range", new double[]{lower, upper})
                : Map.of("kind", kind, "lower", lower, "upper", upper);
    }

    private record Variant(String item, String name, String signature, @Nullable String components,
                           Map<String, Object> probability) {}

    private static List<Map<String, String>> path(LootInvocationAddress address) {
        return address.path().stream().map(site -> Map.of("source", site.source().toString(), "target", site.target().toString(),
                "position", site.position(), "kind", site.kind().toString())).toList();
    }

    private static Map<String, String> cause(ObservationCause cause) {
        var values = new LinkedHashMap<String, String>();
        values.put("reason", cause.reason().toString());
        values.put("stage", cause.stage().toString());
        values.put("operation", String.valueOf(cause.operation()));
        return values;
    }

    /** 返回作用域控件、场景结果和说明，场景尚未到达时返回 JSON null。 */
    public static String snapshot(ResourceLocation id) {
        var session = JournalClientConnection.scenario();
        var snapshot = session.snapshot(id);
        if (snapshot == null) return "null";
        var choice = snapshot.choice();
        var measurement = snapshot.measurement();
        var items = new LinkedHashMap<String, Object>();
        var causes = new ArrayList<Map<String, String>>();
        if (measurement != null) {
            session.presentation(id).items().forEach(item -> items.put(item.signature().toStoredKey(), Map.of("id", item.id().toString(),
                    "probability", JournalSnapshot.probability(item.probability()), "displayName", item.displayName().getString())));
            measurement.causes().values().forEach(values -> values.forEach(value -> causes.add(cause(value))));
        }
        var notices = snapshot.modifierNotices().notices().stream().map(notice -> Map.of("id", notice.id().toString(),
                "impact", notice.impact().toString(), "source", notice.source().getString(),
                "worldDependent", notice.worldDependent())).toList();
        var mods = new LinkedHashMap<String, String>();
        var conditions = new LinkedHashMap<String, String>();
        var descriptor = snapshot.descriptor();
        if (descriptor != null && descriptor.options() != null) {
            var controls = descriptor.options().controls();
            controls.mods().forEach((key, value) -> mods.put(key, value.getString()));
            controls.conditions().forEach(option -> conditions.put(option.id(), option.condition().description().getString()));
        }
        var values = new LinkedHashMap<String, Object>();
        values.put("status", snapshot.status().key());
        values.put("environment", choice.environment().toString());
        values.put("luck", choice.params().luck());
        values.put("tool", choice.params().toolId().toString());
        values.put("disabledMods", choice.disabledMods());
        values.put("controllableMods", mods);
        values.put("conditions", choice.conditions());
        values.put("conditionLabels", conditions);
        values.put("notes", snapshot.notes().stream().map(note -> note.getString()).toList());
        values.put("measurementStatus", measurement == null ? null : measurement.evaluationStatus().toString());
        values.put("possibleUnlisted", snapshot.possibleUnlisted());
        values.put("items", items);
        values.put("notices", notices);
        values.put("causes", causes);
        return JournalSnapshot.json(values);
    }
}
