package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 战利品追踪上下文——描述当前追踪的根表与子表链路。
 * <p>
 * 由追踪入口（钓鱼 / 开箱 / 考古刷拭等）在调用 {@code LootTable.getRandomItems} 前写入
 * {@link LootTrackingContextHolder}，供原生与平台战利品入口识别嵌套抽取。
 * <p>
 * 字段说明：
 * <ul>
 *   <li>{@code rootTableId}：根表 ID（catalog 中注册的表），签名解析锚定此表保证精度</li>
 *   <li>{@code tableStack}：从根表到当前层级的完整链路（含 rootTableId），子表 Mixin 通过 {@link #descend} 派生新上下文</li>
 *   <li>{@code pos}：触发本次追踪的位置（鱼漂 / 容器 / 方块），用于构造日志条目的 ExcavationContext</li>
 *   <li>{@code sourceBlockId}：源方块 ID（考古刷拭场景有值，钓鱼 / 开箱场景为 null）</li>
 *   <li>{@code blackBoxSource}：调用链首次经过的黑箱修改器来源（未经过时为 null）</li>
 *   <li>{@code traceId}：运行期链路追踪开启时分配的关联序号（未开启时为 0）</li>
 * </ul>
 * 不可变，线程局部（ThreadLocal）使用，无需同步。
 */
public record LootTrackingContext(
        ServerPlayer player,
        ResourceLocation rootTableId,
        LootSourceType lootSource,
        long gameTime,
        long dayTime,
        List<ResourceLocation> tableStack,
        BlockPos pos,
        @Nullable ResourceLocation sourceBlockId,
        @Nullable String blackBoxSource,
        long traceId
) {
    private static final AtomicLong TRACE_SEQUENCE = new AtomicLong();

    public LootTrackingContext {
        if (player == null || rootTableId == null || lootSource == null) {
            throw new IllegalArgumentException("LootTrackingContext requires a player, root table ID and loot source");
        }
        tableStack = tableStack == null ? List.of(rootTableId) : List.copyOf(tableStack);
        if (pos == null) {
            pos = BlockPos.ZERO;
        }
    }

    /** 仅在开启运行期追踪时分配正整数关联序号，关闭时零同步开销返回 0。 */
    public static long nextTraceId() {
        return Constants.LOOT_TRACE_ENABLED ? TRACE_SEQUENCE.incrementAndGet() : 0L;
    }

    // 创建根上下文（tableStack 仅含 rootTableId）
    public static LootTrackingContext root(ServerPlayer player, ResourceLocation rootTableId,
                                           LootSourceType lootSource, long gameTime, long dayTime,
                                           BlockPos pos, @Nullable ResourceLocation sourceBlockId) {
        return new LootTrackingContext(player, rootTableId, lootSource, gameTime, dayTime,
                List.of(rootTableId), pos, sourceBlockId, null, nextTraceId());
    }

    // 派生子上下文：tableStack 追加 childTableId，rootTableId 与其余字段保持不变
    public LootTrackingContext descend(ResourceLocation childTableId) {
        if (childTableId == null) {
            return this;
        }
        List<ResourceLocation> newStack = new ArrayList<>(this.tableStack.size() + 1);
        newStack.addAll(this.tableStack);
        newStack.add(childTableId);
        return new LootTrackingContext(this.player, this.rootTableId, this.lootSource,
                this.gameTime, this.dayTime, newStack, this.pos, this.sourceBlockId, this.blackBoxSource, this.traceId);
    }

    /** 记录调用链首次经过的黑箱修改器。 */
    public LootTrackingContext withBlackBoxSource(@Nullable String owner) {
        if (blackBoxSource != null || owner == null) {
            return this;
        }
        return new LootTrackingContext(player, rootTableId, lootSource, gameTime, dayTime,
                tableStack, pos, sourceBlockId, owner, traceId);
    }

    // 返回当前层级的表 ID（tableStack 末尾元素）
    public ResourceLocation currentTableId() {
        return this.tableStack.isEmpty() ? this.rootTableId : this.tableStack.getLast();
    }
}
