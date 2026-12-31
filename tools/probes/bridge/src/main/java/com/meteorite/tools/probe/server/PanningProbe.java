package com.meteorite.tools.probe.server;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.entity.ModEntities;
import com.meteorite.unsuspiciousblock.core.entity.ShimmerEntity;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.item.PanItem;
import com.meteorite.unsuspiciousblock.core.pan.PanningSession;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerLedger;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerLedger.Source;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerPlacement;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerSpawnService;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerSpawnService.SpawnTrigger;
import com.meteorite.unsuspiciousblock.core.pan.variant.ShimmerVariants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 服务端淘洗交互和生成账本探针。 */
public final class PanningProbe {
    private static final BlockPos EXPIRY_POS = new BlockPos(11, 100, 8);

    private PanningProbe() {}

    /** 装备铜淘洗盘并在玩家前方创建目标，供实际使用输入驱动。 */
    public static Entity prepare(ServerPlayer player, boolean water) {
        var target = spawnTarget(player.serverLevel(), water, new BlockPos(0, 100, 1));
        player.releaseUsingItem();
        player.getInventory().clearContent();
        player.getInventory().selected = 0;
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.COPPER_PAN));
        player.inventoryMenu.broadcastChanges();
        return target;
    }

    /** 在交互夹具旁边增加可切换的目标。 */
    public static Entity secondTarget(ServerPlayer player) {
        return spawnTarget(player.serverLevel(), true, new BlockPos(1, 100, 1));
    }

    private static Entity spawnTarget(ServerLevel level, boolean water, BlockPos pos) {
        var target = (water ? ModEntities.SHIMMER.get() : ModEntities.GLIMMER.get()).create(level);
        if (target == null) throw new IllegalStateException("Cannot create panning target");
        target.initializeAt(pos, false, 1_000_000);
        if (!level.addFreshEntity(target)) throw new IllegalStateException("Cannot add panning target");
        return target;
    }

    /** 读取实际玩家的瞄准、使用进度和夹具余量，第二个目标允许为空。 */
    public static String state(ServerPlayer player, Entity target, Entity second) {
        var session = PanningSession.of(player);
        var aimedAt = PanItem.findTargetedShimmer(player);
        var tool = player.getMainHandItem();
        var values = new LinkedHashMap<String, Object>();
        values.put("target", target.getStringUUID());
        values.put("remaining", ((ShimmerEntity) target).getPanRemaining());
        values.put("damage", tool.getDamageValue());
        values.put("using", player.isUsingItem());
        values.put("targeted", aimedAt == target);
        values.put("targetingSecond", second != null && aimedAt == second);
        values.put("secondRemaining", second == null ? null : ((ShimmerEntity) second).getPanRemaining());
        values.put("session", session == null ? null : Map.of("target", session.target().getStringUUID(),
                "duration", session.duration(), "startedAt", Long.toString(session.startedAt())));
        values.put("tick", player.serverLevel().getServer().getTickCount());
        values.put("gameTime", Long.toString(player.level().getGameTime()));
        values.put("duration", tool.getUseDuration(player));
        return JournalSnapshot.json(values);
    }

    /** 执行真实生成和再生操作，并留下到期条目供后续轮询。 */
    public static String generation(ServerLevel level) {
        var variant = ShimmerVariants.WATER;
        var ledger = ShimmerLedger.of(level);
        var chunk = new ChunkPos(0, 0);
        var center = new BlockPos(3, 100, 8);
        var blocked = new BlockPos(4, 100, 8);
        var nearest = new BlockPos(5, 100, 8);
        var far = new BlockPos(8, 100, 8);
        BlockPos seam = null;
        // 传入中性谓词，不将预期 X=15 坐标编码进筛选条件，由采样器自主定位区块接缝水面。
        for (int seed = 0; seed < 32 && seam == null; seed++) {
            seam = ShimmerPlacement.wanderForSurface(level, RandomSource.create(seed), chunk, variant, 101,
                    pos -> true);
        }
        for (var pos : List.of(center, blocked, nearest, far)) {
            level.setBlock(pos, Blocks.WATER.defaultBlockState(), 2);
        }
        var natural = ShimmerSpawnService.spawnShimmer(level, center, variant, SpawnTrigger.MANUAL);
        var occupied = ShimmerSpawnService.spawnShimmer(level, blocked, variant, SpawnTrigger.WORLDGEN);
        if (natural == null || occupied == null) throw new IllegalStateException("Cannot add generation fixtures");
        long now = level.getGameTime();
        ledger.startHarvestCooldown(center, now, 100);
        int naturalBefore = ledger.countNatural(variant.id());
        int specialBefore = ledger.countSpecial(variant.id());
        ShimmerSpawnService.tryRegenerateAfterHarvest(level, natural, 0);
        boolean zeroChance = ledger.countSpecial(variant.id()) != specialBefore;
        ShimmerSpawnService.tryRegenerateAfterHarvest(level, natural, 1);
        var rewards = level.getEntitiesOfClass(ShimmerEntity.class, new AABB(0, 99, 0, 12, 102, 14),
                entity -> entity.getSpawnSource() == Source.SPECIAL);
        var reward = rewards.isEmpty() ? null : rewards.getLast();
        int specialAfter = ledger.countSpecial(variant.id());
        if (reward != null) ShimmerSpawnService.tryRegenerateAfterHarvest(level, reward, 1);
        boolean naturalUnchanged = ledger.countNatural(variant.id()) == naturalBefore;
        var expired = UUID.randomUUID();
        ledger.register(expired, EXPIRY_POS, Source.NATURAL, variant.id(), now + 3);
        var result = new LinkedHashMap<String, Object>();
        result.put("edge", seam == null ? null : seam.getX());
        result.put("regenerated", specialAfter == specialBefore + 1);
        result.put("nearest", reward != null && reward.getAnchorPos().equals(nearest));
        result.put("specialRegistered", reward != null && ledger.isOccupied(reward.getAnchorPos()));
        result.put("naturalUnchanged", naturalUnchanged);
        result.put("cooldownActive", ledger.isCoolingDown(chunk, now));
        result.put("chained", ledger.countSpecial(variant.id()) != specialAfter);
        result.put("zeroChance", zeroChance);
        result.put("expiry", expired.toString());
        return JournalSnapshot.json(result);
    }

    /** 登记自然淘洗点的短期条目，返回供到期轮询使用的标识和计数。 */
    public static String ledgerDeadline(ServerLevel level) {
        var ledger = ShimmerLedger.of(level);
        var variant = ShimmerVariants.WATER_ID;
        var uuid = UUID.randomUUID();
        int baseline = ledger.countNatural(variant);
        ledger.register(uuid, new BlockPos(100, 100, 100), Source.NATURAL, variant, level.getGameTime() + 4);
        return JournalSnapshot.json(Map.of("id", uuid.toString(), "baseline", baseline,
                "registered", ledger.countNatural(variant) == baseline + 1));
    }

    /** 查询到期条目与自然淘洗点计数是否已恢复。 */
    public static boolean ledgerExpired(ServerLevel level, String id, int baseline) {
        var ledger = ShimmerLedger.of(level);
        return ledger.isExpired(UUID.fromString(id)) && ledger.countNatural(ShimmerVariants.WATER_ID) == baseline;
    }

    /** 读回旧存档迁移后的淘洗点到期时间。 */
    public static String legacyState(ServerLevel level, String shimmerId) {
        return JournalSnapshot.json(Map.of("shimmerDeadline", ShimmerLedger.of(level).expirationOf(UUID.fromString(shimmerId), -1),
                "time", level.getGameTime()));
    }

    /** 读取生成夹具留下的到期记录。 */
    public static String expiry(ServerLevel level, String id) {
        var ledger = ShimmerLedger.of(level);
        return JournalSnapshot.json(Map.of("occupied", ledger.isOccupied(EXPIRY_POS),
                "marked", ledger.isExpired(UUID.fromString(id))));
    }
}
