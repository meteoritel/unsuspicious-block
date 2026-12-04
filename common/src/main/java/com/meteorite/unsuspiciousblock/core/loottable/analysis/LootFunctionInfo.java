package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个战利品函数的**结构化静态描述**——静态规则侧的唯一权威描述来源。
 * <p>
 * 它刻意与"预览求值"（{@link LootFunctionPreview#apply}）解耦：描述始终生成，
 * 预览成功与否都不影响描述的存在（规划 F02 / D15）。旧 {@code tooltipHint} 不再由
 * 各 handler 各拼一套，而是由本记录的 {@link #description()} 派生，避免第二套参数拼接逻辑。
 * <p>
 * 结构约束（规划 §4.2 / §4.5.3）：
 * <ul>
 *   <li><b>不包含执行次数</b>——本记录是"声明了什么"，运行时观测另存；</li>
 *   <li><b>不修改结果签名</b>——签名仍由既有派生路径决定；</li>
 *   <li>{@code conditions} 是**函数自身**的条件，原位保存在这里，不再并入物品的
 *       {@code entryConditions}（规划 F04：函数条件失败通常不代表原物品不掉落）；</li>
 *   <li>{@code children} 表达包装层次（sequence / filtered / reference 的内层），
 *       顺序与重复次数有意义；</li>
 *   <li>{@code metadata} 是**有界稳定键值**，供去重与网络传输使用，不存放无限制任意 JSON；
 *       值是语言无关的机器可读文本，不参与本地化。</li>
 * </ul>
 */
public record LootFunctionInfo(
        ResourceLocation functionType,
        Component description,
        FunctionFidelity fidelity,
        FunctionEffectKind effect,
        List<LootConditionInfo> conditions,
        List<LootFunctionInfo> children,
        Map<String, String> metadata,
        @Nullable StaticCount staticCount) {
    private static final String BOOK_CONVERSION = "book_conversion";

    /** 可静态读取的数量端点和累加语义，相同端点表示常量。 */
    public record StaticCount(double min, double max, boolean add) {}

    /** 网络展示中每个节点的子函数上限；服务端语义树不按此裁剪。 */
    public static final int MAX_CHILDREN_PER_NODE = 64;
    /** 展示裁剪标记；原因包括 children / siblings / depth。 */
    public static final String METADATA_TRUNCATED = "truncated";
    /** 静态函数语义未完整分析时置位；场景规划不得把缺失条件当成无条件。 */
    public static final String METADATA_ANALYSIS_INCOMPLETE = "analysis_incomplete";
    /** 已结合输入物品证明无效果的节点，普通 tooltip 可省略。 */
    public static final String METADATA_DISPLAY_NO_OP = "display_no_op";
    /** 底层数据/组件类技术函数标记；普通玩家模式下默认隐藏以减少干扰，开启 F3+H 时展示。 */
    public static final String METADATA_TECHNICAL = "technical_detail";

    public LootFunctionInfo {
        if (functionType == null) {
            throw new IllegalArgumentException("functionType must not be null");
        }
        if (description == null) {
            throw new IllegalArgumentException("description must not be null");
        }
        if (fidelity == null) {
            fidelity = FunctionFidelity.UNRESOLVED;
        }
        if (effect == null) {
            effect = FunctionEffectKind.UNKNOWN;
        }
        conditions = conditions == null ? List.of() : List.copyOf(conditions);
        children = children == null ? List.of() : List.copyOf(children);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    /** 构造无需数量摘要的函数描述。 */
    public LootFunctionInfo(ResourceLocation functionType, Component description, FunctionFidelity fidelity,
                            FunctionEffectKind effect, List<LootConditionInfo> conditions,
                            List<LootFunctionInfo> children, Map<String, String> metadata) {
        this(functionType, description, fidelity, effect, conditions, children, metadata, null);
    }

    // 常用短构造：无函数条件、无子函数、无元数据
    public LootFunctionInfo(ResourceLocation functionType, Component description,
                            FunctionFidelity fidelity, FunctionEffectKind effect) {
        this(functionType, description, fidelity, effect, List.of(), List.of(), Map.of());
    }

    // 无子函数与元数据的有条件形式
    public LootFunctionInfo(ResourceLocation functionType, Component description,
                            FunctionFidelity fidelity, FunctionEffectKind effect,
                            List<LootConditionInfo> conditions) {
        this(functionType, description, fidelity, effect, conditions, List.of(), Map.of());
    }

    // 追加一条机器可读元数据；展示文本保持不变
    public LootFunctionInfo withMetadata(String key, String value) {
        LinkedHashMap<String, String> merged = new LinkedHashMap<>(this.metadata);
        merged.put(key, value);
        return new LootFunctionInfo(this.functionType, this.description, this.fidelity,
                this.effect, this.conditions, this.children, merged, this.staticCount);
    }

    // 原位补挂函数自身的条件——函数条件与物品条目条件必须分开保存（规划 F04）
    public LootFunctionInfo withConditions(List<LootConditionInfo> value) {
        return new LootFunctionInfo(this.functionType, this.description, this.fidelity,
                this.effect, value, this.children, this.metadata, this.staticCount);
    }

    public FunctionSemantics semantics() {
        return FunctionSemantics.read(this);
    }

    /** 更换玩家说明，保留函数顺序、条件和已解析语义。 */
    public LootFunctionInfo withDescription(Component value) {
        return new LootFunctionInfo(functionType, value, fidelity, effect, conditions, children, metadata, staticCount);
    }

    /** 普通书可能在等级附魔后转化为附魔书。 */
    public boolean transformsBook(ItemStack stack) {
        return stack.is(Items.BOOK) && "true".equals(this.metadata.get(BOOK_CONVERSION));
    }

    /** 判断该声明在给定预览栈上能否改变目录身份。 */
    public boolean canChangeIdentity(ItemStack stack) {
        return transformsBook(stack) || semantics().affectsIdentity();
    }

    public LootFunctionInfo withSemantics(FunctionSemantics value) {
        return new LootFunctionInfo(functionType, description, value.fidelity(), value.effect(),
                conditions, children, value.encode(metadata), staticCount);
    }

    /** 附加已解析的静态数量。 */
    public LootFunctionInfo withStaticCount(StaticCount value) {
        return new LootFunctionInfo(functionType, description, fidelity, effect, conditions, children, metadata, value);
    }

    /** 是否解析成功（供 UI 决定是否显示"未解析"降级文案）。 */
    public boolean isResolved() {
        return this.fidelity != FunctionFidelity.UNRESOLVED;
    }

    /** 该函数是否带自己的条件——函数条件与产物出现条件必须分开解释。 */
    public boolean hasConditions() {
        return !this.conditions.isEmpty();
    }

    /** 是否属于面向开发者/数据包作者的底层技术性函数（如组件/自定义 NBT/模型数据/Tooltip 开关）。 */
    public boolean isTechnicalDetail() {
        return "true".equals(this.metadata.get(METADATA_TECHNICAL));
    }

}
