package com.meteorite.unsuspiciousblock.core.block;

import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.world.aura.BlockAuras;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 成熟咕噜荆芥，可作为独立植株放置、装入原版花盆，或在耕地上用剪刀采剪花枝。 */
public class PurrmintBlock extends BushBlock {
    public static final MapCodec<PurrmintBlock> CODEC = simpleCodec(PurrmintBlock::new);
    private static final int SHEARED_REVERT_AGE = 1;
    private static final int MIN_SPRIG_DROP = 1;
    private static final int MAX_SPRIG_DROP = 3;
    private static final int SPRIG_DROP_RANGE = MAX_SPRIG_DROP - MIN_SPRIG_DROP + 1;
    private static final float RUB_SPRIG_CHANCE = 0.05F;
    private static final float SHEAR_SOUND_VOLUME = 1.0F;
    private static final float SHEAR_SOUND_PITCH = 1.0F;
    private static final VoxelShape SHAPE = Block.box(1.0, 0.0, 1.0, 15.0, 15.0, 15.0);

    public PurrmintBlock(Properties properties) {
        super(properties);
    }

    @Override
    public @NotNull MapCodec<PurrmintBlock> codec() {
        return CODEC;
    }

    @Override
    protected @NotNull ItemInteractionResult useItemOn(@NotNull ItemStack stack, @NotNull BlockState state,
                                                       @NotNull Level level, @NotNull BlockPos pos,
                                                       @NotNull Player player, @NotNull InteractionHand hand,
                                                       @NotNull BlockHitResult hitResult) {
        if (!isShearTool(stack)) {
            return super.useItemOn(stack, state, level, pos, player, hand, hitResult);
        }
        // 以目标幼苗状态的存活条件作为耕地判定的唯一事实源，避免退化到非耕地后瞬间破坏
        BlockState revertedState = createRevertedCropState();
        if (!revertedState.canSurvive(level, pos)) {
            return super.useItemOn(stack, state, level, pos, player, hand, hitResult);
        }
        if (level.isClientSide) {
            return ItemInteractionResult.sidedSuccess(true);
        }
        shearMaturePlant(level, pos, player, revertedState);
        stack.hurtAndBreak(1, player, LivingEntity.getSlotForHand(hand));
        player.awardStat(Stats.ITEM_USED.get(stack.getItem()));
        return ItemInteractionResult.sidedSuccess(false);
    }

    /**
     * 供发射器剪刀行为调用的采剪入口：当目标格为位于耕地上的成熟咕噜荆芥时，
     * 弹出花枝并退化为生长阶段 1 的幼苗。
     *
     * @param level 目标维度服务端世界
     * @param pos   发射器前方方块坐标
     * @return 成功完成采剪时返回 {@code true}
     */
    public static boolean tryShearByDispenser(ServerLevel level, BlockPos pos) {
        if (!level.getBlockState(pos).is(ModBlocks.PURRMINT.get())) {
            return false;
        }
        BlockState revertedState = createRevertedCropState();
        if (!revertedState.canSurvive(level, pos)) {
            return false;
        }
        shearMaturePlant(level, pos, null, revertedState);
        return true;
    }

    /** 每轮蹭叶结束时仅对耕地上的成熟植株掷一次掉落，保留植株与光环。 */
    public static void tryDropSprigAfterRub(ServerLevel level, BlockPos pos) {
        if (level.getBlockState(pos).is(ModBlocks.PURRMINT.get())
                && createRevertedCropState().canSurvive(level, pos)
                && level.random.nextFloat() < RUB_SPRIG_CHANCE) {
            popResource(level, pos, new ItemStack(ModItems.PURRMINT_SPRIG));
        }
    }

    /**
     * 判断工具是否为剪刀或兼容原版/平台剪刀机制的第三方工具。
     *
     * @param stack 玩家手持物品栈
     * @return 可用于修剪成熟咕噜荆芥时返回 {@code true}
     */
    public static boolean isShearTool(ItemStack stack) {
        return !stack.isEmpty() && (stack.is(Items.SHEARS)
                || stack.getItem() instanceof ShearsItem
                || stack.is(ModItems.COMMON_SHEAR_TOOLS)
                || Services.PLATFORM.canShearBlock(stack));
    }

    private static BlockState createRevertedCropState() {
        return ModBlocks.PURRMINT_CROP.get().defaultBlockState()
                .setValue(PurrmintCropBlock.AGE, SHEARED_REVERT_AGE);
    }

    private static void shearMaturePlant(Level level, BlockPos pos, @Nullable Player player,
                                         BlockState revertedState) {
        int dropCount = MIN_SPRIG_DROP + level.random.nextInt(SPRIG_DROP_RANGE);
        popResource(level, pos, new ItemStack(ModItems.PURRMINT_SPRIG, dropCount));
        // 使用 UPDATE_ALL 同步客户端并通知邻近方块；onRemove 会同步注销该位置的光环源
        level.setBlock(pos, revertedState, Block.UPDATE_ALL);
        level.playSound(null, pos, SoundEvents.GROWING_PLANT_CROP, SoundSource.BLOCKS,
                SHEAR_SOUND_VOLUME, SHEAR_SOUND_PITCH);
        level.gameEvent(player, GameEvent.SHEAR, pos);
    }

    @Override
    protected void onPlace(@NotNull BlockState state, @NotNull Level level, @NotNull BlockPos pos,
                           @NotNull BlockState previous, boolean isMoving) {
        super.onPlace(state, level, pos, previous, isMoving);
        BlockAuras.updateSource(level, pos, state);
    }

    @Override
    protected void onRemove(@NotNull BlockState state, @NotNull Level level, @NotNull BlockPos pos,
                            @NotNull BlockState replacement, boolean isMoving) {
        super.onRemove(state, level, pos, replacement, isMoving);
        BlockAuras.updateSource(level, pos, replacement);
    }

    @Override
    protected @NotNull VoxelShape getShape(@NotNull BlockState state, @NotNull BlockGetter level,
                                          @NotNull BlockPos pos, @NotNull CollisionContext context) {
        Vec3 offset = state.getOffset(level, pos);
        return SHAPE.move(offset.x, offset.y, offset.z);
    }
}
