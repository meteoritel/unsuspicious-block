package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 目录的网络传输形态——承载表级静态结构、物品/子表展示概率、可勾选条件约束与条件分支清单。
 */
public record CatalogTableDto(
        ResourceLocation id,
        String hash,
        Component displayName,
        String type,
        EvaluationStatus evaluationStatus,
        List<ResourceLocation> childTables,
        List<ItemEntry> items,
        List<ChildTableEntry> childProbabilities,
        @Nullable SimulationOptions options,
        List<ScenarioBranch> branches) {

    public CatalogTableDto {
        childTables = List.copyOf(childTables);
        items = List.copyOf(items);
        childProbabilities = List.copyOf(childProbabilities);
        branches = List.copyOf(branches);
    }

    /** 物品的目录证据与规则。 */
    public record ItemEntry(ResourceLocation id, Component displayName, @Nullable Component tooltipHint,
                            Probability probability, LootResultSignature signature,
                            List<LootAcquisitionPath> acquisitionPaths, Set<LootOriginKind> origins,
                            List<PathHint> adjustmentHints) {
        public ItemEntry {
            acquisitionPaths = List.copyOf(acquisitionPaths);
            origins = Set.copyOf(origins);
            adjustmentHints = List.copyOf(adjustmentHints);
        }
    }

    /** 直接子表的入口概率与条件。 */
    public record ChildTableEntry(ResourceLocation tableId, Probability probability,
                                  List<LootConditionInfo> conditions, List<PathHint> adjustmentHints) {
        public ChildTableEntry {
            conditions = List.copyOf(conditions);
            adjustmentHints = List.copyOf(adjustmentHints);
        }
    }

    /** 将内部表定义装配为网络 DTO。 */
    public static CatalogTableDto assemble(TableDefinition table, String hash,
                                           @Nullable SimulationConstraintCatalog constraints,
                                           @Nullable ExpandedTable expansion,
                                           Map<String, String> sourceNames, long generation) {
        List<ItemEntry> items = new ArrayList<>(table.items().size());
        for (ItemDefinition item : table.items()) {
            items.add(new ItemEntry(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                    item.signature(), item.acquisitionPaths(), item.origins(), item.adjustmentHints()));
        }

        List<ChildTableEntry> children = new ArrayList<>(table.childTableProbabilities().size());
        for (ChildTableProbability child : table.childTableProbabilities()) {
            children.add(new ChildTableEntry(child.tableId(), child.probability(),
                    child.conditions(), child.adjustmentHints()));
        }

        return new CatalogTableDto(table.id(), hash, table.displayName(), table.type(),
                table.evaluationStatus(), table.childTables(), items, children,
                constraints == null ? null : SimulationOptions.from(generation, constraints),
                constraints == null ? List.of() : ScenarioBranchCatalog.build(table, expansion, sourceNames));
    }

    /** 还原为内部表定义。 */
    public TableDefinition toTableDefinition() {
        List<ItemDefinition> items = new ArrayList<>(this.items.size());
        for (ItemEntry item : this.items) {
            items.add(new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                    item.signature(), item.acquisitionPaths(), item.origins(), item.adjustmentHints()));
        }

        List<ChildTableProbability> children = new ArrayList<>(this.childProbabilities.size());
        for (ChildTableEntry child : this.childProbabilities) {
            children.add(new ChildTableProbability(child.tableId(), child.probability(),
                    child.conditions(), child.adjustmentHints()));
        }

        return new TableDefinition(this.id, this.displayName, this.type(), items,
                this.evaluationStatus, this.childTables, children);
    }

}
