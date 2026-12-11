package com.meteorite.tools.probe.server;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.cat.CatFavorManager;
import com.meteorite.unsuspiciousblock.core.cat.HandOfCatBinding;
import com.meteorite.unsuspiciousblock.core.cat.merchant.MerchantCatSpawnData;
import com.meteorite.unsuspiciousblock.core.cat.merchant.MerchantCatTradeManager;
import com.meteorite.unsuspiciousblock.core.entity.ModEntities;
import com.meteorite.unsuspiciousblock.core.item.HandOfCatItem;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerLedger;
import com.meteorite.unsuspiciousblock.core.specimen.SpecimenBoxContents;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 猫族实际玩家绑定、商猫和旧档迁移的服务端观察与夹具。 */
public final class CatProbe {
    private CatProbe() {}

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
