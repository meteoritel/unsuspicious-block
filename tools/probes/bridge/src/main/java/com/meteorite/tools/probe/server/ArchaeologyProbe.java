package com.meteorite.tools.probe.server;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableBlockEntityScanState;
import com.meteorite.unsuspiciousblock.core.blockentity.PendingJournalHost;
import com.meteorite.unsuspiciousblock.core.blockentity.PotteryWheelBlockEntity;
import com.meteorite.unsuspiciousblock.core.enchantment.EnchantedBookRoller;
import com.meteorite.unsuspiciousblock.core.journal.tracking.InventoryLootTracking;
import com.meteorite.unsuspiciousblock.core.specimen.SpecimenBoxContents;
import com.meteorite.unsuspiciousblock.core.world.NaturalBoneBlockTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.phys.AABB;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** 实际考古宿主和物品流程的夹具与观察。 */
public final class ArchaeologyProbe {
    private ArchaeologyProbe() {}

    /** 在服务端主线程执行夹具命令，通过结果回调收集成功分支的返回值。 */
    public static int command(MinecraftServer server, String command) {
        var result = new AtomicInteger();
        var source = server.createCommandSourceStack().withSuppressedOutput().withCallback((success, value) -> {
            if (success) {
                result.addAndGet(value);
            }
        });
        server.getCommands().performPrefixedCommand(source, command);
        return result.get();
    }

    /** 清理并同步场景背包，避免 Rhino 在专服反射菜单时解析客户端配方书类型。 */
    public static void clearInventory(ServerPlayer player) {
        player.getInventory().clearContent();
        player.inventoryMenu.broadcastChanges();
    }

    /** 读取刷拭方块的库存、战利品表和待结算记录。 */
    public static String brushState(ServerLevel level, BlockPos pos) {
        var entity = level.getBlockEntity(pos);
        boolean brushable = entity instanceof BrushableBlockEntity;
        var result = new LinkedHashMap<String, Object>();
        result.put("brushable", brushable);
        result.put("block", BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString());
        result.put("pending", brushable && ((PendingJournalHost) entity).unsuspiciousblock$pendingJournal().current() != null);
        var contents = brushable ? (BrushableBlockEntityScanState) entity : null;
        var loot = contents == null ? null : contents.unsuspiciousblock$getLootTableName();
        var stack = contents == null ? ItemStack.EMPTY : contents.unsuspiciousblock$getItem();
        result.put("lootTable", loot == null ? null : loot.toString());
        result.put("item", stack.isEmpty() ? null : itemId(stack));
        return JournalSnapshot.json(result);
    }

    /** 外置追踪在取空时可回收，独立保留物理库存和当前玩家可领取的签名余量。 */
    public static String inventorySnapshot(ServerPlayer player, Container inventory) {
        var items = new LinkedHashMap<String, Integer>();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (!stack.isEmpty()) {
                items.merge(itemId(stack), stack.getCount(), Integer::sum);
            }
        }
        var tracking = InventoryLootTracking.resolve(player, inventory);
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("items", items);
        snapshot.put("generation", tracking == null ? null : tracking.generation());
        snapshot.put("remaining", tracking == null ? null : tracking.remaining());
        return JournalSnapshot.json(snapshot);
    }

    /** 执行真实伤害和菜单取物，读回标本盒内容及菜单失效状态。 */
    public static String consumeBoxTotem(ServerPlayer player, ItemStack box, int slot) {
        player.removeAllEffects();
        player.setAbsorptionAmount(0);
        player.setHealth(player.getMaxHealth());
        player.invulnerableTime = 0;
        player.hurt(player.serverLevel().damageSources().generic(), 1000);
        var menu = player.containerMenu;
        menu.clicked(1, 0, ClickType.QUICK_MOVE, player);
        var contents = SpecimenBoxContents.read(box);
        var inventory = player.getInventory();
        var stone = inventory.countItem(Items.STONE);
        inventory.setItem(slot, new ItemStack(box.getItem()));
        return JournalSnapshot.json(Map.of("alive", player.isAlive(), "consumed", contents.get(0).isEmpty(),
                "moved", contents.get(1).isEmpty() && stone == 1, "invalid", !menu.stillValid(player)));
    }

    /** 经实际菜单点击取出锻造结果，读取附魔与消耗。 */
    public static String takeSmithing(ServerPlayer player, String mode) {
        var menu = player.containerMenu;
        menu.clicked(3, 0, ClickType.valueOf(mode), player);
        var book = menu.getCarried();
        var inventory = player.getInventory();
        for (int index = 0; !book.is(Items.ENCHANTED_BOOK) && index < inventory.getContainerSize(); index++) {
            var stack = inventory.getItem(index);
            if (stack.is(Items.ENCHANTED_BOOK)) book = stack;
        }
        return JournalSnapshot.json(Map.of("enchanted", book.is(Items.ENCHANTED_BOOK)
                && !book.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY).isEmpty(),
                "emptyInputs", !menu.getSlot(0).hasItem() && !menu.getSlot(1).hasItem() && !menu.getSlot(2).hasItem(),
                "pending", EnchantedBookRoller.isPending(menu.getSlot(3).getItem())));
    }

    /** 标记夹具为自然骨块，经游戏交互破坏并观察真实掉落。 */
    public static String breakBone(ServerPlayer player, BlockPos pos, boolean enchanted) {
        var level = player.serverLevel();
        NaturalBoneBlockTracker.markNatural(level, pos);
        var tool = new ItemStack(Items.DIAMOND_PICKAXE);
        if (enchanted) {
            var enchantment = ResourceKey.create(Registries.ENCHANTMENT,
                    ResourceLocation.fromNamespaceAndPath("unsuspiciousblock", "fossil_hunter"));
            tool.enchant(level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(enchantment), 1);
            tool.setDamageValue(tool.getMaxDamage() - 1);
            player.getRandom().setSeed(4096);
        }
        player.getInventory().setItem(0, tool);
        player.getInventory().selected = 0;
        boolean broken = player.gameMode.destroyBlock(pos);
        var drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(-1, 99, 0, 2, 103, 3));
        return JournalSnapshot.json(Map.of("broken", broken && level.getBlockState(pos).isAir(),
                "cleared", !NaturalBoneBlockTracker.isNatural(level, pos), "emptyTool", player.getMainHandItem().isEmpty(),
                "bonus", drops.stream().anyMatch(drop -> drop.getItem().is(Items.BONE))));
    }

    /** 装填陶轮配方并读回正式预览物品。 */
    public static String preparePottery(ServerLevel level, BlockPos pos) {
        var wheel = (PotteryWheelBlockEntity) level.getBlockEntity(pos);
        for (int slot = PotteryWheelBlockEntity.TOP; slot <= PotteryWheelBlockEntity.BOTTOM; slot++) {
            wheel.setItem(slot, new ItemStack(Items.ANGLER_POTTERY_SHERD));
        }
        wheel.setItem(PotteryWheelBlockEntity.CLAY, new ItemStack(Items.CLAY_BALL));
        var water = new ItemStack(Items.POTION);
        water.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.WATER));
        wheel.setItem(PotteryWheelBlockEntity.WATER, water);
        return itemId(PotteryWheelBlockEntity.getPreviewResult(wheel));
    }

    /** 读取同一陶轮的产出、水与黏土槽。 */
    public static String potteryResult(ServerLevel level, BlockPos pos) {
        var wheel = (PotteryWheelBlockEntity) level.getBlockEntity(pos);
        return JournalSnapshot.json(Map.of("output", itemId(wheel.getItem(PotteryWheelBlockEntity.OUTPUT)),
                "water", itemId(wheel.getItem(PotteryWheelBlockEntity.WATER)),
                "clayEmpty", wheel.getItem(PotteryWheelBlockEntity.CLAY).isEmpty()));
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
