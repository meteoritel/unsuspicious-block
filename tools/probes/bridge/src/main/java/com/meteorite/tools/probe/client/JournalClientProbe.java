package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalMirror;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/** 在客户端主线程读取笔记进度和日志镜像。 */
public final class JournalClientProbe {
    private JournalClientProbe() {}

    /** 返回已同步的进度以及当前已加载的日志。 */
    public static String journal(ResourceLocation id) {
        var result = JournalSnapshot.progress(ArchaeologyJournalClientState.getState(), id);
        var mirror = JournalClientConnection.log();
        var summary = mirror.summary(id);
        if (summary != null) {
            result.put("history", Map.of("retentionLimit", summary.retention(), "firstUnlock",
                    JournalSnapshot.firstUnlock(summary.firstGameTime(), summary.firstDayTime(), summary.firstSource())));
        }
        if (mirror.isDisplaying(id) && mirror.status() == JournalMirror.Status.READY) {
            result.put("logs", JournalSnapshot.entries(mirror.history()));
        }
        return JournalSnapshot.json(result);
    }

    /** 返回客户端收到的该表日志数量，摘要尚未同步时返回零。 */
    public static int logCount(ResourceLocation id) {
        var summary = JournalClientConnection.log().summary(id);
        return summary == null ? 0 : summary.count();
    }
}
