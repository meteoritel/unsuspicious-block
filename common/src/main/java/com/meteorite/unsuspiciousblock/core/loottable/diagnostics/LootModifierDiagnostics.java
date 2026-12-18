package com.meteorite.unsuspiciousblock.core.loottable.diagnostics;

import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Edge;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 为管理员命令提供平台无关的 GLM 诊断结果。 */
public final class LootModifierDiagnostics {
    private LootModifierDiagnostics() {}

    static JsonArray discoveries(List<Edge> edges) {
        var calls = new JsonArray();
        for (var edge : edges) {
            var entry = new JsonObject();
            entry.addProperty("host", edge.slot().host().toString());
            entry.addProperty("query", edge.slot().query().toString());
            entry.addProperty("modifier", edge.slot().modifier().toString());
            entry.addProperty("child", edge.key().tableId().toString());
            entry.addProperty("mode", edge.key().callMode().name());
            entry.addProperty("context", edge.key().context().name());
            entry.addProperty("origin", edge.origin().name());
            entry.addProperty("effect", edge.effect().name());
            if (edge.cycle()) entry.addProperty("disabled", "dynamic_cycle");
            calls.add(entry);
        }
        return calls;
    }

    /** 单个候选的实际裁决。非 SPI 来源可省略层级、语义版本与原因。 */
    public record Binding(String kind, String source, String decision, @Nullable String layer,
                          @Nullable String semanticVersion, @Nullable String reason) {
        public Binding(String kind, String source, String decision) {
            this(kind, source, decision, null, null, null);
        }
    }

    /** 单个有序 GLM 槽位的只读事实。 */
    public record Slot(int index, ResourceLocation modifierId, @Nullable ResourceLocation codecTypeId,
                       @Nullable RuleProvenance provenance, TableScope phaseZeroScope,
                       List<String> outerConditions, double outerChanceUpperBound, @Nullable String codecDigest,
                       boolean cacheable, boolean resolved, @Nullable String canonicalCodecJson,
                       List<String> diagnostics, List<Binding> bindings) {
        public Slot {
            outerConditions = List.copyOf(outerConditions);
            diagnostics = List.copyOf(diagnostics);
            bindings = List.copyOf(bindings);
        }
    }

    /** 已按需编码的草案来源，不包含平台修改器实例。 */
    public record DraftSource(ResourceLocation modifierId, ResourceLocation codecTypeId,
                              String canonicalCodecJson, boolean typeTemplate,
                              List<LootModifierRuntimeProfiler.ProfileSummary> profiles) {
        public DraftSource { profiles = List.copyOf(profiles); }
    }
}
