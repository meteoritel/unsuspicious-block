package com.meteorite.unsuspiciousblock.platform.plugin.curio;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import java.util.List;
import java.util.Optional;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.platform.services.IAccessoryHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import top.theillusivec4.curios.api.CuriosApi;

import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * 仅在 Curios 已安装时加载的 NeoForge 饰品栏查询实现。
 */
public final class CuriosAccessoryHelper implements IAccessoryHelper {
    public CuriosAccessoryHelper() {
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
        if (!EquipmentRequirement.CURIOS.equals(provider)) {
            return Optional.empty();
        }
        try {
            return CuriosApi.getCuriosInventory(player).map(inventory -> {
                var matches = inventory.findCurios(stack -> !stack.isEmpty()
                        && item.equals(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                return matches.stream().map(match -> {
                    var slot = match.slotContext();
                    return WornSlot.capture(slot.identifier() + "/" + slot.index(), match.stack());
                }).toList();
            });
        } catch (RuntimeException | LinkageError failure) {
            Constants.LOG.debug(Constants.LOG_TAG + "Curios functional slots unavailable", failure);
            return Optional.empty();
        }
    }

    @Override
    public Equipped presence(String provider, Player player, ResourceLocation item) {
        if (!EquipmentRequirement.CURIOS.equals(provider)) {
            return Equipped.UNAVAILABLE;
        }
        try {
            var inventory = CuriosApi.getCuriosInventory(player);
            if (inventory.isEmpty()) {
                return Equipped.UNAVAILABLE;
            }
            for (var group : inventory.get().getCurios().values()) {
                var stacks = group.getStacks();
                for (int index = 0; index < stacks.getSlots(); index++) {
                    var stack = stacks.getStackInSlot(index);
                    if (!stack.isEmpty() && item.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()))) {
                        return Equipped.PRESENT;
                    }
                }
            }
            return Equipped.ABSENT;
        } catch (RuntimeException | LinkageError failure) {
            Constants.LOG.debug(Constants.LOG_TAG + "Curios regular slots unavailable", failure);
            return Equipped.UNAVAILABLE;
        }
    }

    @Override
    public Stream<ItemStack> streamEquippedStacks(Player player) {
        return CuriosApi.getCuriosInventory(player)
                .map(handler -> {
                    var equipped = handler.getEquippedCurios();
                    return IntStream.range(0, equipped.getSlots())
                            .mapToObj(equipped::getStackInSlot);
                })
                .orElse(Stream.empty());
    }
}
