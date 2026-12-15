package com.meteorite.unsuspiciousblock.platform.plugin.trinket;

import net.minecraft.core.registries.BuiltInRegistries;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import net.minecraft.resources.ResourceLocation;
import java.util.List;
import java.util.Optional;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.platform.services.IAccessoryHelper;
import dev.emi.trinkets.api.TrinketsApi;
import net.minecraft.util.Tuple;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.stream.Stream;

/**
 * 仅在 Trinkets 已安装时加载的 Fabric 饰品栏查询实现。
 */
public final class TrinketsAccessoryHelper implements IAccessoryHelper {
    public TrinketsAccessoryHelper() {
    }

    @Override
    public boolean isJournalEquipped(Player player) {
        return isPresent(player, ModItems.ARCHAEOLOGY_JOURNAL);
    }

    @Override
    public boolean isPresent(Player player, Item item) {
        return item != null && streamEquippedStacks(player).anyMatch(stack -> stack.getItem() == item);
    }

    @Override
    public Optional<List<WornSlot>> wornSlots(String provider, Player player, ResourceLocation item) {
        if (!EquipmentRequirement.TRINKETS.equals(provider)) {
            return Optional.empty();
        }
        try {
            return TrinketsApi.getTrinketComponent(player).map(component -> {
                var matches = component.getEquipped(stack -> !stack.isEmpty()
                        && item.equals(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                return matches.stream().map(match -> WornSlot.capture(match.getA().getId(), match.getB())).toList();
            });
        } catch (RuntimeException | LinkageError failure) {
            Constants.LOG.debug(Constants.LOG_TAG + "Trinkets functional slots unavailable", failure);
            return Optional.empty();
        }
    }

    @Override
    public Equipped presence(String provider, Player player, ResourceLocation item) {
        // Trinkets 收缩容量后移出多余物品，当前库存即全部常规槽。
        return equipped(provider, player, item);
    }

    @Override
    public Stream<ItemStack> streamEquippedStacks(Player player) {
        return TrinketsApi.getTrinketComponent(player)
                .map(component -> component.getAllEquipped().stream().map(Tuple::getB))
                .orElse(Stream.empty());
    }
}
