package com.meteorite.unsuspiciousblock.core.block;

import com.meteorite.unsuspiciousblock.core.blockentity.ModBlockEntities;
import com.meteorite.unsuspiciousblock.core.blockentity.UnfiredDecoratedPotBlockEntity;
import com.meteorite.unsuspiciousblock.core.blockentity.UnfiredDecoratedPotBlockEntity.FiringState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;

/** 陶罐坯体沿用原版陶罐的朝向和含水规则，烧制阶段决定外观与亮度。 */
public class UnfiredDecoratedPotBlock extends Block implements EntityBlock, SimpleWaterloggedBlock {
    public static final int WET = 0;
    public static final int DRY = 1;
    public static final int HOT = 2;
    public static final IntegerProperty FIRING_STAGE = IntegerProperty.create("firing_stage", WET, HOT);
    private static final VoxelShape SHAPE = Block.box(1, 0, 1, 15, 16, 15);

    public UnfiredDecoratedPotBlock(Properties properties) {
        super(properties.lightLevel(state -> state.getValue(FIRING_STAGE) == HOT ? 6 : 0));
        registerDefaultState(stateDefinition.any().setValue(HORIZONTAL_FACING, Direction.NORTH)
                .setValue(WATERLOGGED, false).setValue(FIRING_STAGE, WET));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(HORIZONTAL_FACING, WATERLOGGED, FIRING_STAGE);
    }

    @Override
    public @NotNull BlockState getStateForPlacement(BlockPlaceContext context) {
        FluidState fluid = context.getLevel().getFluidState(context.getClickedPos());
        return defaultBlockState().setValue(HORIZONTAL_FACING, context.getHorizontalDirection())
                .setValue(WATERLOGGED, fluid.getType() == Fluids.WATER);
    }

    @Override
    protected @NotNull BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(HORIZONTAL_FACING, rotation.rotate(state.getValue(HORIZONTAL_FACING)));
    }

    @Override
    protected @NotNull BlockState mirror(@NotNull BlockState state, @NotNull Mirror mirror) {
        return rotate(state, mirror.getRotation(state.getValue(HORIZONTAL_FACING)));
    }

    @Override
    protected @NotNull VoxelShape getShape(@NotNull BlockState state, @NotNull BlockGetter level,
                                          @NotNull BlockPos pos, @NotNull CollisionContext context) {
        return SHAPE;
    }

    @Override
    protected @NotNull FluidState getFluidState(BlockState state) {
        return state.getValue(WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    @Override
    protected @NotNull BlockState updateShape(BlockState state, @NotNull Direction direction,
                                              @NotNull BlockState neighbor, @NotNull LevelAccessor level,
                                              @NotNull BlockPos pos, @NotNull BlockPos neighborPos) {
        if (state.getValue(WATERLOGGED)) {
            level.scheduleTick(pos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
        }
        return super.updateShape(state, direction, neighbor, level, pos, neighborPos);
    }

    @Override
    protected void neighborChanged(@NotNull BlockState state, @NotNull Level level, @NotNull BlockPos pos,
                                   @NotNull Block neighborBlock, @NotNull BlockPos neighborPos, boolean movedByPiston) {
        super.neighborChanged(state, level, pos, neighborBlock, neighborPos, movedByPiston);
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof UnfiredDecoratedPotBlockEntity pot) {
            pot.markEnvironmentDirty();
        }
    }

    @Override
    public @NotNull BlockEntity newBlockEntity(@NotNull BlockPos pos, @NotNull BlockState state) {
        return new UnfiredDecoratedPotBlockEntity(pos, state);
    }

    @Override
    public @Nullable <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            @NotNull Level level, @NotNull BlockState state, @NotNull BlockEntityType<T> type) {
        if (!(level instanceof ServerLevel server) || type != ModBlockEntities.UNFIRED_DECORATED_POT.get()) return null;
        return (world, pos, current, entity) ->
                ((UnfiredDecoratedPotBlockEntity) entity).serverTick(server, pos, current);
    }

    @Override
    public void setPlacedBy(@NotNull Level level, @NotNull BlockPos pos, @NotNull BlockState state,
                            @Nullable LivingEntity placer, @NotNull ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.getBlockEntity(pos) instanceof UnfiredDecoratedPotBlockEntity pot) {
            pot.setFromItem(stack);
        }
    }

    @Override
    public void animateTick(BlockState state, @NotNull Level level, @NotNull BlockPos pos, @NotNull RandomSource random) {
        int stage = state.getValue(FIRING_STAGE);
        if (stage == WET || UnfiredDecoratedPotBlockEntity.environment(level, pos, state) != FiringState.FIRING) return;

        double x = pos.getX() + 0.5;
        double y = pos.getY() + 1.25;
        double z = pos.getZ() + 0.5;
        if (stage == DRY) {
            if (random.nextInt(4) == 0) level.addParticle(ParticleTypes.POOF, x, y, z, 0, 0.04, 0);
            return;
        }
        level.addParticle(ParticleTypes.SMOKE, x, y, z, 0, 0.06, 0);
        if (random.nextInt(3) == 0) {
            Direction side = Direction.Plane.HORIZONTAL.getRandomDirection(random);
            level.addParticle(ParticleTypes.FLAME, x + side.getStepX() * 0.46, pos.getY() + 0.15,
                    z + side.getStepZ() * 0.46, 0, 0.04, 0);
        }
        if (random.nextInt(6) == 0) {
            level.playLocalSound(x, y, z, SoundEvents.CAMPFIRE_CRACKLE, SoundSource.BLOCKS, 0.35F, 0.7F, false);
        }
    }

    @Override
    protected @NotNull List<ItemStack> getDrops(@NotNull BlockState state, @NotNull LootParams.Builder params) {
        if (params.getOptionalParameter(LootContextParams.BLOCK_ENTITY)
                instanceof UnfiredDecoratedPotBlockEntity pot) {
            return List.of(pot.getPotAsItem());
        }
        return super.getDrops(state, params);
    }
}
