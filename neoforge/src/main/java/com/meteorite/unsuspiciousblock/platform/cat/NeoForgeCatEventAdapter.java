package com.meteorite.unsuspiciousblock.platform.cat;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.cat.CatFavorManager;
import com.meteorite.unsuspiciousblock.core.cat.CatPassiveAbilities;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintAnimation;
import com.meteorite.unsuspiciousblock.platform.services.ICatEventAdapter;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.animal.Cat;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent.FarmlandTrampleEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/** 接入 NeoForge 猫族关系事件和 Data Attachments 的实体追踪同步。 */
public class NeoForgeCatEventAdapter implements ICatEventAdapter {
    public static final DeferredRegister<AttachmentType<?>> ATTACHMENT_TYPES =
            DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES, Constants.MOD_ID);
    private static final DeferredHolder<AttachmentType<?>, AttachmentType<PurrmintAnimation>> PURRMINT_ANIMATION =
            ATTACHMENT_TYPES.register(PurrmintAnimation.ID.getPath(), () ->
                    AttachmentType.builder(() -> PurrmintAnimation.IDLE).sync(PurrmintAnimation.STREAM_CODEC).build());

    @Override
    public PurrmintAnimation purrmintAnimation(Cat cat) {
        return cat.getExistingData(PURRMINT_ANIMATION).orElse(PurrmintAnimation.IDLE);
    }

    @Override
    public void setPurrmintAnimation(Cat cat, PurrmintAnimation animation) {
        cat.setData(PURRMINT_ANIMATION, animation);
    }

    @Override
    public void clearPurrmintAnimation(Cat cat) {
        cat.removeData(PURRMINT_ANIMATION);
    }

    @Override
    public void registerListeners() {
        NeoForge.EVENT_BUS.register(this);
    }

    // 猫死亡：击杀者总计扣 50；主人非亲手击杀时额外扣 10。
    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof Cat cat) {
            ServerPlayer killer = event.getSource().getEntity() instanceof ServerPlayer player ? player : null;
            if (killer != null) {
                CatFavorManager.onKillCat(killer, cat);
            }
            if (cat.getOwner() instanceof ServerPlayer owner
                    && (killer == null || !owner.getUUID().equals(killer.getUUID()))) {
                CatFavorManager.onOwnCatDeath(owner);
            }
        }
    }

    // 有效猫伤害先扣 5，若同次伤害致死则由死亡入口补足至总计 50。
    @SubscribeEvent
    public void onIncomingDamage(LivingIncomingDamageEvent event) {
        if (event.getEntity() instanceof Cat cat
                && event.getSource().getEntity() instanceof ServerPlayer player) {
            CatFavorManager.onHitCat(player, cat);
        }
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            CatFavorManager.sync(player);
        }
    }

    @SubscribeEvent
    public void onPlayerTick(PlayerTickEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            CatFavorManager.serverTick(player);
            CatPassiveAbilities.serverTick(player);
        }
    }

    /** 取消轻步玩家的耕地退化。摔落处理仍由原版执行。 */
    @SubscribeEvent
    public void onFarmlandTrample(FarmlandTrampleEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && CatPassiveAbilities.hasLightStep(player)) {
            event.setCanceled(true);
        }
    }
}
