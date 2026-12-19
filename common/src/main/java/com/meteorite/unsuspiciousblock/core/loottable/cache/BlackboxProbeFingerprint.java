package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootTableReferenceGraph;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.Dependencies;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.MeasurementInputs;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** 同一调用和场景下，黑箱证据随生效表内容变化重建。 */
public record BlackboxProbeFingerprint(ResourceLocation table, LootCacheDigest digest) {
    static final int FORMAT_VERSION = 12;

    /** 每代按入口复用单表摘要，原生引用和可解析的注入沿求值图展开。 */
    public static LootCacheDigest tableDigest(ResourceLocation table, LootTableReferenceGraph graph,
                                              LootTableSourceSnapshot sources) {
        return LootCacheDigest.of(out -> {
            for (var id : graph.programDependencies(table).stream().sorted().toList()) {
                out.text(id.toString());
                out.digest(sources.canonicalTable(id).digest());
            }
        });
    }

    /** 终表取决于完整有序链。平台在不透明规则的语义版本中绑定模组版本。 */
    public static Inputs capture(SimulationRequest request, LootCacheDigest tables) {
        var input = request.input();
        var site = Objects.requireNonNull(request.probe()).key();
        var base = LootCacheDigest.of(out -> {
            out.digest(tables);
            MeasurementInputs.writeAddress(out, request.ref().address());
            out.text(input.scenarioKey());
            out.text(site.dimension().location().toString());
            out.integer(site.blacklist().size());
            site.blacklist().forEach(out::text);
            writeModifiers(out, request.plan().modifiers());

            var levels = new TreeMap<String, Integer>();
            request.enchantments().levels().forEach((enchantment, level) ->
                    levels.put(enchantment.getRegisteredName(), level));
            out.integer(levels.size());
            levels.forEach((id, level) -> {
                out.text(id);
                out.integer(level);
            });
        });
        return new Inputs(request.tableId(), base, input.params(), site.biomes());
    }

    private static void writeModifiers(LootCacheDigest.Writer out, List<LootModifierRule> modifiers) {
        out.integer(modifiers.size());
        for (var rule : modifiers) {
            var domain = rule.domain();
            var provenance = domain.provenance();
            out.text(rule.id().toString());
            out.text(rule.owner());
            out.text(provenance.tier().name());
            out.text(provenance.sourceId());
            out.text(provenance.semanticVersion());
            out.text(Objects.requireNonNullElse(domain.codecDigest(), ""));
            out.integer(domain.stateTokens().size());
            for (var token : domain.stateTokens()) {
                out.text(token.namespace());
                out.text(token.key());
                out.text(token.digest());
            }
        }
    }

    /** 查盘与写盘使用同一投影，覆盖编译求值和隔离调用读取的场景参数。 */
    public record Inputs(ResourceLocation table, LootCacheDigest base, ScenarioParams params,
                         List<ResourceLocation> biomes) {
        BlackboxProbeFingerprint fingerprint(Dependencies reads) {
            var digest = LootCacheDigest.of(out -> {
                out.digest(base);
                out.integer(reads.mask());
                if (reads.tool()) {
                    out.text(params.toolId().toString());
                    out.integer(params.toolEnchantments().size());
                    new TreeMap<>(params.toolEnchantments()).forEach((id, level) -> {
                        out.text(id.toString());
                        out.integer(level);
                    });
                }
                if (reads.luck()) {
                    out.integer(Float.floatToIntBits(params.luck()));
                }
                if (reads.biome()) {
                    biomes.forEach(id -> out.text(id.toString()));
                }
            });
            return new BlackboxProbeFingerprint(table, digest);
        }
    }
}
