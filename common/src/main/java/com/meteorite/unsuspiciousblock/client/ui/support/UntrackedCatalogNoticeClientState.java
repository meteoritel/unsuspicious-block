package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncUntrackedCatalogNoticePayload;
import net.minecraft.network.chat.Component;

/**
 * 当前连接内命中收录规则但未进入目录的表清单。
 *
 * <p>管理侧签只显示待处理总数，明细以管理页快照为准。</p>
 */
public final class UntrackedCatalogNoticeClientState {
    private static int total;

    private UntrackedCatalogNoticeClientState() {
    }

    /** 目录公告到达时整体替换，旧目录的诊断不跨公告残留。 */
    public static void receive(SyncUntrackedCatalogNoticePayload payload) {
        total = payload.total();
    }

    /** 断连时丢弃，避免把旧服务的诊断带到新连接。 */
    public static void reset() {
        total = 0;
    }

    /** 受影响表总数，可能大于逐条下发的条数。 */
    public static int total() {
        return total;
    }

    /** 当前目录是否没有任何未收录表。 */
    public static boolean isEmpty() {
        return total == 0;
    }

    /** 诊断摘要与侧签可访问名称共用数量口径。 */
    public static Component line() {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.untracked_notice.line", total);
    }
}
