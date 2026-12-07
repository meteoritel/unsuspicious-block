package com.meteorite.tools.probe.server;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.cat.CatFavorAction;
import com.meteorite.unsuspiciousblock.core.cat.CatFavorManager;
import com.meteorite.unsuspiciousblock.core.cat.HandOfCatBinding;
import com.meteorite.unsuspiciousblock.core.cat.merchant.MerchantCatSpawnData;
import com.meteorite.unsuspiciousblock.core.cat.merchant.MerchantCatTradeManager;
import com.meteorite.unsuspiciousblock.core.cat.state.CatBondLedger;
import com.meteorite.unsuspiciousblock.core.cat.state.CatBondLedger.Behavior;
import com.meteorite.unsuspiciousblock.core.cat.state.CatBondLedger.Event;
import com.meteorite.unsuspiciousblock.core.cat.state.CatBondLedger.Mutation;
import com.meteorite.unsuspiciousblock.core.cat.state.CatBondLedger.SetBond;
import com.meteorite.unsuspiciousblock.core.cat.state.CatFavorState;
import com.meteorite.unsuspiciousblock.core.item.HandOfCatItem;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.specimen.SpecimenBoxContents;
import com.meteorite.unsuspiciousblock.core.entity.ModEntities;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerLedger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 猫族账本和实际玩家绑定的服务端观察与夹具。 */
public final class CatProbe {
    private CatProbe() {}

    /** 执行猫族账本的固定事件序列并返回每一步的读回。 */
    public static String ledger() {
        var cat = new UUID(0, 1);
        var other = new UUID(0, 2);
        var state = new CatFavorState();
        var rows = new LinkedHashMap<String, List<?>>();
        var feed = new Behavior(CatFavorAction.FEED_CAT, null);
        var hit = new Behavior(CatFavorAction.HIT_CAT, cat);
        var kill = new Behavior(CatFavorAction.KILL_CAT, cat);
        record(rows, state, "unrelated", feed, 0);
        record(rows, state, "establish", Event.ESTABLISH_RELATIONSHIP, 0);
        record(rows, state, "feed", feed, 0);
        record(rows, state, "cooldown", feed, 11999);
        record(rows, state, "boundary", feed, 12000);
        CatBondLedger.apply(state, new SetBond(19), 12001);
        record(rows, state, "stage", new Behavior(CatFavorAction.SIT_ON_BLOCK, null), 12001);
        CatBondLedger.apply(state, new SetBond(100), 12002);
        record(rows, state, "initial-life", Event.GRANT_INITIAL_LIFE, 12002);
        for (int i = 0; i < 8; i++) CatBondLedger.apply(state, Event.MESSENGER_GIFT, 12003 + i);
        record(rows, state, "life-cap", Event.MESSENGER_GIFT, 12012);
        record(rows, state, "hit", hit, 20000);
        record(rows, state, "fatal-hit", kill, 20000);
        CatBondLedger.apply(state, new SetBond(100), 20001);
        record(rows, state, "no-second-initial-life", Event.GRANT_INITIAL_LIFE, 20001);
        CatBondLedger.apply(state, hit, 30000);
        record(rows, state, "other-cat", new Behavior(CatFavorAction.KILL_CAT, other), 30000);
        CatBondLedger.apply(state, new SetBond(100), 40000);
        CatBondLedger.apply(state, hit, 40000);
        record(rows, state, "other-tick", kill, 40001);
        var restored = new CatFavorState();
        restored.readFrom(state.toTag());
        rows.put("restored", List.of(restored.getCatBond(), restored.getNineLivesCount(), restored.isRelationshipEstablished(),
                restored.isInitialBestFriendLifeGranted(), restored.canTrigger(CatFavorAction.FEED_CAT, 23999),
                restored.canTrigger(CatFavorAction.FEED_CAT, 24000)));
        return JournalSnapshot.json(rows);
    }

    private static void record(Map<String, List<?>> rows, CatFavorState state, String name, Mutation mutation, long tick) {
        var change = CatBondLedger.apply(state, mutation, tick);
        rows.put(name, List.of(change.bond(), change.lives(), change.relationship(), change.stage().toString(), change.applied()));
    }

    /** 安装绑定夹具并返回当前状态。 */
    public static String prepareBinding(ServerPlayer player, boolean foreign) {
        var token = new ItemStack(ModItems.HAND_OF_CAT);
        if (foreign) {
            CustomData.update(DataComponents.CUSTOM_DATA, token, tag -> {
                tag.putString("owner_uuid", new UUID(0, 3).toString());
                tag.putString("owner_name", "ProbeOther");
            });
        }
        var box = new ItemStack(ModItems.SPECIMEN_BOX);
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(token)));
        var inventory = player.getInventory();
        inventory.clearContent();
        inventory.setItem(0, box);
        if (!foreign) inventory.setItem(1, new ItemStack(ModItems.HAND_OF_CAT));
        return binding(player);
    }

    /** 读取标本盒内的凭证和玩家的绑定状态。 */
    public static String binding(ServerPlayer player) {
        var inventory = player.getInventory();
        var token = SpecimenBoxContents.read(inventory.getItem(0)).getFirst();
        return JournalSnapshot.json(Map.of("owned", HandOfCatBinding.hasOwned(player),
                "relationship", CatFavorManager.view(player).isRelationshipEstablished(),
                "boxedOwner", HandOfCatItem.getOwnerUuid(token).map(UUID::toString).orElse(""),
                "extraBound", HandOfCatItem.isBound(inventory.getItem(1)),
                "tick", player.serverLevel().getServer().getTickCount()));
    }

    /** 读取真实玩家的羁绊、命数和预留槽位中的凭证。 */
    public static String journey(ServerPlayer player) {
        var favor = CatFavorManager.view(player);
        return JournalSnapshot.json(Map.of("bond", favor.getCatBond(), "lives", favor.getNineLivesCount(),
                "relationship", favor.isRelationshipEstablished(), "owned", HandOfCatBinding.hasOwned(player),
                "tokenOwner", String.valueOf(HandOfCatItem.getOwnerUuid(player.getInventory().getItem(2)).orElse(null)),
                "tick", player.serverLevel().getServer().getTickCount()));
    }
    /** 加入真实商猫、记录出勤再卸载实体，读取存档中的占位。 */
    public static String prepareMerchant(ServerLevel level) {
        var merchant = ModEntities.MERCHANT_CAT.get().create(level);
        if (merchant == null) throw new IllegalStateException("Cannot create merchant fixture");
        merchant.moveTo(0.5, 101, 0.5, 0, 0);
        merchant.activateDuty(12);
        var data = MerchantCatSpawnData.get(level);
        boolean spawned = level.addFreshEntity(merchant);
        if (spawned) data.recordSuccess(merchant);
        merchant.setRemoved(RemovalReason.UNLOADED_TO_CHUNK);
        return JournalSnapshot.json(Map.of("spawned", spawned, "unloaded", level.getEntity(merchant.getUUID()) == null,
                "occupied", data.hasActiveMerchant(level)));
    }

    /** 查询真实商猫占位在卸载或到期后的状态。 */
    public static boolean merchantOccupied(ServerLevel level) {
        return MerchantCatSpawnData.get(level).hasActiveMerchant(level);
    }

    /** 按固定种子读取当前实际交易表中的产出。 */
    public static String tradeOffers(ServerLevel level) {
        var offers = MerchantCatTradeManager.createOffers(level, RandomSource.create(1234), 100);
        return JournalSnapshot.json(offers.stream().map(offer -> BuiltInRegistries.ITEM.getKey(offer.getResult().getItem()).toString())
                .sorted().toList());
    }

    /** 读回旧存档迁移后的商猫和淘洗点到期时间。 */
    public static String legacyState(ServerLevel level, String shimmerId) {
        var merchant = MerchantCatSpawnData.get(level);
        boolean occupied = merchant.hasActiveMerchant(level);
        var data = merchant.save(new CompoundTag(), level.registryAccess());
        return JournalSnapshot.json(Map.of("occupied", occupied, "merchantDeadline", data.getLong("active_until"),
                "shimmerDeadline", ShimmerLedger.of(level).expirationOf(UUID.fromString(shimmerId), -1),
                "time", level.getGameTime()));
    }
}
