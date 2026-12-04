package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootTableReferenceGraph;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.enchantment.Enchantment;

import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.updateDigest;

/** 为当代目录签发可跨重启复用的表内容身份，并隔离无法完整指纹化的表。 */
public final class LootMeasurementIdentity {
    private static final String SIMULATION_CACHE_VERSION = "loot-analysis-v61";

    private final LootTableSourceSnapshot sources;
    private final LootTableReferenceGraph graph;
    private final LootRuleSet rules;
    private final HolderLookup.Provider registries;
    private final String resourceScope;
    private final LootMeasurementDependencies dependencies;
    private final byte[] shared;
    private final Map<ResourceLocation, CompiledLootTable> compiledTables;
    private final Map<ResourceLocation, NodeDigest> nodes = new HashMap<>();

    /** 捕获此轮目录签发所需的生效依赖，供表之间复用摘要。 */
    public LootMeasurementIdentity(MinecraftServer server, LootTableSourceSnapshot sources,
                                   LootTableReferenceGraph graph, LootRuleSet rules, String resourceScope,
                                   List<String> signatureExclusions, Set<ResourceLocation> itemIdentities,
                                   Map<ResourceLocation, CompiledLootTable> compiledTables) {
        this.sources = sources;
        this.graph = graph;
        this.rules = rules;
        this.registries = server.registryAccess();
        this.resourceScope = resourceScope;
        this.dependencies = new LootMeasurementDependencies(server.overworld());
        this.compiledTables = compiledTables;
        MessageDigest digest = LootTableSourceSnapshot.newDigest();
        updateDigest(digest, SIMULATION_CACHE_VERSION);
        updateDigest(digest, sources.environmentFingerprint());
        signatureExclusions.stream().sorted().forEach(id -> updateDigest(digest, id));
        itemIdentities.stream().sorted().forEach(id -> updateDigest(digest, "item_identity:" + id));
        updateLootFunctionRegistryDigest(digest, registries);
        shared = digest.digest();
    }

    /** 绑定一张已签发的表及其基准，未解析依赖由当前资源代次隔离。 */
    public LootProbabilityData.Table bind(TableDefinition table, CatalogTopology.View topology,
                                          SimulationConstraintCatalog constraint, List<InjectionEdge> injections) {
        ResourceLocation id = table.id();
        MessageDigest digest = LootTableSourceSnapshot.newDigest();
        digest.update(shared);
        var preset = sources.contextPrior(id);
        if (preset != null) updateDigest(digest, preset.toString());

        Set<String> unresolved = new LinkedHashSet<>();
        Set<String> conditionDigests = new TreeSet<>();
        var ruleFingerprints = rules.fingerprint(id, condition -> {
            if (rules.configurationChance(condition) == null) {
                conditionDigests.add(dependencies.conditionFingerprint(condition, unresolved));
            }
        });
        conditionDigests.forEach(hash -> updateDigest(digest, hash));
        ruleFingerprints.forEach(rule -> updateDigest(digest, rule));
        var baseline = constraint.baselineInput();
        topology.children().stream().sorted().forEach(child -> updateDigest(digest, "child:" + child));
        topology.folded().stream().sorted().forEach(child -> updateDigest(digest, "folded:" + child));
        table.sourceGroups().keySet().stream().sorted().forEach(group -> updateDigest(digest, "group:" + group));
        updateObservedItems(digest, table);
        updateEnchantmentDigest(digest, registries, SimulationConstraintCatalog.referencedEnchantments(null, injections));

        for (ResourceLocation node : graph.programDependencies(id).stream().sorted().toList()) {
            NodeDigest dependency = nodes.computeIfAbsent(node, this::nodeDigest);
            digest.update(dependency.hash());
            unresolved.addAll(dependency.unresolved());
        }
        if (!unresolved.isEmpty()) {
            updateDigest(digest, resourceScope);
            Constants.LOG.debug(Constants.LOG_TAG + "Loot probability cache scoped to current resources: table={} dependencies={}",
                    id, unresolved);
        }
        return new LootProbabilityData.Table(id, HexFormat.of().formatHex(digest.digest()), baseline.key(), unresolved.isEmpty());
    }

    private NodeDigest nodeDigest(ResourceLocation id) {
        MessageDigest digest = LootTableSourceSnapshot.newDigest();
        updateDigest(digest, id.toString());
        var compiled = compiledTables.get(id);
        Set<String> unresolved = new LinkedHashSet<>();
        if (compiled == null || sources.hasPartialEncoding(id)) unresolved.add("table:" + id);
        sources.updateSourceDigest(id, digest);
        dependencies.addTable(digest, sources.effectiveJson(id), unresolved);
        rules.configurationFingerprint(sources.table(id)).forEach(value -> updateDigest(digest, value));
        for (var edge : graph.directEdges(id)) {
            if (edge.kind() != LootCallSite.Kind.NATIVE_RAW) continue;
            updateDigest(digest, edge.kind().name());
            updateDigest(digest, edge.target().toString());
            updateDigest(digest, edge.position());
        }
        if (compiled != null) {
            compiled.referencedTools().keySet().stream().sorted()
                    .forEach(tool -> updateDigest(digest, tool.toString()));
            for (var event : compiled.events()) {
                if (event instanceof CompiledLootTable.TagPath path) {
                    sources.updateItemTagDigest(path.tag(), digest);
                }
            }
        }
        updateEnchantmentDigest(digest, registries, SimulationConstraintCatalog.referencedEnchantments(compiled, List.of()));
        return new NodeDigest(digest.digest(), List.copyOf(unresolved));
    }

    private record NodeDigest(byte[] hash, List<String> unresolved) {
    }

    private static void updateLootFunctionRegistryDigest(MessageDigest digest, HolderLookup.Provider registries) {
        var enchantments = registries.lookupOrThrow(Registries.ENCHANTMENT);
        enchantments.listElements().sorted(Comparator.comparing(holder -> holder.key().location())).forEach(holder -> {
            var enchantment = holder.value();
            var definition = enchantment.definition();
            updateDigest(digest, holder.key().location() + "|" + enchantment.getMinLevel()
                    + "|" + enchantment.getMaxLevel() + "|" + definition.minCost() + "|" + definition.maxCost());
            definition.supportedItems().stream().map(item -> BuiltInRegistries.ITEM.getKey(item.value()))
                    .sorted().forEach(id -> updateDigest(digest, id.toString()));
            enchantment.exclusiveSet().stream().flatMap(value -> value.unwrapKey().stream())
                    .map(ResourceKey::location).sorted()
                    .forEach(id -> updateDigest(digest, id.toString()));
        });
        for (var registry : List.of(enchantments, registries.lookupOrThrow(Registries.STRUCTURE))) {
            registry.listTags().sorted(Comparator.comparing(tag -> tag.key().location())).forEach(tag -> {
                updateDigest(digest, tag.key().location().toString());
                tag.stream().flatMap(holder -> holder.unwrapKey().stream()).map(ResourceKey::location).sorted()
                        .forEach(id -> updateDigest(digest, id.toString()));
            });
        }
    }

    /** 附魔等级上限影响模拟工具和等级控件，纳入每表哈希。 */
    private static void updateEnchantmentDigest(MessageDigest digest, HolderLookup.Provider registries,
                                                Set<ResourceLocation> enchantments) {
        if (enchantments.isEmpty()) {
            updateDigest(digest, "no_enchantment");
            return;
        }
        List<ResourceLocation> sorted = enchantments.stream()
                .sorted(Comparator.comparing(ResourceLocation::toString))
                .toList();
        HolderLookup.RegistryLookup<Enchantment> lookup = registries.lookupOrThrow(Registries.ENCHANTMENT);
        for (ResourceLocation enchantmentId : sorted) {
            updateDigest(digest, enchantmentId.toString());
            var holder = lookup.get(ResourceKey.create(Registries.ENCHANTMENT, enchantmentId));
            if (holder.isEmpty()) {
                updateDigest(digest, "missing_definition");
                continue;
            }
            updateDigest(digest,
                    Integer.toString(holder.get().value().definition().maxLevel()));
        }
    }

    // 测量按当前表的签名归属产物，与候选条目的展示来源和顺序无关。
    private static void updateObservedItems(MessageDigest digest, TableDefinition table) {
        table.items().stream().map(ItemDefinition::signature).map(LootResultSignature::toStoredKey)
                .distinct().sorted().forEach(key -> updateDigest(digest, "item:" + key));
    }

}
