package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootProbeAttachmentAccess;
import com.mojang.authlib.GameProfile;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 在当前 NeoForge 资源代内复用无装备的隔离假人。 */
public final class NeoForgeBlackboxLootProbe {
    private static final GameProfile PROFILE = new GameProfile(
            UUID.fromString("0d8c62cf-380c-4a21-8344-b6ee53da3a79"), "[USBLootProbe]");
    private static final LootContextParamSet PARAMETERS = LootContextParamSet.builder()
            .required(LootContextParams.ORIGIN)
            .required(LootContextParams.THIS_ENTITY)
            .required(LootContextParams.TOOL)
            .build();

    private final Map<ServerLevel, ProbePlayer> players = new HashMap<>();

    /** 将专用假人的构造坐标绑定到本次已加载的试抽原点。 */
    public static @Nullable BlockPos constructionOrigin(ServerLevel level, GameProfile profile) {
        return profile == PROFILE ? BlackboxLootScope.origin(level) : null;
    }

    Optional<List<ItemStack>> apply(IGlobalLootModifier modifier, BlackboxLootTrial trial) {
        var site = trial.site();
        if (!site.loaded()) return Optional.empty();
        var level = site.level();
        var player = players.computeIfAbsent(level,
                world -> BlackboxLootScope.run(site, null, () -> new ProbePlayer(world)));
        player.prepare(site.origin());
        var params = new LootParams.Builder(level)
                .withParameter(LootContextParams.ORIGIN, site.origin())
                .withParameter(LootContextParams.THIS_ENTITY, player)
                .withParameter(LootContextParams.TOOL, trial.tool().copy())
                .withLuck(trial.luck())
                .create(PARAMETERS);
        var context = new LootContext.Builder(params)
                .withOptionalRandomSource(RandomSource.create(trial.seed()))
                .withQueriedLootTableId(trial.query())
                .create(Optional.empty());
        var copy = new ObjectArrayList<ItemStack>(trial.input().size());
        for (var stack : trial.input()) copy.add(stack.copy());
        var result = BlackboxLootScope.run(site, site.biome(trial.draw()), () -> modifier.apply(copy, context));
        return Optional.of(result.stream().map(ItemStack::copy).toList());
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
