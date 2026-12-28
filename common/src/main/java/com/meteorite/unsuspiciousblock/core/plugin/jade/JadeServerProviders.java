package com.meteorite.unsuspiciousblock.core.plugin.jade;

import com.meteorite.unsuspiciousblock.core.block.SealedContentsDisplay;
import com.meteorite.unsuspiciousblock.core.blockentity.SuspiciousBlockTargets;
import com.meteorite.unsuspiciousblock.core.blockentity.UnfiredDecoratedPotBlockEntity;
import com.meteorite.unsuspiciousblock.core.blockentity.UnfiredDecoratedPotBlockEntity.FiringState;
import com.meteorite.unsuspiciousblock.core.blockentity.UnsuspiciousBlockEntity;
import com.meteorite.unsuspiciousblock.core.entity.ShimmerEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BrushableBlock;
import snownee.jade.api.BlockAccessor;
import snownee.jade.api.EntityAccessor;
import snownee.jade.api.IServerDataProvider;
import snownee.jade.api.IWailaCommonRegistration;

import java.util.Locale;

import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.POT_FIRING_ID;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.SCANNED_LOOT_ID;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.SEALED_CONTENTS_ID;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.SHIMMER_STATUS_ID;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.TAG_CRAFTER_NAME;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.TAG_FIRING_PROGRESS;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.TAG_FIRING_STATE;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.TAG_SCANNED_LOOT_ITEM;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.TAG_SCANNED_LOOT_PRESENT;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.TAG_SEALED_ITEM;
import static com.meteorite.unsuspiciousblock.core.plugin.jade.JadeData.TAG_SHIMMER_DEADLINE;

/** Jade 服务端按准星目标提供扫描内容、封存内容、陶罐烧制状态与淘洗点计时。 */
public final class JadeServerProviders {
    private JadeServerProviders() {
    }

    /** 在 Jade 公共注册相位安装数据提供者。 */
    public static void register(IWailaCommonRegistration registration) {
        registration.registerBlockDataProvider(ScannedLootServerDataProvider.INSTANCE, BrushableBlock.class);
        registration.registerBlockDataProvider(SealedContentsServerDataProvider.INSTANCE, UnsuspiciousBlockEntity.class);
        registration.registerBlockDataProvider(PotFiringProvider.INSTANCE, UnfiredDecoratedPotBlockEntity.class);
        registration.registerEntityDataProvider(ShimmerStatusServerProvider.INSTANCE, ShimmerEntity.class);
    }

    enum ScannedLootServerDataProvider implements IServerDataProvider<BlockAccessor> {
        INSTANCE;

        @Override
        public void appendServerData(CompoundTag data, BlockAccessor accessor) {
            if (!(accessor.getPlayer() instanceof ServerPlayer player)) {
                return;
            }
            ItemStack preview = SuspiciousBlockTargets.getScannedPreview(player, accessor.getBlockEntity());
            if (preview == null) {
                return;
            }
            data.putBoolean(TAG_SCANNED_LOOT_PRESENT, true);
            if (!preview.isEmpty()) {
                data.put(TAG_SCANNED_LOOT_ITEM,
                        accessor.encodeAsNbt(ItemStack.OPTIONAL_STREAM_CODEC, preview));
            }
        }

        @Override
        public ResourceLocation getUid() {
            return SCANNED_LOOT_ID;
        }
    }

    enum PotFiringProvider implements IServerDataProvider<BlockAccessor> {
        INSTANCE;

        @Override
        public void appendServerData(CompoundTag data, BlockAccessor accessor) {
            if (!(accessor.getBlockEntity() instanceof UnfiredDecoratedPotBlockEntity pot)) return;
            FiringState state = pot.firingState();
            float progress = pot.firingProgress();
            data.putString(TAG_FIRING_STATE, state.name().toLowerCase(Locale.ROOT));
            if (state == FiringState.FIRING || progress > 0F) {
                data.putFloat(TAG_FIRING_PROGRESS, progress);
            }
        }

        @Override
        public ResourceLocation getUid() {
            return POT_FIRING_ID;
        }
    }

    enum ShimmerStatusServerProvider implements IServerDataProvider<EntityAccessor> {
        INSTANCE;

        @Override
        public void appendServerData(CompoundTag data, EntityAccessor accessor) {
            if (accessor.getEntity() instanceof ShimmerEntity shimmer) {
                shimmer.getNextTimedChangeAt().ifPresent(deadline -> data.putLong(TAG_SHIMMER_DEADLINE, deadline));
            }
        }

        @Override
        public ResourceLocation getUid() {
            return SHIMMER_STATUS_ID;
        }
    }

    enum SealedContentsServerDataProvider implements IServerDataProvider<BlockAccessor> {
        INSTANCE;

        @Override
        public void appendServerData(CompoundTag data, BlockAccessor accessor) {
            if (!(accessor.getBlockEntity() instanceof UnsuspiciousBlockEntity blockEntity)) {
                return;
            }

            ItemStack sealedItem = blockEntity.unsuspiciousblock$getItem().copy();
            data.put(TAG_SEALED_ITEM,
                    accessor.encodeAsNbt(ItemStack.OPTIONAL_STREAM_CODEC, sealedItem));

            blockEntity.getCrafter()
                    .map(SealedContentsDisplay::displayCrafterName)
                    .ifPresent(name -> data.putString(TAG_CRAFTER_NAME, name));
        }

        @Override
        public ResourceLocation getUid() {
            return SEALED_CONTENTS_ID;
        }
    }
}
