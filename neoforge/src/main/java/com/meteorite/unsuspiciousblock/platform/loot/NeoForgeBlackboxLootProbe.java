package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Slot;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.EntityType;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootProbeAttachmentAccess;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 在当前 NeoForge 资源代内复用无装备的隔离假人。 */
public final class NeoForgeBlackboxLootProbe {
    private static final GameProfile PROFILE = new GameProfile(
            UUID.fromString("0d8c62cf-380c-4a21-8344-b6ee53da3a79"), "[USBLootProbe]");
    private static final Set<LootContextParam<?>> SUPPORTED = Set.of(LootContextParams.ORIGIN, LootContextParams.TOOL,
            LootContextParams.BLOCK_STATE, LootContextParams.THIS_ENTITY, LootContextParams.ATTACKING_ENTITY);

    private NeoForgeBlackboxLootProbe() {}

    /** 将专用假人的构造坐标绑定到本次已加载的试抽原点。 */
    public static @Nullable BlockPos constructionOrigin(ServerLevel level, GameProfile profile) {
        return profile == PROFILE ? BlackboxLootScope.origin(level) : null;
    }

    static Optional<List<ItemStack>> apply(IGlobalLootModifier modifier, BlackboxLootTrial trial) {
        var site = trial.site();
        if (!site.loaded()) return Optional.empty();
        var host = trial.host();
        for (var parameter : host.parameters().getRequired()) {
            if (!SUPPORTED.contains(parameter) || host.fact(parameter) != LootHost.Fact.PRESENT) return Optional.empty();
        }
        if (host.fact(LootContextParams.THIS_ENTITY) == LootHost.Fact.PRESENT
                && host.actor() != LootHost.Actor.PLAYER && host.actor() != LootHost.Actor.FISHING_HOOK) {
            return Optional.empty();
        }
        var session = trial.session();
        var context = session.context(() -> createContext(trial));
        session.calls().begin(new Slot(trial.table(), trial.query(), trial.modifier()), context);
        var result = BlackboxLootScope.apply(trial,
                () -> modifier.apply(session.items(), context));
        return Optional.of(result);
    }

    private static LootContext createContext(BlackboxLootTrial trial) {
        var site = trial.site();
        var level = site.level();
        var host = trial.host();
        var profile = trial.profile();
        var builder = new LootParams.Builder(level).withLuck(profile.luck());
        if (host.origin()) {
            builder.withParameter(LootContextParams.ORIGIN, site.origin());
        }
        if (host.tool()) {
            builder.withParameter(LootContextParams.TOOL, profile.tool().copy());
        }
        if (host.fact(LootContextParams.BLOCK_STATE) == LootHost.Fact.PRESENT) {
            builder.withParameter(LootContextParams.BLOCK_STATE, profile.blockState());
        }

        boolean entity = host.fact(LootContextParams.THIS_ENTITY) == LootHost.Fact.PRESENT;
        boolean attacker = host.fact(LootContextParams.ATTACKING_ENTITY) == LootHost.Fact.PRESENT;
        if (entity || attacker) {
            var player = (ProbePlayer) trial.session().actor(() ->
                    BlackboxLootScope.construct(site, () -> new ProbePlayer(level)));
            player.prepare(site.origin());
            if (entity && host.actor() == LootHost.Actor.FISHING_HOOK) {
                var hook = new FishingHook(EntityType.FISHING_BOBBER, level);
                hook.setOwner(player);
                hook.moveTo(site.origin(), 0, 0);
                builder.withParameter(LootContextParams.THIS_ENTITY, hook);
            } else if (entity) {
                builder.withParameter(LootContextParams.THIS_ENTITY, player);
            }
            if (attacker) {
                builder.withParameter(LootContextParams.ATTACKING_ENTITY, player);
            }
        }
        var params = builder.create(host.parameters());
        return new LootContext.Builder(params)
                .withOptionalRandomSource(trial.random())
                .withQueriedLootTableId(trial.query())
                .create(Optional.empty());
    }

    private static final class ProbePlayer extends FakePlayer {
        private ProbePlayer(ServerLevel level) {
            super(level, PROFILE);
        }

        @Override
        public @NotNull BlockPos adjustSpawnLocation(@NotNull ServerLevel level, @NotNull BlockPos pos) {
            return pos;
        }

        private void prepare(Vec3 origin) {
            getInventory().clearContent();
            getInventory().selected = 0;
            getEnderChestInventory().clearContent();
            var attachments = ((LootProbeAttachmentAccess) (FakePlayer) this).unsuspiciousblock$attachments();
            if (attachments != null) attachments.clear();
            var data = getPersistentData();
            List.copyOf(data.getAllKeys()).forEach(data::remove);
            containerMenu = inventoryMenu;
            containerMenu.setCarried(ItemStack.EMPTY);
            removeAllEffects();
            setAbsorptionAmount(0);
            setHealth(getMaxHealth());
            clearFire();
            setAirSupply(getMaxAirSupply());
            foodData = new FoodData();
            experienceLevel = 0;
            totalExperience = 0;
            experienceProgress = 0;
            fishing = null;
            setDeltaMovement(Vec3.ZERO);
            moveTo(origin, 0, 0);
        }
    }
}
