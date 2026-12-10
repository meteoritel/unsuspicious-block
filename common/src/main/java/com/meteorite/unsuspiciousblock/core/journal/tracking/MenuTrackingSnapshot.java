package com.meteorite.unsuspiciousblock.core.journal.tracking;

import com.meteorite.unsuspiciousblock.core.blockentity.TrackedContainerLootState;

import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;

/**
 * 容器菜单打开前后的物品追踪快照。
 * 记录快照涉及的追踪容器、玩家物品栏与光标中相关物品的计数，
 * 用于在菜单操作后通过增量结算真正进入背包的战利品。
 */
public record MenuTrackingSnapshot(List<ContainerBeforeClick> containers,
                                   Map<ResourceLocation, Integer> playerCounts) {
    public MenuTrackingSnapshot {
        containers = List.copyOf(containers);
        playerCounts = Map.copyOf(playerCounts);
    }

    /** 点击前库存中的可确认来源份额。 */
    public record ContainerBeforeClick(TrackedContainerLootState container, Map<String, Integer> counts) {}
}
