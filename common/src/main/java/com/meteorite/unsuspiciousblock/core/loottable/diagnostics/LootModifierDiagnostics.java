package com.meteorite.unsuspiciousblock.core.loottable.diagnostics;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 为管理员命令提供平台无关的 GLM 诊断结果。 */
public final class LootModifierDiagnostics {
    private LootModifierDiagnostics() {}

    /** 同一活跃槽位的候选绑定。状态仅含公开来源和固定原因码。 */
    public record Binding(String kind, String source, String decision) {}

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
