package com.meteorite.unsuspiciousblock.platform.services;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintAnimation;
import net.minecraft.world.entity.animal.Cat;

/** 对接猫族关系事件与原版猫的荆芥动作同步。 */
public interface ICatEventAdapter {
    /** 将平台事件路由到猫族关系逻辑。 */
    void registerListeners();

    /** 读取当前动作，没有附件时返回空闲状态。 */
    PurrmintAnimation purrmintAnimation(Cat cat);

    /** 服务端切换片段时一并同步动作与起点。 */
    void setPurrmintAnimation(Cat cat, PurrmintAnimation animation);

    /** 来访结束时移除附件，追踪者交还原版动画控制。 */
    void clearPurrmintAnimation(Cat cat);
}
