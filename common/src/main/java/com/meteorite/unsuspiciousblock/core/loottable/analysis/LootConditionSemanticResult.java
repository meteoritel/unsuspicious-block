package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/** 冻结条件解析结果，供表域筛选、概率门控、玩家说明和测量指纹共享。 */
public record LootConditionSemanticResult(@Nullable TriggerSpec trigger, TableScope scope,
                                          @Nullable LootConditionInfo description,
                                          @Nullable DynamicStateToken stateToken, boolean cacheable,
                                          String origin, String reason, ScopeBasis basis) {
    /** 表域选择的身份独立于条件残余。 */
    public enum ScopeBasis { PHYSICAL_TABLE, ROOT_ENTRY, QUERY_ID }

    /** 平台谓词和旧声明使用上下文查询 ID。 */
    public LootConditionSemanticResult(@Nullable TriggerSpec trigger, TableScope scope,
                                       @Nullable LootConditionInfo description,
                                       @Nullable DynamicStateToken stateToken, boolean cacheable,
                                       String origin, String reason) {
        this(trigger, scope, description, stateToken, cacheable, origin, reason, ScopeBasis.QUERY_ID);
    }

    /** 修改器索引按查询 ID 建立，只使用同域的必要条件剪枝。 */
    public TableScope queryScope() {
        return basis == ScopeBasis.QUERY_ID ? scope : TableScope.Unrestricted.INSTANCE;
    }

    /** 外部条件 SPI 保留原构造入口，来源由捕获端绑定。 */
    public LootConditionSemanticResult(@Nullable TriggerSpec trigger, TableScope scope,
                                       @Nullable LootConditionInfo description,
                                       @Nullable DynamicStateToken stateToken, boolean cacheable) {
        this(trigger, scope, description, stateToken, cacheable, "platform", "matched");
    }

    /** 域内仍需执行的判定。 */
    public enum Residual { PURE_SCOPE, TOOL, CHANCE, UNKNOWN }

    public Residual residual() {
        if (toolAbility() != null) {
            return Residual.TOOL;
        }
        return switch (trigger) {
            case null -> Residual.PURE_SCOPE;
            case TriggerSpec.ExactChance ignored -> Residual.CHANCE;
            default -> Residual.UNKNOWN;
        };
    }

    /** 捕获来源与语义版本，不把展示文本作为测量输入。 */
    public LootConditionSemanticResult attributed(String source, String decision) {
        return new LootConditionSemanticResult(trigger, scope, description, stateToken, cacheable, source, decision, basis);
    }

    /** 不能确认的残余保留必要表域。 */
    public static LootConditionSemanticResult unknown(TableScope scope, String origin, String reason) {
        return new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope, null, null, false, origin, reason);
    }

    public LootConditionSemanticResult {
        Objects.requireNonNull(scope);
        if (trigger != null && toolAbility(description) != null) {
            trigger = null;
            cacheable = false;
            reason = "ambiguous_tool_trigger";
        }
        if (trigger == null && scope instanceof TableScope.Unrestricted && toolAbility(description) == null) {
            throw new IllegalArgumentException("A condition result requires a trigger, table restriction or tool ability");
        }
    }

    /** 读取同时用于条件展示与场景绑定的工具能力。 */
    public @Nullable ConditionSemantics.ToolAbility toolAbility() {
        return toolAbility(description);
    }

    private static @Nullable ConditionSemantics.ToolAbility toolAbility(@Nullable LootConditionInfo description) {
        return description != null && description.semantics() instanceof ConditionSemantics.ToolAbility ability
                ? ability : null;
    }
}
