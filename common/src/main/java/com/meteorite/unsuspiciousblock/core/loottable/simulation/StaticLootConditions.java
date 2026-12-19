package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import com.meteorite.unsuspiciousblock.core.loottable.rules.ConfigBinding;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken.Usage;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.CompositeLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.ConditionReference;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** 同代按条件实例归约，表域和试探许可仅依赖静态契约，现场门控留给程序编译器。 */
public final class StaticLootConditions {
    private static final TableScope ALL = TableScope.Unrestricted.INSTANCE;
    private static final TableScope EMPTY = new TableScope.ExactTables(Set.of());
    private final Adapter adapter;
    private final Map<LootItemCondition, Reduction> reductions = new IdentityHashMap<>();
    private final Map<LootItemCondition, ConditionAdmission> admissions = new IdentityHashMap<>();

    /** 平台提供只读叶子解释，注册顺序与组合节点的安全边界由公共层确定。 */
    public interface Adapter {
        /** 平台专属条件，未识别时继续询问提供方。 */
        @Nullable Resolved platform(ResourceLocation type, LootItemCondition condition);

        /** 保留静态语义未命中时的候选轨迹。 */
        default @Nullable Resolved provider(ResourceLocation type, LootItemCondition condition) {
            return null;
        }

        /** 将声明与平台配置读取绑定到同一代。 */
        Resolved declaration(ResourceLocation type, LootItemCondition condition, List<Binding> bindings);

        /** 仅对缺少静态语义的叶子询问试探契约。 */
        default ConditionAdmission sampling(LootItemCondition condition) {
            return ConditionAdmission.Blocked.UNDECLARED;
        }

        /** 已发布的表内条件由平台监听，未激活槽位的依赖由槽位自行登记。 */
        default void observe(Resolved leaf) {}
    }

    public StaticLootConditions(Adapter adapter) {
        this.adapter = adapter;
    }

    /** 固定捕获器使用平台解释与当前代声明。 */
    public static StaticLootConditions fixed(DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions,
                                             Function<LootItemCondition, LootConditionSemanticResult> platform) {
        return fixed(ops, descriptions, platform, Usage.SEMANTIC);
    }

    static StaticLootConditions fixed(DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions,
                                      Function<LootItemCondition, LootConditionSemanticResult> platform, Usage usage) {
        return new StaticLootConditions(new Adapter() {
            @Override
            public @Nullable Resolved platform(ResourceLocation type, LootItemCondition condition) {
                var semantic = platform.apply(condition);
                return semantic == null ? null : new Resolved(semantic, List.of(), null, null, List.of(), usage);
            }

            @Override
            public Resolved declaration(ResourceLocation type, LootItemCondition condition, List<Binding> bindings) {
                return new Resolved(descriptions.resolve(condition, ops), List.of(), null, null, bindings);
            }
        });
    }

    /** 静态三值仅用于裁去已证不可能的路径。 */
    public enum Truth { TRUE, FALSE, UNKNOWN }

    /** 每个节点的表域、上界和叶子轨迹共享同一遍历结果。 */
    public record Reduction(TableScope activeScope, TableScope potentialScope, double chanceUpperBound,
                            List<Resolved> dependencies, Function<ResourceLocation, Truth> truth,
                            @Nullable Resolved leaf) {
        public Reduction {
            dependencies = List.copyOf(dependencies);
        }
    }

    /** 冻结单个节点，子树按对象身份共享，避免重复访问第三方提供方。 */
    public synchronized Reduction reduce(LootItemCondition condition) {
        var existing = reductions.get(condition);
        if (existing != null) {
            return existing;
        }
        var reduction = switch (condition) {
            case AllOfCondition all -> all(all.terms);
            case AnyOfCondition any -> combine(any.terms, false);
            case InvertedLootItemCondition inverted -> {
                var child = reduce(inverted.term());
                // 表域只表达正向集合，否定项必须保留潜在范围与原有动态依赖。
                yield new Reduction(ALL, ALL, 1, child.dependencies(), table -> switch (child.truth().apply(table)) {
                    case TRUE -> Truth.FALSE;
                    case FALSE -> Truth.TRUE;
                    case UNKNOWN -> Truth.UNKNOWN;
                }, null);
            }
            case LootItemRandomChanceCondition(var provider) when provider instanceof ConstantValue(float chance) -> {
                double bound = TriggerSpec.ExactChance.fromFloat(chance).probability();
                var scope = bound == 0 ? EMPTY : ALL;
                yield new Reduction(scope, scope, bound, List.of(), table -> chanceTruth(bound), null);
            }
            default -> leaf(condition);
        };
        reductions.put(condition, reduction);
        return reduction;
    }

    /** 修改器外层与分支谓词数组按合取解释。 */
    public Reduction all(List<LootItemCondition> terms) {
        return combine(terms, true);
    }

    private Reduction combine(List<LootItemCondition> terms, boolean conjunction) {
        var children = new ArrayList<Reduction>();
        var dependencies = new ArrayList<Resolved>();
        TableScope active = conjunction ? ALL : EMPTY;
        TableScope possible = active;
        double upper = conjunction ? 1 : 0;
        for (var term : terms) {
            var child = reduce(term);
            children.add(child);
            dependencies.addAll(child.dependencies());
            if (conjunction) {
                active = active.intersect(child.activeScope());
                possible = possible.intersect(child.potentialScope());
                upper = Math.min(upper, child.chanceUpperBound());
            } else {
                active = active.union(child.activeScope());
                possible = possible.union(child.potentialScope());
                upper = Math.min(1, upper + child.chanceUpperBound());
            }
        }
        return new Reduction(active, possible, upper, dependencies, table -> {
            Truth result = conjunction ? Truth.TRUE : Truth.FALSE;
            Truth terminal = conjunction ? Truth.FALSE : Truth.TRUE;
            for (var child : children) {
                var truth = child.truth().apply(table);
                if (truth == terminal) {
                    return terminal;
                }
                if (truth == Truth.UNKNOWN) {
                    result = Truth.UNKNOWN;
                }
            }
            return result;
        }, null);
    }

    private Reduction leaf(LootItemCondition condition) {
        ResourceLocation type;
        try {
            type = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            return unknown(new Resolved(null, List.of("Condition type lookup failed: " + failure), null, null));
        }
        if (type == null) {
            return unknown(new Resolved(null, List.of("Unregistered condition type"), null, null));
        }
        if (LootConditionHandlers.nativeModel(type) || composite(condition)) {
            return new Reduction(ALL, ALL, 1, List.of(), table -> Truth.UNKNOWN, null);
        }
        var resolved = bind(type, condition);
        var semantic = resolved.result();
        if (semantic == null) {
            return unknown(resolved);
        }
        double upper = semantic.trigger() == null ? 1 : semantic.trigger().maximum();
        var active = upper == 0 ? EMPTY : semantic.queryScope();
        var possible = resolved.currentState() == null ? semantic.queryScope() : ALL;
        if (upper == 0 && resolved.currentState() == null && semantic.cacheable()) {
            possible = EMPTY;
        }
        return new Reduction(active, possible, upper, List.of(resolved), table -> {
            if (!active.includes(table)) {
                return Truth.FALSE;
            }
            if (!semantic.scope().equals(semantic.queryScope())) {
                return Truth.UNKNOWN;
            }
            return switch (semantic.residual()) {
                case PURE_SCOPE -> Truth.TRUE;
                case CHANCE -> chanceTruth(upper);
                case TOOL, UNKNOWN -> Truth.UNKNOWN;
            };
        }, resolved);
    }

    private static Truth chanceTruth(double chance) {
        if (chance == 0) {
            return Truth.FALSE;
        }
        return chance == 1 ? Truth.TRUE : Truth.UNKNOWN;
    }

    private static Reduction unknown(Resolved leaf) {
        return new Reduction(ALL, ALL, 1, List.of(leaf), table -> Truth.UNKNOWN, leaf);
    }

    /** 仅允许叠加层绑定没有稳定解释的外层叶子。 */
    public boolean canBindOuter(ResourceLocation type, LootItemCondition condition) {
        if (LootConditionHandlers.get(type) != null) {
            return false;
        }
        var leaf = reduce(condition).leaf();
        return leaf != null && (leaf.result() == null || !leaf.result().cacheable());
    }

    private Resolved bind(ResourceLocation type, LootItemCondition condition) {
        var platform = adapter.platform(type, condition);
        if (platform != null) {
            return platform;
        }
        var provider = adapter.provider(type, condition);
        if (provider != null && provider.result() != null) {
            return provider;
        }
        return adapter.declaration(type, condition, provider == null ? List.of() : provider.bindings());
    }

    /** 读取已发布叶子的残差，并登记运行期需要监听的依赖。 */
    public @Nullable LootConditionSemanticResult semantic(LootItemCondition condition) {
        var leaf = reduce(condition).leaf();
        if (leaf == null) {
            return null;
        }
        adapter.observe(leaf);
        return leaf.result();
    }

    /** 按已冻结的叶子绑定判断是否还有模型以外的依赖，不重读提供方状态。 */
    public boolean requiresToken(LootItemCondition condition) {
        var leaf = reduce(condition).leaf();
        return leaf != null && leaf.usage() != Usage.REFRESH_ONLY
                && leaf.result() != null && leaf.result().stateToken() != null;
    }

    private static boolean composite(LootItemCondition condition) {
        return condition instanceof CompositeLootItemCondition || condition instanceof InvertedLootItemCondition
                || condition instanceof ConditionReference;
    }

    /** 组合与引用只能逐叶准入，失败或冲突的静态绑定保留阻断原因。 */
    public synchronized ConditionAdmission admission(LootItemCondition condition) {
        return admissions.computeIfAbsent(condition, key -> {
            if (composite(key)) {
                return ConditionAdmission.Blocked.COMPOSITE;
            }
            var leaf = reduce(key).leaf();
            if (leaf == null) {
                return ConditionAdmission.Blocked.STATIC;
            }
            var semantic = leaf.result();
            if (semantic == null) {
                return adapter.sampling(key);
            }
            if (semantic.reason().startsWith("binding_failed:")) {
                return ConditionAdmission.Blocked.FAILED;
            }
            return switch (semantic.reason()) {
                case "spi_conflict", "declaration_conflict" -> ConditionAdmission.Blocked.CONFLICT;
                case "spi_binding_failed", "codec_failed", "invalid_declaration", "unsupported_version" ->
                        ConditionAdmission.Blocked.FAILED;
                default -> ConditionAdmission.Blocked.STATIC;
            };
        });
    }

    /** 静态归属与动态依赖一起冻结，状态读取只在刷新时发生。 */
    public record Resolved(@Nullable LootConditionSemanticResult result, List<String> diagnostics,
                           @Nullable Supplier<DynamicStateToken> currentState, @Nullable ConfigBinding config,
                           List<Binding> bindings, Usage usage) {
        public Resolved(@Nullable LootConditionSemanticResult result, List<String> diagnostics,
                        @Nullable Supplier<DynamicStateToken> currentState, @Nullable ConfigBinding config,
                        List<Binding> bindings) {
            this(result, diagnostics, currentState, config, bindings, Usage.SEMANTIC);
        }

        public Resolved(@Nullable LootConditionSemanticResult result, List<String> diagnostics,
                        @Nullable Supplier<DynamicStateToken> currentState, @Nullable ConfigBinding config) {
            this(result, diagnostics, currentState, config, List.of());
        }

        public Resolved {
            bindings = List.copyOf(bindings);
            diagnostics = List.copyOf(diagnostics);
        }

        public boolean changed(boolean checkConfig) {
            return (config == null || checkConfig) && changed();
        }

        public boolean changed() {
            if (currentState == null) return false;
            try {
                var captured = Objects.requireNonNull(result).stateToken();
                return !Objects.equals(captured, currentState.get());
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                Constants.LOG.debug("{}Cannot refresh loot condition state: {}", Constants.LOG_TAG, failure.toString());
                return true;
            }
        }
    }
}
