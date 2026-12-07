package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalMirror;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.Map;

/** 在客户端主线程读取笔记镜像与扫描输入目标。 */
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

    /** 检查实际准星指向、窗口状态和扫描所需的双手物品。 */
    public static boolean scanInputReady(Minecraft client, BlockPos pos) {
        return client.screen == null && client.getOverlay() == null
                && client.player.getMainHandItem().is(ModItems.SUSPICIOUS_READER)
                && client.player.getOffhandItem().is(ModItems.ARCHAEOLOGICAL_SHOVEL)
                && client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && hit.getBlockPos().equals(pos) && client.level.getBlockState(pos).is(Blocks.SUSPICIOUS_SAND);
    }
}
