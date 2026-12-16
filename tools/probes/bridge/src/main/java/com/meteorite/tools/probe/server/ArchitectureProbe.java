package com.meteorite.tools.probe.server;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootTableCompiler;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableProjector;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionBudget;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootTableReferenceGraph;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 在服务端主线程执行独立战利品引用图与投影操作。 */
public final class ArchitectureProbe {
    private ArchitectureProbe() {}

    /** 已编译引用图的独立投影前置状态，供基准分轮重建投影器。 */
    public record ProjectionSession(ResourceLocation id,
                                    LootTableSourceSnapshot snapshot,
                                    Map<ResourceLocation, CompiledLootTable> compiled,
                                    Set<ResourceLocation> cycles,
                                    CatalogTopology topology,
                                    HolderLookup.Provider registries,
                                    LootSignaturePolicy exclusions,
                                    LootRuleSet rules) {}

    /** 编译从根表可达的表并缓存投影前置状态。 */
    public static ProjectionSession prepareProjection(MinecraftServer server, ResourceLocation id) {
        var registries = server.registryAccess();
        var snapshot = LootTableSourceSnapshot.capture(server);
        var descriptions = LootConditionDescriptions.load(server.getResourceManager());
        var rules = LootCatalogProbe.emptyRuleSet(registries, snapshot, descriptions);
        List<InjectionEdge> injections = List.of();
        var graph = LootTableReferenceGraph.build(snapshot, injections);
        Set<ResourceLocation> roots = Set.of(id);
        var reachable = graph.reachableFrom(roots);
        var cycles = new HashSet<ResourceLocation>();
        graph.nativeCyclesIn(reachable).forEach(cycles::addAll);
        var compiler = new LootTableCompiler(registries, snapshot, descriptions, rules);
        var compiled = compiler.compile(graph.reachableFrom(roots, cycles)).tables();
        var topology = CatalogTopology.build(roots, compiled.keySet(), graph, snapshot, injections);
        var exclusions = LootSignaturePolicy.EMPTY;
        return new ProjectionSession(id, snapshot, compiled, cycles, topology, registries, exclusions, rules);
    }

    /** 使用新的投影器执行一次根表投影。 */
    public static StaticTableProjection project(ProjectionSession session) {
        var projector = new LootTableProjector(session.snapshot(), session.compiled(), session.cycles(), Map.of(),
                session.topology(), session.registries(), null, session.exclusions(), session.rules(),
                LootCatalogProbe.projectionRules());
        return projector.project(session.id(), new ProjectionBudget(ProjectionBudget.DEFAULT).startTable());
    }

    /** 读取已加载地点的结构成员事实，供真实区块夹具验证。 */
    public static Boolean lootLocationTest(ServerLevel level, Vec3 position, LocationCheck check) {
        return LoadedLootLocation.test(level, position, check);
    }
}
