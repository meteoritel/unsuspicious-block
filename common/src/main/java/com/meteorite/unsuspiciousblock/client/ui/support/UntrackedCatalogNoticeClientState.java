package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncUntrackedCatalogNoticePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncUntrackedCatalogNoticePayload.Entry;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 当前连接内命中收录规则但未进入目录的表清单。
 *
 * <p>状态只被目录页与日志页读取，用于展示只读提示；不持有任何可写入口。</p>
 */
public final class UntrackedCatalogNoticeClientState {
    private static int total;
    private static List<Entry> entries = List.of();

    private UntrackedCatalogNoticeClientState() {
    }

    /** 目录公告到达时整体替换，旧目录的诊断不跨公告残留。 */
    public static void receive(SyncUntrackedCatalogNoticePayload payload) {
        total = payload.total();
        entries = List.copyOf(payload.entries());
    }

    /** 断连时丢弃，避免把旧服务的诊断带到新连接。 */
    public static void reset() {
        total = 0;
        entries = List.of();
    }

    /** 受影响表总数，可能大于逐条下发的条数。 */
    public static int total() {
        return total;
    }

    /** 逐条下发的受影响表，按表标识稳定排序。 */
    public static List<Entry> entries() {
        return entries;
    }

    /** 当前目录是否没有任何未收录表。 */
    public static boolean isEmpty() {
        return total == 0;
    }

    /** 目录页与日志页共用同一行只读提示，保证两处口径一致。 */
    public static Component line() {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.untracked_notice.line", total);
    }

    /**
     * 提示行的只读 tooltip：列出受影响表并指向诊断入口。
     *
     * <p>文案只陈述现状与查询入口，不解释成因细节，也不承诺任何处理结果。</p>
     */
    public static List<Component> tooltipLines(int tableLimit) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.untracked_notice.tooltip_title", total)
                .withStyle(TooltipBuilder.TITLE));
        int shown = Math.min(entries.size(), tableLimit);
        for (int index = 0; index < shown; index++) {
            lines.add(Component.literal("• ").withStyle(TooltipBuilder.HINT)
                    .append(ClientLootTableLanguageStore.displayName(entries.get(index).tableId())
                            .copy().withStyle(TooltipBuilder.BODY)));
        }
        if (total > shown) {
            lines.add(Component.translatable(
                    "screen.unsuspiciousblock.archaeology_journal.untracked_notice.tooltip_more", total - shown)
                    .withStyle(TooltipBuilder.LABEL));
        }
        lines.add(Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.untracked_notice.tooltip_command")
                .withStyle(TooltipBuilder.LABEL));
        lines.add(Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.untracked_notice.tooltip_management")
                .withStyle(TooltipBuilder.LABEL));
        return List.copyOf(lines);
    }
}
