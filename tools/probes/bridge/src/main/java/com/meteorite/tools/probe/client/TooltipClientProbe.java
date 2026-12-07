package com.meteorite.tools.probe.client;

import com.meteorite.unsuspiciousblock.client.tooltip.ClientTooltipHooks;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.UUID;

/** 客户端提示展开状态夹具。 */
public final class TooltipClientProbe {
    private static final ExpansionHooks HOOKS = new ExpansionHooks();
    private static boolean installed;

    private TooltipClientProbe() {}

    /** 在客户端线程设置提示展开状态，其他提示行为沿用客户端实现。 */
    public static boolean setExpanded(boolean down) {
        HOOKS.expanded = down;
        if (!installed) {
            ClientTooltipBridge.install(HOOKS);
            installed = true;
        }
        return down;
    }

    private static final class ExpansionHooks implements ClientTooltipBridge.Hooks {
        private final ClientTooltipHooks delegate = new ClientTooltipHooks();
        private volatile boolean expanded;

        @Override
        public boolean isExpandKeyDown() {
            return expanded;
        }

        @Override
        public List<Component> splitLines(Component text, int maxWidth) {
            return delegate.splitLines(text, maxWidth);
        }

        @Override
        public void openJournal() {
            delegate.openJournal();
        }

        @Override
        public int handOfCatFavor() {
            return delegate.handOfCatFavor();
        }

        @Override
        public int handOfCatLives() {
            return delegate.handOfCatLives();
        }

        @Override
        public boolean isLocalPlayer(UUID playerUuid) {
            return delegate.isLocalPlayer(playerUuid);
        }
    }
}
