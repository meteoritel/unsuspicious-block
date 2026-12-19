package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken.Usage;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/** 同一资源代的有序规则与服务端线程的按需捕获、输入刷新入口。 */
public final class LootRuleCapture {
    /** 平台按需捕获实现，按追踪范围懒编译修改器并跟踪活跃输入。 */
    public interface Provider {
        /** 返回当前已激活的有序规则，不触发新的编译。 */
        List<LootModifierRule> rules();

        /** 无法单独区分条件依赖时，保守使用领域快照中的全部输入。 */
        default RuleDependencies dependencies(LootModifierRule rule) {
            var domain = rule.domain();
            return new RuleDependencies(domain.stateTokens(), domain.cacheable());
        }

        /** 按实际规则 ID 核验原生完整调度，平台未捕获完整证据时返回空值。 */
        default @Nullable LootCacheDigest nativeChain(Predicate<ResourceLocation> allowed) {
            return null;
        }

        /** 确保给定表集合可能涉及的修改器完成编译，返回按原始加载顺序排列的最新激活规则。 */
        Activation ensureScope(Set<ResourceLocation> tables);

        /** 提供本代槽位与公共索引共享的条件归约入口。 */
        StaticLootConditions conditions(DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions);

        /** 与平台共用同一份生效条件声明。 */
        default LootConditionDescriptions descriptions(ResourceManager manager) {
            return LootConditionDescriptions.load(manager);
        }

        /** 仅检查影响指定活跃表集合的已编译修改器是否存在输入变动。 */
        default boolean inputsChanged(Set<ResourceLocation> activeTables) {
            return false;
        }

        /**
         * 读取已发布令牌对应的当前状态。返回空值表示依赖消失。
         * 默认保留快照，只有提供动态依赖的捕获器需要实现核对。
         */
        default @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
            return captured;
        }

        /** 仅重编命中指定活跃表集合且输入变动的修改器，无变动时返回原句柄。 */
        LootRuleCapture refresh(LootRuleCapture previous, Set<ResourceLocation> activeTables);

        /** 返回当前资源代的修改器发现、按需编译与跳过统计。 */
        Stats stats();
    }

    /** 规则模型之外仍须纳入语义键的状态与提供方的缓存许可。 */
    public record RuleDependencies(List<DynamicStateToken> tokens, boolean cacheable) {
        public RuleDependencies {
            tokens = List.copyOf(tokens);
        }
    }

    /** 按需激活结果：最新有序规则列表及是否发生了新增或扩域编译。 */
    public record Activation(List<LootModifierRule> rules, boolean changed) {
        public Activation {
            rules = List.copyOf(rules);
        }
    }

    /** 规则捕获诊断统计。 */
    public record Stats(int total, int compiled, int skipped) {}

    private final Provider provider;

    public LootRuleCapture(List<LootModifierRule> rules) {
        this(rules, Services.PLATFORM::resolveLootCondition, () -> false, UnaryOperator.identity());
    }

    /** 捕获固定修改器及与本代绑定的外部条件。仅在依赖变动时创建新句柄。 */
    public LootRuleCapture(List<LootModifierRule> rules,
                           BiFunction<LootItemCondition, DynamicOps<JsonElement>, LootConditionSemanticResult> conditions,
                           BooleanSupplier changed, UnaryOperator<LootRuleCapture> refresh) {
        this(rules, conditions, changed, refresh, Usage.SEMANTIC);
    }

    /** 固定捕获器按平台条件来源统一指定用途，刷新回调仍需检查全部动态状态。 */
    public LootRuleCapture(List<LootModifierRule> rules,
                           BiFunction<LootItemCondition, DynamicOps<JsonElement>, LootConditionSemanticResult> conditions,
                           BooleanSupplier changed, UnaryOperator<LootRuleCapture> refresh, Usage usage) {
        this.provider = new StaticProvider(List.copyOf(rules), conditions, changed, refresh, usage);
    }

    public LootRuleCapture(Provider provider) {
        this.provider = provider;
    }

    public List<LootModifierRule> rules() {
        return provider.rules();
    }

    /** 返回已发布规则的语义依赖；条件令牌由静态归约按实际叶子判定。 */
    public RuleDependencies dependencies(LootModifierRule rule) {
        return provider.dependencies(rule);
    }

    /** 原生完整调度的有序摘要；缺少证据或任一实例未获准入时返回空值。 */
    public @Nullable LootCacheDigest nativeChain(Predicate<ResourceLocation> allowed) {
        return provider.nativeChain(allowed);
    }

    /** 仅在服务端线程调用：确保给定表集合涉及的修改器已完成编译。 */
    public Activation ensureScope(Set<ResourceLocation> tables) {
        return provider.ensureScope(tables);
    }

    StaticLootConditions conditions(DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions) {
        return provider.conditions(ops, descriptions);
    }

    /** 当前捕获代的条件声明。 */
    public LootConditionDescriptions descriptions(ResourceManager manager) {
        return provider.descriptions(manager);
    }

    /** 仅在服务端线程调用：仅刷新影响指定活跃表集合且输入变动的修改器。 */
    public LootRuleCapture refresh(Set<ResourceLocation> activeTables) {
        return provider.refresh(this, activeTables);
    }

    /** 在服务端线程检查影响指定活跃表集合的已编译修改器输入。 */
    public boolean inputsChanged(Set<ResourceLocation> activeTables) {
        return provider.inputsChanged(activeTables) || provider.rules().stream()
                .map(LootModifierRule::domain)
                .filter(domain -> domain != null && activeTables.stream().anyMatch(domain.scope()::includes))
                .flatMap(domain -> domain.stateTokens().stream())
                .distinct().anyMatch(token -> !token.equals(provider.currentState(token)));
    }

    /** 从已捕获的 Codec JSON 生成与对象字段顺序无关的摘要。 */
    @SuppressWarnings("unused") // 平台规则捕获器的摘要入口。
    public static String codecDigest(JsonElement encoded) {
        var canonical = LootCodecCanonicalizer.json(encoded);
        return LootCacheDigest.of(writer -> writer.text(canonical.toString())).toString();
    }

    /** 返回可追溯的规则捕获诊断，保留解析层级及规范 Codec 摘要。 */
    public List<RuleDiagnostic> diagnostics() {
        return provider.rules().stream().filter(rule -> !rule.diagnostics().isEmpty())
                .map(rule -> {
                    var domain = rule.domain();
                    return new RuleDiagnostic(rule.id(), domain.provenance(), domain.codecDigest(), rule.diagnostics());
                }).toList();
    }

    /** 某个发布规则对应的捕获证据与诊断。 */
    public record RuleDiagnostic(ResourceLocation id, RuleProvenance provenance,
                                 @Nullable String codecDigest, List<LootModifierRule.Diagnostic> problems) {
        public RuleDiagnostic { problems = List.copyOf(problems); }
    }

    /** 返回当前资源代的捕获统计。 */
    public Stats stats() {
        return provider.stats();
    }

    private record StaticProvider(List<LootModifierRule> rules,
                                  BiFunction<LootItemCondition, DynamicOps<JsonElement>, LootConditionSemanticResult> conditions,
                                  BooleanSupplier changed,
                                  UnaryOperator<LootRuleCapture> refresh, Usage usage) implements Provider {
        @Override
        public Activation ensureScope(Set<ResourceLocation> tables) {
            return new Activation(rules, false);
        }

        @Override
        public boolean inputsChanged(Set<ResourceLocation> activeTables) {
            return changed.getAsBoolean();
        }

        @Override
        public StaticLootConditions conditions(DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions) {
            return StaticLootConditions.fixed(ops, descriptions, condition -> conditions.apply(condition, ops), usage);
        }

        @Override
        public LootRuleCapture refresh(LootRuleCapture previous, Set<ResourceLocation> activeTables) {
            return changed.getAsBoolean() ? refresh.apply(previous) : previous;
        }

        @Override
        public Stats stats() {
            return new Stats(rules.size(), rules.size(), 0);
        }
    }
}
