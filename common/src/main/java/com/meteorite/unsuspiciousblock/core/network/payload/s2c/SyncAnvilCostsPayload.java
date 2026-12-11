package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.inventory.anvil.AnvilCosts;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;

/** 同步当前铁砧的费用快照，空快照撤销该菜单的报价。 */
public record SyncAnvilCostsPayload(int containerId, Optional<Quote> quote) implements CustomPacketPayload {
    public static final Type<SyncAnvilCostsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_anvil_costs"));

    private static final StreamCodec<RegistryFriendlyByteBuf, AnvilCosts> COSTS_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, AnvilCosts::total,
            ByteBufCodecs.VAR_LONG, AnvilCosts::priorWork,
            ByteBufCodecs.VAR_INT, AnvilCosts::rename,
            ByteBufCodecs.VAR_INT, AnvilCosts::repair,
            ByteBufCodecs.VAR_INT, AnvilCosts::enchantments,
            AnvilCosts::new
    );

    private static final StreamCodec<RegistryFriendlyByteBuf, Quote> QUOTE_CODEC = StreamCodec.composite(
            ItemStack.OPTIONAL_STREAM_CODEC, Quote::left,
            ItemStack.OPTIONAL_STREAM_CODEC, Quote::right,
            ItemStack.OPTIONAL_STREAM_CODEC, Quote::result,
            COSTS_CODEC, Quote::costs,
            Quote::new
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncAnvilCostsPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, SyncAnvilCostsPayload::containerId,
            ByteBufCodecs.optional(QUOTE_CODEC), SyncAnvilCostsPayload::quote,
            SyncAnvilCostsPayload::new
    );

    /** 费用及其对应的槽位快照，匹配包含数量与完整组件。 */
    public record Quote(ItemStack left, ItemStack right, ItemStack result, AnvilCosts costs) {
        /** 确认菜单当前展示的是生成该报价的输入与结果。 */
        public boolean matchesSlots(AnvilMenu menu) {
            return ItemStack.matches(result, menu.getSlot(AnvilMenu.RESULT_SLOT).getItem())
                    && ItemStack.matches(left, menu.getSlot(AnvilMenu.INPUT_SLOT).getItem())
                    && ItemStack.matches(right, menu.getSlot(AnvilMenu.ADDITIONAL_SLOT).getItem());
        }
    }

    @Override
    public @NotNull Type<SyncAnvilCostsPayload> type() {
        return TYPE;
    }
}
