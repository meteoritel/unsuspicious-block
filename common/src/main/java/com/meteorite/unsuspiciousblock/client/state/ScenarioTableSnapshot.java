package com.meteorite.unsuspiciousblock.client.state;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.TableDetailData;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Mode;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.CalculationState;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;
import com.meteorite.unsuspiciousblock.core.network.payload.ScenarioSelection;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * 单表阅读所需的完整值快照；目标展示和交互状态都有所属表的变化身份。
 */
public record ScenarioTableSnapshot(TableDetailData detail, Descriptor descriptor,
                                    SimulationPreferenceStore.Selection choice,
                                    @Nullable ScenarioMeasurementDelta measurement, String inputKey, CalculationState calculation,
                                    List<Component> notes, boolean assistPending,
                                    @Nullable ScenarioSelection recommendation, Map<String, Target> targets,
                                    long revision) {
    private static final ModifierNotice.Summary NO_MODIFIERS = new ModifierNotice.Summary(List.of(), 0);

    public ScenarioTableSnapshot {
        notes = List.copyOf(notes);
        targets = Map.copyOf(targets);
    }

    /** 目标名称与提示仍读取同一份静态表。 */
    public TableDefinition structure() {
        return detail.definition();
    }

    /** 原生调用只受原生路径的覆盖缺口影响。 */
    public ProjectionCoverage projectionCoverage() {
        return fullScope() ? structure().projectionCoverage() : detail.nativeCoverage();
    }

    /** 原生调用跳过宿主修改器，因此只在完整调用中展示对应通知。 */
    public ModifierNotice.Summary modifierNotices() {
        return fullScope() ? structure().modifierNotices() : NO_MODIFIERS;
    }

    /** 当前读数可以补充静态投影所声明的开放产物。 */
    public boolean possibleUnlisted() {
        return measurement == null ? fullScope() && structure().possibleUnlisted() : measurement.possibleUnlisted();
    }

    private boolean fullScope() {
        return descriptor.ref().address().mode() == Mode.FULL;
    }

    /** 供按钮、图标和提示读取的显示状态。 */
    public Status status() { return calculation.status(); }

    /**
     * 未发现目标的快照不携带已揭示名称。
     */
    public record Target(boolean visible, Component name) {
    }

    /**
     * 读取目标展示；缺少展示资料时按未发现处理。
     */
    public Target target(String kind, String value) {
        return targets.getOrDefault(kind + "#" + value, new Target(false, Component.empty()));
    }
}
