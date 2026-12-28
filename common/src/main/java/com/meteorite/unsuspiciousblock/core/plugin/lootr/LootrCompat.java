package com.meteorite.unsuspiciousblock.core.plugin.lootr;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.blockentity.SuspiciousBlockTargets;
import com.meteorite.unsuspiciousblock.core.journal.tracking.InventoryLootTracking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 安装 Lootr 公开 API 适配器的可选联动入口。
 * <p>
 * 仅在 Lootr 已加载且通过平台版本门禁后通过 {@code OptionalModIntegration} 装配。
 */
public final class LootrCompat implements Runnable {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();

    @Override
    public void run() {
        register();
    }

    /** 幂等注册 Lootr 外部库存解析器与可疑方块适配器。 */
    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        InventoryLootTracking.registerResolver(LootrCompat::resolveMenuTracking);
        SuspiciousBlockTargets.registerExternalAdapter(LootrBrushableCompat.INSTANCE);
        Constants.LOG.info("{}Lootr public API integration registered", Constants.LOG_TAG);
    }

    private static @Nullable InventoryLootTracking resolveMenuTracking(ServerPlayer player, Container container) {
        return LootrTrackingSavedData.get(player.server).resolveForMenu(player, container);
    }
}
