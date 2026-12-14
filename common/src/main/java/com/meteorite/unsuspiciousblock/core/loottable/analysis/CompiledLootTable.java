package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 单表的**上下文无关**编译产物——只记录本表直接物品路径与引用位置，不缓存展开后的子表结果。
 * <p>
 * 关键约束（见规划 §3.2）：同一个子表在不同引用位置下产出的物品路径不同（条件与函数被引用
 * 位置改写），因此这里只能保存"本表局部语义 + 引用位置描述"，由投影层在链接期把父表的
 * 继承条件和函数链拼上去。若缓存展开结果，第二个引用位置就会拿到错误的条件与函数。
 * <p>
 * 事件按生效结构的出现顺序排列，物品条目与引用位置混在同一个列表里——顺序有意义：
 * 物品按签名去重时"先出现者胜"，获取路径的顺序也与首次出现顺序一致。
 * <p>
 * 每个事件保存自己的条件、函数与本表局部继承上下文。具名调用由投影器链接，物品 tag
 * 在同一资源代次共享成员视图，到访问成员时才生成具体候选。
 * <p>
 * {@code referencedEnchantments} 是编译期扫出的"本表 JSON 引用到的附魔"——
 * 附魔定义不在任何战利品表 JSON 里，却决定模拟用的满级工具与等级控件范围，
 * 因此它既进哈希摘要（决策 35），也是旋钮目录里等级控件的唯一来源（决策 26），
 * 两份用途共用这一份枚举，不再各扫一遍。
 * <p>
 * 每个事件另携带 {@link LuckSpec}——条目与所在池里"与幸运有关"的原始数值
 * （{@code weight} / {@code quality} / {@code rolls} / {@code bonus_rolls} 及各自的可静态求值程度）。
 * 门槛数值**不在这里算**：它由 {@link LuckGateAnalysis} 从本记录推出，使"改判定算法"不必
 * 重新定义编译产物。
 * <p>
 * {@code referencedTools} 是编译期扫出的"本表 {@code match_tool} 谓词允许的基座物品"——
 * 值是该谓词的原文。{@code ItemPredicate} 无法穷举（可含任意物品、标签、组件、数量），
 * 因此这里只给"可枚举的那一小撮"：标签谓词取**首个成员**（决策 45），下拉因此必然不是全集，
 * 所以谓词原文必须一起带上，提示里才能写清"下拉不等于谓词允许的全部物品"。
 */
public record CompiledLootTable(ResourceLocation id, String declaredType, List<Event> events,
                                Set<ResourceLocation> referencedEnchantments,
                                Map<ResourceLocation, String> referencedTools, boolean hasMatchTool,
                                boolean opaqueEntries, Set<ResourceLocation> unknownConditions) {
    public CompiledLootTable {
        events = List.copyOf(events);
        referencedEnchantments = Set.copyOf(referencedEnchantments);
        referencedTools = Map.copyOf(referencedTools);
        unknownConditions = Set.copyOf(unknownConditions);
    }

    /** 一次局部产出或具名调用，按生效表中的出现顺序保存。 */
    public sealed interface Event permits ItemPath, OpenCandidate, TagPath, ReferenceSite {
        /** 返回该事件在本表内的执行上下文。 */
        EventContext context();
    }

    /** 事件自身与本表局部继承的条件、函数和幸运参数。 */
    public record EventContext(List<LootConditionInfo> conditions,
                               List<JsonElement> functions,
                               List<LootConditionInfo> inheritedConditions,
                               List<JsonElement> inheritedFunctions,
                               boolean luckAffected,
                               List<LuckSpec> inheritedLuckSpecs,
                               LuckSpec luckSpec) {
        public EventContext {
            conditions = List.copyOf(conditions);
            functions = List.copyOf(functions);
            inheritedConditions = List.copyOf(inheritedConditions);
            inheritedFunctions = List.copyOf(inheritedFunctions);
            inheritedLuckSpecs = List.copyOf(inheritedLuckSpecs);
        }
    }

    /** 产出单个物品的条目。 */
    public record ItemPath(ResourceLocation itemId, EventContext context) implements Event {}

    /** 尚未证明可达或票数的开放候选。 */
    public record OpenCandidate(ResourceLocation itemId, EventContext context) implements Event {}

    /** 共享 tag 成员的产出条目，条目函数遵循原版展开方式。 */
    public record TagPath(TagKey<Item> tag, EventContext context) implements Event {}

    /** 本表的一次具名调用，保留调用位点和该处的局部条件与函数。 */
    public record ReferenceSite(LootCallSite call, EventContext context) implements Event {}
}
