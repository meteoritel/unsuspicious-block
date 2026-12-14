package com.meteorite.tools.probe.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.TableSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 在客户端主线程读取目录同步和当前场景结果。 */
public final class CatalogClientProbe {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();

    private CatalogClientProbe() {}

    /** 读取已提交的索引和活动调用，可在详情请求前使用。 */
    public static String indexDiagnostics() {
        var minecraft = Minecraft.getInstance();
        var session = JournalClientConnection.scenario();
        var tables = ArchaeologyJournalClientState.catalogTables();
        var ref = session.visibleInvocation();
        var announced = JournalTransferProbe.announcement(minecraft);
        var detailHashes = new LinkedHashMap<String, String>();
        tables.forEach((id, summary) -> detailHashes.put(id.toString(), summary.detailHash()));
        var entries = tables.isEmpty() ? null : session.entries(tables.firstEntry().getKey());
        Long generation = entries == null ? null : entries.previewRef().generation();
        var structure = ArchaeologyJournalClientState.getCatalogStructure();
        var result = new LinkedHashMap<String, Object>();
        result.put("ready", ArchaeologyJournalClientState.isReadingReady());
        result.put("generation", generation == null ? null : generation.toString());
        result.put("hash", announced != null && generation != null && announced.generation() == generation
                ? announced.hash() : null);
        result.put("tableCount", tables.size());
        result.put("rootCount", structure.rootCategories().size());
        result.put("categories", structure.categories().stream().map(category -> category.id().toString()).toList());
        result.put("unlockedTableCount", tables.keySet().stream().filter(ArchaeologyJournalClientState::canReadTableDetail).count());
        result.put("detailHashes", detailHashes);
        result.put("activeTableId", ref == null ? null : ref.address().tableId().toString());
        result.put("singleplayer", minecraft.hasSingleplayerServer());
        result.put("paused", minecraft.isPaused());
        return JSON.toJson(result);
    }

    /** 读取 JEI 快捷查询所用的直属候选、解锁匹配及索引完成分母。 */
    public static String indexItemLookup(ResourceLocation itemId) {
        var tables = new LinkedHashMap<String, Object>();
        for (var table : ArchaeologyJournalClientState.catalogTables().keySet()) {
            var matches = ArchaeologyJournalClientState.directItems(table).stream()
                    .filter(item -> itemId.equals(item.itemId())).toList();
            if (matches.isEmpty()) continue;
            boolean unlocked = ArchaeologyJournalClientState.canReadTableDetail(table);
            var progress = ArchaeologyJournalClientState.projectProgress(table);
            var completion = ArchaeologyJournalClientState.completionSignatures(table);
            tables.put(table.toString(), Map.of("unlocked", unlocked, "matchingSignatures", matches.size(),
                    "unlockedMatchingSignatures", unlocked ? matches.stream()
                            .filter(item -> progress.isItemUnlocked(item.signature())).count() : 0,
                    "completionEligible", completion.size(), "completionDiscovered", unlocked ? completion.stream()
                            .filter(progress::isItemUnlocked).count() : 0));
        }
        return JSON.toJson(Map.of("item", itemId.toString(), "searchable",
                ArchaeologyJournalClientState.hasItemSearchResult(itemId), "tables", tables));
    }

    /** 读取当前表的详情及测量状态，避免为压力表构造完整展示 JSON。 */
    public static String tableDetailState(ResourceLocation id) {
        var session = JournalClientConnection.scenario();
        var detail = session.detailStatus(id);
        var descriptor = session.descriptor(id);
        var snapshot = session.snapshot(id);
        var measurement = snapshot == null ? null : snapshot.measurement();
        var state = new LinkedHashMap<String, Object>();
        state.put("detailStatus", detail.name());
        state.put("hasDetail", detail == ScenarioSession.DetailStatus.READY);
        state.put("described", descriptor != null);
        state.put("branches", descriptor == null ? 0 : descriptor.branches().size());
        state.put("measured", measurement == null ? null : measurement.evaluationStatus().name());
        return JSON.toJson(state);
    }

    /** 返回修改器来源在客户端的模组显示名。 */
    public static String sourceName(String id) {
        return Services.PLATFORM.getModDisplayName(id);
    }

    /** 返回服务端是否已为此表同步可用的调用入口。 */
    public static boolean invocationReady(ResourceLocation id) {
        return JournalClientConnection.scenario().entries(id) != null;
    }

    /** 通过客户端场景会话打开此表的默认调用。 */
    public static void viewInvocation(ResourceLocation id) {
        JournalClientConnection.scenario().viewInvocation(id, null);
    }

    /** 通过客户端会话恢复此表的场景控件。 */
    public static void resetControls(ResourceLocation id) {
        JournalClientConnection.scenario().resetControls(id);
    }

    /** 为钓鱼夹具选择淘泥附魔并发起正常场景请求。 */
    public static String requestMudProbability(ResourceLocation id) {
        var session = JournalClientConnection.scenario();
        var levels = Map.of(ResourceLocation.fromNamespaceAndPath("unsuspiciousblock", "mud_dredging"), 1);
        session.select(id, List.of(), new ScenarioParams(0, ResourceLocation.withDefaultNamespace("fishing_rod"), levels));
        session.request(id, true);
        return simulationState(id);
    }

    /** 返回当前输入的状态和计算结果，等待调用描述时返回 JSON null。 */
    public static String simulationState(ResourceLocation id) {
        return JSON.toJson(simulation(JournalClientConnection.scenario(), id, null));
    }

    /** 返回钓鱼场景的结果范围及指定子表概率。 */
    public static String mudProbability(ResourceLocation id, ResourceLocation child) {
        return JSON.toJson(simulation(JournalClientConnection.scenario(), id, child));
    }

    private static @Nullable Map<String, Object> simulation(ScenarioSession session, ResourceLocation id,
                                                            @Nullable ResourceLocation child) {
        var descriptor = session.descriptor(id);
        var input = resolvedInput(session, id);
        if (descriptor == null || input == null) return null;
        var key = input.key();
        var result = session.result(id, key);
        var calculation = session.calculation(id, key);
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("generation", descriptor.ref().generation());
        state.put("input", key);
        state.put("luck", input.params().luck());
        state.put("status", calculation.status().key());
        state.put("failure", calculation instanceof ScenarioSession.Failed failed ? failed.reason() : null);
        state.put("evaluation", result == null ? null : result.evaluationStatus().toString());
        var detail = session.table(id);
        state.put("name", detail == null ? null : detail.displayName().getString());
        Map<String, Object> items = new LinkedHashMap<>();
        if (result != null) {
            result.identities().forEach((item, probability) -> items.put(item.toString(), child == null
                    ? rangeWithKind(probability) : new double[]{probability.lowerBound(), probability.upperBound()}));
            if (child != null && result.children().containsKey(child)) {
                var probability = result.children().get(child).probability();
                state.put("child", new double[]{probability.lowerBound(), probability.upperBound()});
            }
        }
        state.put("items", items);
        state.put("revision", session.projectionRevision());
        return state;
    }

    /** 返回活动场景的状态、条件和提示，在目标表尚未显示时返回 JSON null。 */
    public static String observationScenario(ResourceLocation id) {
        var session = JournalClientConnection.scenario();
        var ref = session.visibleInvocation();
        if (ref == null || !ref.address().tableId().equals(id)) return "null";
        var snapshot = session.snapshot(id);
        if (snapshot == null) return "null";
        var notes = snapshot.notes();
        return JSON.toJson(Map.of("notes", notes.stream().map(note -> note.getString()).toList(),
                "noteKeys", notes.stream().map(note -> note.getContents() instanceof TranslatableContents translated
                        ? translated.getKey() : note.getString()).toList(), "conditions", snapshot.choice().conditions(),
                "pending", snapshot.assistPending(), "environment", snapshot.choice().environment().toString(),
                "status", snapshot.status().toString(), "input", snapshot.inputKey()));
    }

    /** 返回已同步的索引、按需详情状态与场景展示，索引中没有该表时返回 JSON null。 */
    public static String catalogView(ResourceLocation id) {
        var session = JournalClientConnection.scenario();
        var tables = ArchaeologyJournalClientState.catalogTables();
        var summary = tables.get(id);
        if (summary == null) return "null";
        var references = session.entries(id);
        var detail = session.table(id);
        var descriptor = session.descriptor(id);
        var snapshot = session.snapshot(id);
        var measurement = snapshot == null ? null : snapshot.measurement();
        var presentation = session.presentation(id);
        var reading = presentation == null ? detail : presentation;
        var items = reading == null ? List.of() : reading.items().stream().map(item -> Map.of("id", item.id().toString(),
                "state", viewKind(item.probability()), "lower", item.probability().lowerBound(),
                "removedBy", item.removal() == null ? "" : item.removal().ownerModId(),
                "upper", item.probability().upperBound())).toList();
        var branches = descriptor == null ? List.of() : descriptor.branches().stream().map(branch -> Map.of(
                "kind", branch.kind(), "target", branch.target(), "source", String.valueOf(branch.injectionSource()),
                "conditions", labels(branch.conditions()), "requirements", branch.requirements().stream()
                        .map(CatalogClientProbe::requirement).toList())).toList();
        var children = reading == null ? List.of() : reading.childTableProbabilities().stream().map(child -> {
            var measured = measurement == null ? null : measurement.children().get(child.tableId());
            var calls = measured == null ? List.<String>of() : measured.calls().keySet().stream()
                    .map(address -> address.path().getLast().kind().toString()).sorted().toList();
            return child(child.tableId(), child.conditions(), calls, child.probability());
        }).toList();
        var notices = reading == null ? List.of() : reading.modifierNotices().notices().stream().map(notice -> Map.of(
                "id", notice.id().toString(), "impact", notice.impact().toString(),
                "source", notice.source().getString())).toList();
        var preferred = references.defaultRef();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("notices", notices);
        view.put("ready", ArchaeologyJournalClientState.isReadingReady());
        view.put("generation", references.previewRef().generation());
        view.put("entryIndex", preferred == null ? 0 : references.entryRefs().indexOf(preferred) + 1);
        view.put("described", descriptor != null);
        view.put("preferred", descriptor != null && descriptor.ref().equals(preferred));
        view.put("measured", measurement == null ? null : measurement.evaluationStatus().toString());
        view.put("shared", detail == null ? null : detail.evaluationStatus().toString());
        view.put("detailStatus", session.detailStatus(id).name());
        view.put("hasDetail", detail != null);
        view.put("canReadDetail", ArchaeologyJournalClientState.canReadTableDetail(id));
        view.put("indexItems", summary.items().stream().map(item -> item.itemId().toString()).distinct().sorted().toList());
        view.put("items", items);
        view.put("branches", branches);
        view.put("children", children);
        view.put("fixtures", fixtureCatalog(tables));
        view.put("logs", JournalClientConnection.log().totals().count());
        return JSON.toJson(view);
    }

    private static Map<String, ?> fixtureCatalog(Map<ResourceLocation, TableSummary> tables) {
        Map<String, List<String>> members = new LinkedHashMap<>();
        tables.forEach((id, table) -> {
            if (id.getNamespace().equals("usb_probe")) {
                members.put(id.toString(), table.childTables().stream().map(ResourceLocation::toString).sorted().toList());
            }
        });
        Map<String, String> roots = new LinkedHashMap<>();
        ArchaeologyJournalClientState.getCatalogStructure().rootCategories().forEach((id, category) -> {
            if (id.getNamespace().equals("usb_probe")) roots.put(id.toString(), category.toString());
        });
        return Map.of("members", members, "roots", roots);
    }

    private static Map<String, ?> requirement(LootConditionInfo condition) {
        var type = String.valueOf(condition.conditionType());
        var label = condition.description().getString();
        var chance = condition.metadata().get("declared_chance_min");
        return chance == null ? Map.of("type", type, "label", label)
                : Map.of("type", type, "label", label, "chance", Double.parseDouble(chance));
    }

    private static Map<String, ?> child(ResourceLocation target, List<LootConditionInfo> conditions,
                                        List<String> calls, Probability probability) {
        return Map.of("target", target.toString(), "conditions", labels(conditions), "calls", calls,
                "lower", probability.lowerBound(), "upper", probability.upperBound());
    }

    private static List<String> labels(List<LootConditionInfo> conditions) {
        return conditions.stream().map(condition -> condition.description().getString()).toList();
    }

    private static String viewKind(Probability probability) {
        return switch (probability) {
            case Probability.Unknown unknown -> unknown.reason().toString();
            case Probability.Exact ignored -> "EXACT";
            case Probability.Baseline ignored -> "BASELINE";
            default -> probability.toString();
        };
    }

    private static Map<String, ?> rangeWithKind(Probability probability) {
        return Map.of("lower", probability.lowerBound(), "upper", probability.upperBound(),
                "kind", probability.getClass().getSimpleName());
    }

    static @Nullable SimulationInput resolvedInput(ScenarioSession session, ResourceLocation id) {
        var descriptor = session.descriptor(id);
        var selection = session.selection(id);
        if (descriptor == null || descriptor.options() == null || selection == null) return null;
        return descriptor.options().resolve(selection.conditions(), selection.disabledMods(),
                selection.params(), selection.environment()).orElseThrow();
    }
}
