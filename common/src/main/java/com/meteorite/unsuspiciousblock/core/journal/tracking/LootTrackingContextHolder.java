package com.meteorite.unsuspiciousblock.core.journal.tracking;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 战利品追踪上下文 ThreadLocal 栈持有者。
 * <p>
 * 追踪入口（钓鱼 / 开箱 / 考古刷拭等）在调用 {@code LootTable.getRandomItems} 前
 * 通过 {@link #open} 建立作用域；嵌套子表 Mixin 通过 {@link #current} 读取上下文并自动捕获子表物品。
 * <p>
 * 用栈而非单值：支持嵌套表内部再嵌套表的多层场景，每层 NestedLootTable 调用
 * {@link LootTrackingContext#descend} 压栈，调用结束弹栈。
 * <p>
 * <b>调用方必须使用 try-with-resources 关闭作用域，避免上下文泄漏到后续无关调用。</b>
 * 仅在服务端主线程使用，无需同步。
 */
public final class LootTrackingContextHolder {
    private static final ThreadLocal<Deque<Frame>> STACK =
            new ThreadLocal<>();

    private LootTrackingContextHolder() {
    }

    // 建立上下文作用域；关闭时恢复到进入前的栈深度
    public static Scope open(@Nullable LootTrackingContext ctx) {
        if (ctx == null) {
            return Scope.INACTIVE;
        }
        LootSession session = currentSession();
        if (session == null) session = new LootSession(ctx);
        return open(session, ctx);
    }

    // 使用指定聚合会话建立上下文作用域，供根入口在生成结束后提交同一会话
    public static Scope open(@Nullable LootSession session, @Nullable LootTrackingContext ctx) {
        if (session == null || ctx == null) {
            return Scope.INACTIVE;
        }
        if (!session.rootContext().rootTableId().equals(ctx.rootTableId())) {
            throw new IllegalArgumentException("LootSession and LootTrackingContext must use the same root table");
        }
        Deque<Frame> stack = STACK.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            STACK.set(stack);
        }
        int previousDepth = stack.size();
        stack.push(new Frame(session, ctx));
        return new Scope(Thread.currentThread(), previousDepth);
    }

    /** 独立的未追踪抽取不继承外层来源；关闭后恢复外层捕获。 */
    public static Scope suspend() {
        Deque<Frame> stack = STACK.get();
        if (stack == null || stack.isEmpty()) return Scope.INACTIVE;
        int previousDepth = stack.size();
        stack.push(new Frame(null, null));
        return new Scope(Thread.currentThread(), previousDepth);
    }

    // 返回栈顶上下文；栈空时返回 null
    public static @Nullable LootTrackingContext current() {
        Deque<Frame> stack = STACK.get();
        return stack == null || stack.isEmpty() ? null : stack.peek().context();
    }

    // 返回当前聚合会话；栈空时返回 null
    public static @Nullable LootSession currentSession() {
        Deque<Frame> stack = STACK.get();
        return stack == null || stack.isEmpty() ? null : stack.peek().session();
    }

    /**
     * 单次追踪上下文的生命周期令牌。
     */
    public static final class Scope implements AutoCloseable {
        private static final Scope INACTIVE = new Scope(null, -1);

        @Nullable
        private final Thread ownerThread;
        private final int previousDepth;
        private boolean closed;

        private Scope(@Nullable Thread ownerThread, int previousDepth) {
            this.ownerThread = ownerThread;
            this.previousDepth = previousDepth;
        }

        @Override
        public void close() {
            if (this.closed || this.ownerThread == null) {
                return;
            }
            if (Thread.currentThread() != this.ownerThread) {
                throw new IllegalStateException("LootTrackingContext must be closed on the thread that created it");
            }

            Deque<Frame> stack = STACK.get();
            while (stack != null && stack.size() > this.previousDepth) {
                stack.pop();
            }
            if (stack == null || stack.isEmpty()) {
                STACK.remove();
            }
            this.closed = true;
        }
    }

    private record Frame(@Nullable LootSession session, @Nullable LootTrackingContext context) {
    }
}
