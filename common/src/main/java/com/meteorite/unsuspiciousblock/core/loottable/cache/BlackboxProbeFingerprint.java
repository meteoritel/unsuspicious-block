package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.Dependencies;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.MeasurementInputs;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Supplier;

/** 同一调用和场景下，黑箱证据随生效表内容变化重建。 */
public record BlackboxProbeFingerprint(ResourceLocation table, LootCacheDigest digest) {
    static final int FORMAT_VERSION = 13;

    /** 按本次实际求解的入口和透传子调用冻结输入，不依赖基础测量是否命中。 */
    public static @Nullable Inputs capture(ServerLevel level, SimulationRequest request, List<SimulationRequest> children,
                                           Supplier<@Nullable LootCacheDigest> nativeChain) {
        var target = Objects.requireNonNull(request.probe());
        if (target.livePosition()) return null;
        var root = MeasurementInputs.replay(level, request);
        if (root == null) return null;
        var calls = new ArrayList<LootCacheDigest>(children.size());
        for (var child : children) {
            var digest = MeasurementInputs.replay(level, child);
            if (digest == null) return null;
            calls.add(digest);
        }
        var site = target.key();
        var base = LootCacheDigest.of(out -> {
            out.digest(root);
            out.text(site.dimension().location().toString());
            out.integer(site.modifiers().size());
            site.modifiers().forEach(id -> out.text(id.toString()));
            out.integer(calls.size());
            calls.forEach(out::digest);
        });
        return new Inputs(request.tableId(), base, request.input().params(), site.biomes(), nativeChain);
    }

    /** 查盘与写盘使用同一投影，覆盖编译求值和隔离调用读取的场景参数。 */
    public record Inputs(ResourceLocation table, LootCacheDigest base, ScenarioParams params,
                         List<ResourceLocation> biomes, Supplier<@Nullable LootCacheDigest> nativeChain) {
        @Nullable BlackboxProbeFingerprint fingerprint(Dependencies reads) {
            var chain = reads.nativeFull() ? nativeChain.get() : null;
            if (reads.nativeFull() && chain == null) return null;
            var digest = LootCacheDigest.of(out -> {
                out.digest(base);
                out.integer(reads.mask());
                if (chain != null) out.digest(chain);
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
