package com.meteorite.tools.probe.server;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.block.SealedContents;
import com.meteorite.unsuspiciousblock.core.cat.CatFavorManager;
import com.meteorite.unsuspiciousblock.core.cat.state.CatBondLedger;
import com.meteorite.unsuspiciousblock.core.item.HandOfCatItem;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.item.SuspiciousReaderItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.PotDecorations;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 物品提示巡检使用的服务端样本箱。 */
public final class TooltipProbe {
    private TooltipProbe() {}

    /** 给指定位置的箱子装入样本，经正式菜单打开并返回槽位顺序。 */
    public static String openChest(ServerPlayer player, BlockPos pos) {
        var level = player.serverLevel();
        var state = level.getBlockState(pos);
        var samples = samples(player);
        var chest = ChestBlock.getContainer((ChestBlock) state.getBlock(), state, level, pos, false);
        if (chest == null || samples.size() > chest.getContainerSize()) {
            throw new IllegalStateException("Tooltip chest cannot hold all samples");
        }
        int slot = 0;
        for (var stack : samples.values()) chest.setItem(slot++, stack);
        chest.setChanged();
        player.openMenu(state.getMenuProvider(level, pos));
        return JournalSnapshot.json(Map.of("slots", samples.keySet()));
    }

    /** 通过服务端正式猫族账本设置羁绊与九命状态，由真实 S2C 通道同步给客户端。 */
    public static String setCatState(ServerPlayer player, int bond, int lives, boolean established) {
        CatFavorManager.apply(player, CatBondLedger.Event.RESET);
        if (established) {
            CatFavorManager.apply(player, CatBondLedger.Event.ESTABLISH_RELATIONSHIP);
            if (bond > 0) {
                CatFavorManager.apply(player, new CatBondLedger.SetBond(bond));
            }
            for (int i = 0; i < lives && CatFavorManager.getNineLivesCount(player) < lives; i++) {
                CatFavorManager.apply(player, CatBondLedger.Event.MESSENGER_GIFT);
            }
        }
        CatFavorManager.sync(player);
        var view = CatFavorManager.view(player);
        return JournalSnapshot.json(Map.of(
                "bond", view.getCatBond(),
                "lives", view.getNineLivesCount(),
                "relationship", view.isRelationshipEstablished()));
    }

    private static Map<String, ItemStack> samples(ServerPlayer player) {
        var samples = new LinkedHashMap<String, ItemStack>();
        samples.put("unsuspicious_sand_empty", new ItemStack(ModItems.UNSUSPICIOUS_SAND));
        samples.put("unsuspicious_sand_sealed", sealed(player, ModItems.UNSUSPICIOUS_SAND, new ItemStack(Items.DIAMOND, 3)));
        samples.put("unsuspicious_gravel_empty", new ItemStack(ModItems.UNSUSPICIOUS_GRAVEL));
        samples.put("unsuspicious_gravel_sealed", sealed(player, ModItems.UNSUSPICIOUS_GRAVEL, new ItemStack(ModItems.ANCIENT_COIN, 2)));
        samples.put("pottery_wheel", new ItemStack(ModItems.POTTERY_WHEEL));
        samples.put("unfired_decorated_pot_empty", new ItemStack(ModItems.UNFIRED_DECORATED_POT));
        samples.put("unfired_decorated_pot_patterned", potWith(Items.ANGLER_POTTERY_SHERD, Items.ARMS_UP_POTTERY_SHERD, Items.BLADE_POTTERY_SHERD, Items.BRICK));
        samples.put("unfired_decorated_sherd_empty", new ItemStack(ModItems.UNFIRED_DECORATED_SHERD));
        samples.put("unfired_decorated_sherd_patterned", sherdWith(Items.HEART_POTTERY_SHERD));
        samples.put("archaeology_journal", new ItemStack(ModItems.ARCHAEOLOGY_JOURNAL));
        samples.put("suspicious_reader_full", readerWith(0, 512));
        samples.put("suspicious_reader_low", readerWith(3, 100));
        samples.put("archaeological_shovel", new ItemStack(ModItems.ARCHAEOLOGICAL_SHOVEL));
        samples.put("copper_pan", new ItemStack(ModItems.COPPER_PAN));
        samples.put("gold_pan", new ItemStack(ModItems.GOLD_PAN));
        samples.put("obsidian_pan", new ItemStack(ModItems.OBSIDIAN_PAN));
        samples.put("specimen_box_empty", new ItemStack(ModItems.SPECIMEN_BOX));
        samples.put("specimen_box_filled", filledBox());
        samples.put("ancient_coin", new ItemStack(ModItems.ANCIENT_COIN));
        samples.put("lost_page", new ItemStack(ModItems.LOST_PAGE));
        samples.put("base_page", new ItemStack(ModItems.BASE_PAGE));
        samples.put("spark_dust", new ItemStack(ModItems.SPARK_DUST));
        samples.put("rewind_dust", new ItemStack(ModItems.REWIND_DUST));
        samples.put("eye_of_cat", new ItemStack(ModItems.EYE_OF_CAT));
        samples.put("hand_of_cat_unbound", new ItemStack(ModItems.HAND_OF_CAT));
        samples.put("hand_of_cat_self", selfToken(player));
        samples.put("hand_of_cat_other", foreignToken());
        samples.put("purrmint", new ItemStack(ModItems.PURRMINT));
        samples.put("purrmint_seeds", new ItemStack(ModItems.PURRMINT_SEEDS));
        samples.put("purrmint_sprig", new ItemStack(ModItems.PURRMINT_SPRIG));
        return samples;
    }

    private static ItemStack sealed(ServerPlayer player, Item block, ItemStack inner) {
        var stack = new ItemStack(block);
        SealedContents.seal(stack, inner);
        SealedContents.recordCrafter(stack, player);
        return stack;
    }

    private static ItemStack potWith(Item back, Item left, Item right, Item front) {
        var stack = new ItemStack(ModItems.UNFIRED_DECORATED_POT);
        stack.set(DataComponents.POT_DECORATIONS, new PotDecorations(Optional.of(back), Optional.of(left),
                Optional.of(right), Optional.of(front)));
        return stack;
    }

    private static ItemStack sherdWith(Item pattern) {
        var stack = new ItemStack(ModItems.UNFIRED_DECORATED_SHERD);
        stack.set(DataComponents.POT_DECORATIONS, new PotDecorations(Optional.of(pattern), Optional.empty(),
                Optional.empty(), Optional.empty()));
        return stack;
    }

    private static ItemStack filledBox() {
        var stack = new ItemStack(ModItems.SPECIMEN_BOX);
        stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(
                new ItemStack(ModItems.EYE_OF_CAT), new ItemStack(Items.TOTEM_OF_UNDYING), new ItemStack(ModItems.ANCIENT_COIN, 4))));
        return stack;
    }

    private static ItemStack readerWith(int level, int energy) {
        var stack = new ItemStack(ModItems.SUSPICIOUS_READER);
        SuspiciousReaderItem.setScanLevel(stack, level);
        SuspiciousReaderItem.setEnergy(stack, energy);
        return stack;
    }

    private static ItemStack selfToken(ServerPlayer player) {
        var stack = new ItemStack(ModItems.HAND_OF_CAT);
        HandOfCatItem.bindTo(stack, player);
        return stack;
    }

    private static ItemStack foreignToken() {
        var stack = new ItemStack(ModItems.HAND_OF_CAT);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            tag.putString("owner_uuid", new UUID(0, 3).toString());
            tag.putString("owner_name", "Alex");
        });
        return stack;
    }
}
