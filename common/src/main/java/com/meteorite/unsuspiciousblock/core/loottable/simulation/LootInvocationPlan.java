package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 场景约束解析后，供主线程捕获程序及其实际调用上下文。 */
public record LootInvocationPlan(LootInvocationAddress address, SimulationInput input, SimulationScenario scenario,
                                 LootHost host, ScenarioWorldConstraints.Selection worldSelection,
                                 @Nullable ResourceLocation queryId, List<LootModifierRule> modifiers,
                                 Scope scope) {
    public LootInvocationPlan {
        host = host.bindScenario(scenario.profile());
        modifiers = List.copyOf(modifiers);
    }

    /** 查询 ID 的写入位置，平台初始值允许已知缺省。 */
    public enum QuerySource { INITIAL, FULL_EXIT, UNBOUND }

    /** 平台新建上下文时由已捕获操作给出的参数复制方式。 */
    public enum FreshContext { COPY_FISHING_INPUTS, UNBOUND }

    /**
     * 当前上下文和随机流的来源。新上下文后继承的原生调用共用同一根位点。
     * 根表随机流由入口和生效表决定。
     */
    public record Scope(QuerySource querySource, @Nullable LootCallSite randomRoot,
                        @Nullable FreshContext freshContext) {}

    /** 当前调用表体实际继承的宿主与上下文。 */
    public record Context(LootHost host, @Nullable ResourceLocation queryId, Scope scope) {}

    /** 绑定入口与有序路径上平台主动创建的上下文。 */
    public static Context bind(LootInvocationAddress address, LootHost root, LootRuleSet rules,
                               @Nullable ResourceLocation initialQuery) {
        LootHost host = root;
        QuerySource source = address.kind() == LootInvocationAddress.Kind.ENTRY
                ? QuerySource.INITIAL : QuerySource.UNBOUND;
        ResourceLocation query = source == QuerySource.INITIAL ? initialQuery : null;
        LootCallSite randomRoot = null;
        FreshContext fresh = null;
        for (LootCallSite call : address.path()) {
            switch (call.kind()) {
                case NATIVE_RAW -> {}
                case MODIFIER_RAW, MODIFIER_SPLIT_RAW -> {
                    query = call.source();
                    source = QuerySource.FULL_EXIT;
                }
                case MODIFIER_FRESH_RAW -> {
                    fresh = rules.freshContext(call);
                    host = freshHost(host, fresh);
                    query = initialQuery;
                    source = QuerySource.INITIAL;
                    randomRoot = call;
                }
            }
        }
        return new Context(host, query, new Scope(source, randomRoot, fresh));
    }

    static LootHost freshHost(LootHost parent, FreshContext fresh) {
        return switch (fresh) {
            case COPY_FISHING_INPUTS -> parent.freshFishing();
            case UNBOUND -> LootHost.preview(parent.parameters());
        };
    }
}
