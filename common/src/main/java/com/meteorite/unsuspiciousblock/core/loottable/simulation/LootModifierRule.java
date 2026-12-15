package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 发布经平台解析的修改器领域语义及可定位诊断。 */
public record LootModifierRule(ResourceLocation id, String owner, List<LootItemCondition> conditions, Domain domain,
                               List<Diagnostic> diagnostics, @Nullable PersonalBinding personalBinding) {
    public LootModifierRule {
        Objects.requireNonNull(id);
        Objects.requireNonNull(owner);
        conditions = List.copyOf(conditions);
        Objects.requireNonNull(domain);
        diagnostics = List.copyOf(diagnostics);
    }

    /** 绑定提供方的来源和语义版本，用于区分实机观测口径。 */
    public record PersonalBinding(RuleProvenance provenance, PersonalLootRule rule) {}

    /** 该活跃修改器的个人效果由外部提供方独立声明。 */
    public @Nullable PersonalLootRule personal() {
        return personalBinding == null ? null : personalBinding.rule();
    }

    /** 捕获可供目录、求值与缓存消费的领域语义及外部依赖。 */
    public record Domain(RuleProvenance provenance, TableScope scope, BranchModel branches,
                         @Nullable String codecDigest, List<DynamicStateToken> stateTokens, boolean cacheable) {
        public Domain {
            Objects.requireNonNull(provenance);
            Objects.requireNonNull(scope);
            Objects.requireNonNull(branches);
            if (codecDigest != null && codecDigest.isBlank()) throw new IllegalArgumentException("Empty Codec digest");
            stateTokens = stateTokens.stream().distinct().sorted(Comparator.comparing(DynamicStateToken::namespace)
                    .thenComparing(DynamicStateToken::key).thenComparing(DynamicStateToken::digest)).toList();
        }

        /** 构造完全由捕获语义决定且没有外部动态依赖的规则。 */
        public Domain(RuleProvenance provenance, TableScope scope, BranchModel branches) {
            this(provenance, scope, branches, null, List.of(), true);
        }
    }

    /** 记录规则解析缺口及其保守适用表域。 */
    public record Diagnostic(String stage, String reason, String location, TableScope scope) {
        public Diagnostic {
            Objects.requireNonNull(stage);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(location);
            Objects.requireNonNull(scope);
        }

        /** 供目录诊断展示解析位置与原因。 */
        public String message() {
            return stage + ": " + reason + (location.isEmpty() ? "" : " @" + location);
        }
    }

}
