package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.core.network.payload.ScenarioSelection;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Recommendation;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranchCatalog.Candidate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PlayerStateProbe;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RecommendationSolver;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestSimulationAssistPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncSimulationAssistPayload;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.WeakHashMap;

/**
 * 推荐与读取共用版本校验和每玩家冷却；只在主动请求时执行。
 */
public final class SimulationAssistHandler {
    private static final Map<ServerPlayer, Long> LAST_REQUEST = new WeakHashMap<>();

    private SimulationAssistHandler() {
    }

    public static void handle(ServerPlayer player, RequestSimulationAssistPayload request) {
        var selected = request.selection();
        boolean recommendation = request.target().recommendation();
        var bound = ArchaeologyJournalServerCatalog.simulationContext(player, selected.ref());
        var notes = new ArrayList<Component>();
        boolean found = false;
        Recommendation.Witness witness = null;
        RecommendationSolver.Outcome outcome = null;
        ScenarioSelection response = selected;
        long now = System.nanoTime();
        Long last = LAST_REQUEST.put(player, now);
        if (last != null && now - last < 500_000_000L) notes.add(note("assist_busy"));
        else if (bound == null) notes.add(note("assist_stale"));
        else {
            var catalog = bound.constraints();
            var raw = bound.planningTable();
            var branches = bound.branches();
            if (catalog != null && branches != null) {
                try {
                    var params = new ScenarioParams(selected.luck(), selected.toolId(),
                            selected.toolEnchantments());
                    var previous = catalog.resolve(selected.enabledConditions(), selected.disabledMods(), params, selected.environment());
                    String itemKey = request.target().kind() == SimulationAssistTarget.Kind.ITEM
                            ? ArchaeologyJournalServerCatalog.resolveTarget(bound, request.target().value()) : null;
                    boolean validTarget = switch (request.target().kind()) {
                        case PLAYER_STATE -> request.target().value().isEmpty();
                        case ITEM -> itemKey != null;
                        case BRANCH -> branches.branches().stream().anyMatch(branch -> branch.recommendable()
                                && branch.reference().equals(request.target().value()));
                        case CHILD_TABLE -> raw.childTables().stream()
                                .anyMatch(child -> child.toString().equals(request.target().value())
                                        && ArchaeologyJournalServerCatalog.canReadProbability(player, child));
                    };
                    if (previous.isPresent() && validTarget) {
                        SimulationInput result = null;
                        if (recommendation) {
                            var visibleChildren = raw.childTables().stream()
                                    .filter(id -> ArchaeologyJournalServerCatalog.canReadProbability(player, id))
                                    .collect(Collectors.toSet());
                            var visibleReferences = branches.visibleBranches(visibleChildren).stream()
                                    .map(ScenarioBranch::reference).collect(Collectors.toSet());
                            List<Candidate> candidates = branches.candidates().entrySet().stream()
                                    .filter(entry -> visibleReferences.contains(entry.getKey()))
                                    .filter(entry -> request.target().kind() != SimulationAssistTarget.Kind.BRANCH
                                            || entry.getKey().equals(request.target().value()))
                                    .flatMap(entry -> entry.getValue().stream())
                                    .filter(candidate -> switch (request.target().kind()) {
                                        case ITEM -> candidate.itemSignature().equals(itemKey);
                                        case CHILD_TABLE ->
                                                candidate.kind().equals("table") && candidate.target().equals(request.target().value());
                                        case BRANCH -> true;
                                        case PLAYER_STATE -> false;
                                    }).toList();
                            var solved = RecommendationSolver.solve(candidates, catalog, previous.get(), player.registryAccess());
                            outcome = solved.outcome();
                            if (solved.recommendation() != null) {
                                result = solved.recommendation().input();
                                witness = solved.recommendation().witness();
                            } else {
                                notes.add(note(switch (solved.outcome()) {
                                    case UNSUPPORTED -> "recommend.unsupported";
                                    case BUDGET_EXHAUSTED -> "no_witness";
                                    default -> "recommend.no_candidate";
                                }));
                                for (String reason : solved.reasons())
                                    notes.add(Component.translatable(
                                            "screen.unsuspiciousblock.archaeology_journal.simulation.recommend.reason", reason));
                            }
                        } else {
                            var probe = PlayerStateProbe.probe(player, catalog, previous.get(), bound.plan(previous.get()).host());
                            result = probe.input();
                            if (result != null) {
                                ArchaeologyJournalServerCatalog.bindSyncedPosition(player, selected.ref(), result);
                            }
                            notes.addAll(probe.notes());
                        }
                        if (result != null) {
                            found = true;
                            var p = result.params();
                            response = new ScenarioSelection(selected.ref(), result.enabledConditions(), result.disabledMods(), p.luck(), p.toolId(),
                                    p.toolEnchantments(), result.environment());
                        }
                    } else {
                        Constants.LOG.warn("{}Rejected simulation assist request: table={}, resolved={}, validTarget={}",
                                Constants.LOG_TAG, selected.ref().address().tableId(), previous.isPresent(), validTarget);
                        notes.add(note("assist_invalid"));
                    }
                } catch (RuntimeException exception) {
                    Constants.LOG.warn("{}Simulation assist request failed: table={}", Constants.LOG_TAG, selected.ref().address().tableId(), exception);
                    notes.add(note("assist_invalid"));
                }
            } else {
                Constants.LOG.warn("{}Simulation assist request is missing constraints or a planning table: table={}", Constants.LOG_TAG, selected.ref().address().tableId());
                notes.add(note("assist_invalid"));
            }
        }
        Services.NETWORK.sendToPlayer(player, new SyncSimulationAssistPayload(
                request.requestId(), request.target(), found, response, outcome, witness, List.copyOf(notes)));
    }

    private static Component note(String key) {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.simulation." + key);
    }
}
