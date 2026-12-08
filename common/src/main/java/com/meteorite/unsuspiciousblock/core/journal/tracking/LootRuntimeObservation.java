package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

/** 为诊断提供真实抽取的只读事实，回调在生成线程上同步运行。 */
public final class LootRuntimeObservation {
    private static volatile @Nullable Consumer<Event> observer;

    private LootRuntimeObservation() {}

    /** 安装轻量诊断回调，传入 null 时关闭画像。事件不持有世界、物品栈或玩家。 */
    @SuppressWarnings("unused")
    public static void setObserver(@Nullable Consumer<Event> listener) {
        observer = listener;
    }

    /** 用于在进入热路径时跳过画像数据的构建。 */
    public static boolean enabled() {
        return observer != null;
    }

    /** 将诊断订阅者的故障与真实掉落隔离。 */
    public static void publish(Event event) {
        var listener = observer;
        if (listener == null) return;
        try {
            listener.accept(event);
        } catch (RuntimeException failure) {
            Constants.LOG.warn(Constants.LOG_TAG + "Loot observation callback failed", failure);
        }
    }

    /** 诊断订阅处只接收不可变值。 */
    public sealed interface Event permits Step, DispatchDelta, Discovery, Truncated {}

    /** 保留实际序位，实例匹配失败时仍可定位调度变化。 */
    public record Step(ResourceLocation hostTableId, ResourceLocation queriedTableId, int index,
                       @Nullable ResourceLocation modifierId, boolean unresolved,
                       MutationSummary mutationSummary, List<ChildCall> childCalls) implements Event {
        public Step {
            childCalls = List.copyOf(childCalls);
        }
    }

    /** 调度外围的变化单独上报，供画像按宿主和查询表与逐条观测关联。 */
    public record DispatchDelta(ResourceLocation hostTableId, ResourceLocation queriedTableId,
                                MutationSummary outOfBandDelta) implements Event {}

    /** 完整调用和原始调用可能共用查询 ID，目标 ID 保留真实抽取位置。 */
    public record ChildCall(ResourceLocation hostTableId, @Nullable ResourceLocation queriedTableId,
                            ResourceLocation tableId, boolean fullCall, boolean nativeCall,
                            @Nullable ResourceLocation modifierId, boolean unresolved) {}

    /** 静态引用或目录投影之外的实际调用，用于生成待审校的声明。 */
    public record Discovery(ResourceLocation rootTableId, ChildCall call,
                            boolean independentlyTracked) implements Event {}

    /** 截断后仍允许游戏交付，笔记只提交根表的实物清单。 */
    public record Truncated(ResourceLocation rootTableId, Limit limit) implements Event {}

    /** 将超限原因交给诊断消费者，避免依赖日志文本。 */
    public enum Limit { MODIFIER_STEPS, STACK_REFERENCES, TABLE_DEPTH, CHILD_CALLS }

    /** 对象变化与原地变化分开计数，避免把 grow 误读为新增整叠。 */
    public record MutationSummary(int addedStacks, int removedStacks, long grownItems, long shrunkItems,
                                  int transformedStacks, int inferredCopies, int ambiguousCopies,
                                  boolean replacedList, boolean reordered) {
        /** 框架观察者仅在实际变化时收到外围差值。 */
        public boolean changed() {
            return addedStacks != 0 || removedStacks != 0 || grownItems != 0 || shrunkItems != 0
                    || transformedStacks != 0 || replacedList || reordered;
        }
    }
}
