package com.meteorite.unsuspiciousblock.core.blockentity;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.block.UnfiredDecoratedPotBlock;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.PotDecorations;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.NotNull;

import static com.meteorite.unsuspiciousblock.core.block.UnfiredDecoratedPotBlock.FIRING_STAGE;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;

/** 持久化陶罐四面纹饰和烧制进度，在原位置完成成型。 */
public class UnfiredDecoratedPotBlockEntity extends BlockEntity {
    public static final TagKey<Block> HEAT_SOURCES = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "pottery_heat_sources"));
    public static final int FIRING_SECONDS = 30;
    public static final int FIRING_TICKS = FIRING_SECONDS * SharedConstants.TICKS_PER_SECOND;
    private static final int CHECK_INTERVAL = SharedConstants.TICKS_PER_SECOND / 2;
    private static final int NO_HEAT_DECAY_INTERVAL = 4;
    private static final int WATER_COOLING_STEP = 3;
    private static final int STEAM_INTERVAL = SharedConstants.TICKS_PER_SECOND / 4;
    private static final int HISS_INTERVAL = SharedConstants.TICKS_PER_SECOND;
    private static final int DUST_COUNT = 12;
    private static final Direction[] NEIGHBORS = Direction.values();
    private static final String TAG_PROGRESS = "FiringProgress";
    private static final String TAG_DECORATIONS = "Decorations";

    /** 水和雨优先触发迅速冷却且阻断升温，干燥时由下方热源决定继续烧制或缓慢回退。 */
    public enum FiringState { FIRING, COOLING, NO_HEAT }

    private PotDecorations decorations = PotDecorations.EMPTY;
    private int firingProgress;
    private FiringState firingState = FiringState.NO_HEAT;
    private int ticksUntilCheck;

    public UnfiredDecoratedPotBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.UNFIRED_DECORATED_POT.get(), pos, state);
    }

    /** 放置时按组件原有顺序记录四面纹饰。 */
    public void setFromItem(ItemStack stack) {
        this.decorations = stack.getOrDefault(DataComponents.POT_DECORATIONS, PotDecorations.EMPTY);
        setChanged();
    }

    /** 取回坯件时保留纹饰，进度仅属于世界中的陶罐。 */
    public ItemStack getPotAsItem() {
        ItemStack result = new ItemStack(ModItems.UNFIRED_DECORATED_POT);
        result.set(DataComponents.POT_DECORATIONS, decorations);
        return result;
    }

    /** 返回最近一次环境采样的结果。 */
    public FiringState firingState() {
        return firingState;
    }

    /** 返回已完成的烧制比例，供准星提示按需读取。 */
    public float firingProgress() {
        return (float) firingProgress / FIRING_TICKS;
    }

    /** 邻近方块状态变化后，在下一刻立即重新采样环境。 */
    public void markEnvironmentDirty() {
        ticksUntilCheck = 0;
    }

    /** 服务端采样与客户端随机动画使用相同的热源及冷却条件。 */
    public static FiringState environment(Level level, BlockPos pos, BlockState state) {
        if (state.getValue(WATERLOGGED) || level.isRainingAt(pos.above())) return FiringState.COOLING;
        var neighbor = new BlockPos.MutableBlockPos();
        for (Direction direction : NEIGHBORS) {
            if (level.getFluidState(neighbor.setWithOffset(pos, direction)).is(FluidTags.WATER)) {
                return FiringState.COOLING;
            }
        }
        BlockState heat = level.getBlockState(pos.below());
        return heat.is(HEAT_SOURCES) && (!heat.hasProperty(LIT) || heat.getValue(LIT))
                ? FiringState.FIRING : FiringState.NO_HEAT;
    }

    /** 低频采样环境，邻近或含水变化及成型前立即复核，跨阶段时才刷新方块外观。 */
    public void serverTick(ServerLevel level, BlockPos pos, BlockState state) {
        boolean aboutToFinish = firingState == FiringState.FIRING && firingProgress >= FIRING_TICKS - 1;
        boolean newlyWaterlogged = state.getValue(WATERLOGGED) && firingState != FiringState.COOLING;
        if (--ticksUntilCheck <= 0 || aboutToFinish || newlyWaterlogged) {
            firingState = environment(level, pos, state);
            ticksUntilCheck = CHECK_INTERVAL;
        }
        switch (firingState) {
            case NO_HEAT -> {
                if (firingProgress == 0 || level.getGameTime() % NO_HEAT_DECAY_INTERVAL != 0) return;
                firingProgress--;
            }
            case COOLING -> {
                if (firingProgress == 0) return;
                cool(level, pos);
                firingProgress = Math.max(0, firingProgress - WATER_COOLING_STEP);
            }
            case FIRING -> {
                if (++firingProgress >= FIRING_TICKS) {
                    finishFiring(level, pos, state);
                    return;
                }
            }
        }

        // 进度只需随区块存盘，无需触发比较器更新。
        level.blockEntityChanged(pos);
        int stage = stageForProgress();
        if (state.getValue(FIRING_STAGE) != stage) {
            level.setBlock(pos, state.setValue(FIRING_STAGE, stage), Block.UPDATE_CLIENTS);
        }
    }

    private int stageForProgress() {
        int percent = firingProgress * 100 / FIRING_TICKS;
        if (percent >= 66) return UnfiredDecoratedPotBlock.HOT;
        if (percent >= 33) return UnfiredDecoratedPotBlock.DRY;
        return UnfiredDecoratedPotBlock.WET;
    }

    private static void cool(ServerLevel level, BlockPos pos) {
        long time = level.getGameTime();
        if (time % STEAM_INTERVAL == 0) {
            level.sendParticles(ParticleTypes.POOF, pos.getX() + 0.5, pos.getY() + 0.85, pos.getZ() + 0.5,
                    3, 0.35, 0.25, 0.35, 0.025);
        }
        if (time % HISS_INTERVAL == 0) {
            level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.2F, 1.1F);
        }
    }

    private void finishFiring(ServerLevel level, BlockPos pos, BlockState state) {
        BlockState fired = Blocks.DECORATED_POT.defaultBlockState()
                .setValue(HORIZONTAL_FACING, state.getValue(HORIZONTAL_FACING))
                .setValue(WATERLOGGED, state.getValue(WATERLOGGED));
        if (!level.setBlock(pos, fired, Block.UPDATE_ALL)
                || !(level.getBlockEntity(pos) instanceof DecoratedPotBlockEntity pot)) return;
        pot.setFromItem(DecoratedPotBlockEntity.createDecoratedPotItem(decorations));
        pot.setChanged();
        level.playSound(null, pos, SoundEvents.DECORATED_POT_PLACE, SoundSource.BLOCKS, 1.0F, 1.1F);
        level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.15F, 1.5F);
        for (int i = 0; i < DUST_COUNT; i++) {
            double angle = 2 * Math.PI * i / DUST_COUNT;
            level.sendParticles(ParticleTypes.POOF, pos.getX() + 0.5 + Math.cos(angle) * 0.6,
                    pos.getY() + 0.35, pos.getZ() + 0.5 + Math.sin(angle) * 0.6, 1, 0, 0, 0, 0.03);
        }
    }

    @Override
    protected void saveAdditional(@NotNull CompoundTag tag, HolderLookup.@NotNull Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put(TAG_DECORATIONS, decorations.save(new CompoundTag()));
        tag.putInt(TAG_PROGRESS, firingProgress);
    }

    @Override
    protected void loadAdditional(@NotNull CompoundTag tag, HolderLookup.@NotNull Provider registries) {
        super.loadAdditional(tag, registries);
        decorations = PotDecorations.load(tag.getCompound(TAG_DECORATIONS));
        firingProgress = Mth.clamp(tag.getInt(TAG_PROGRESS), 0, FIRING_TICKS - 1);
        ticksUntilCheck = 0;
    }
}
