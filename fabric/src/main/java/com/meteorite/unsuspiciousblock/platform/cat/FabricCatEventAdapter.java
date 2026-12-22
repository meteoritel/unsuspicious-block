package com.meteorite.unsuspiciousblock.platform.cat;

import com.meteorite.unsuspiciousblock.core.cat.CatFavorManager;
import com.meteorite.unsuspiciousblock.core.cat.CatPassiveAbilities;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintAnimation;
import com.meteorite.unsuspiciousblock.platform.services.ICatEventAdapter;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.animal.Cat;

/** 接入 Fabric 猫族关系事件和 Data Attachment API 的实体追踪同步。 */
@SuppressWarnings("UnstableApiUsage") // Fabric 1.21.1 将附件注册和读写 API 标记为实验性。
public class FabricCatEventAdapter implements ICatEventAdapter {
    private static final AttachmentType<PurrmintAnimation> PURRMINT_ANIMATION = AttachmentRegistry.create(
            PurrmintAnimation.ID, builder -> builder.syncWith(PurrmintAnimation.STREAM_CODEC, AttachmentSyncPredicate.all()));

    @Override
    public PurrmintAnimation purrmintAnimation(Cat cat) {
        return cat.getAttachedOrElse(PURRMINT_ANIMATION, PurrmintAnimation.IDLE);
    }

    @Override
    public void setPurrmintAnimation(Cat cat, PurrmintAnimation animation) {
        cat.setAttached(PURRMINT_ANIMATION, animation);
    }

    @Override
    public void clearPurrmintAnimation(Cat cat) {
        cat.removeAttached(PURRMINT_ANIMATION);
    }

    @Override
    public void registerListeners() {
        // 猫死亡：击杀者总计扣 50；主人非亲手击杀时额外扣 10。
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, damageSource) -> {
            if (entity instanceof Cat cat) {
                ServerPlayer killer = damageSource.getEntity() instanceof ServerPlayer player ? player : null;
                if (killer != null) {
                    CatFavorManager.onKillCat(killer, cat);
                }
                if (cat.getOwner() instanceof ServerPlayer owner
                        && (killer == null || !owner.getUUID().equals(killer.getUUID()))) {
                    CatFavorManager.onOwnCatDeath(owner);
                }
            }
        });

        // 有效猫伤害先扣 5，若同次伤害致死则由死亡入口补足至总计 50。
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof Cat cat
                    && source.getEntity() instanceof ServerPlayer player) {
                CatFavorManager.onHitCat(player, cat);
            }
            return true;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                CatFavorManager.sync(handler.player));

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                CatFavorManager.serverTick(player);
                CatPassiveAbilities.serverTick(player);
            }
        });
    }
}
