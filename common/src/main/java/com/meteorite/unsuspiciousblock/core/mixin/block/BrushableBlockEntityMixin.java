package com.meteorite.unsuspiciousblock.core.mixin.block;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.meteorite.unsuspiciousblock.core.block.UnsuspiciousBlockInteractions;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableBlockEntityScanState;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableTracking;
import com.meteorite.unsuspiciousblock.core.blockentity.ScanIdentity;
import com.meteorite.unsuspiciousblock.core.blockentity.BlockEntitySync;
import com.meteorite.unsuspiciousblock.core.blockentity.PendingJournalHost;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableLootDropHelper;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableLootDropHelper.BrushStroke;
import com.meteorite.unsuspiciousblock.core.journal.tracking.PendingJournal;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture.CaptureHandle;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.LootSettlementTarget;
import com.meteorite.unsuspiciousblock.core.loottable.injection.ArchaeologyLootInjectors;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Objects;
import java.util.function.Supplier;


/**
 * 为可疑方块补充扫描状态、战利品表状态与考古笔记追踪。
 */
@Mixin(BrushableBlockEntity.class)
public abstract class BrushableBlockEntityMixin implements PendingJournalHost, BrushableBlockEntityScanState {
    @Shadow
    @Nullable
    private ResourceKey<LootTable> lootTable;

    @Shadow
    private ItemStack item;

    // 刷拭命中方向——原版 dropContent 依据此字段计算物品弹出位置
    @Shadow
    @Nullable
    private Direction hitDirection;

    @Unique
    private final BrushableTracking unsuspiciousblock$tracking = new BrushableTracking(this::unsuspiciousblock$syncBlockEntity);

    @Unique
    private boolean unsuspiciousblock$lootTableParsedThisCall;

    // ========== 刷拭上下文字段 ========== //
    @Unique
    private boolean unsuspiciousblock$brushContext;

    @Unique
    private long unsuspiciousblock$brushGameTime = -1L;

    @Unique
    private long unsuspiciousblock$brushDayTime = -1L;

    // HEAD 阶段扫描玩家双手缓存"正在使用的刷子"，供精掘翻倍查询附魔等级
    @Unique
    private ItemStack unsuspiciousblock$brushTool = ItemStack.EMPTY;

    // Mixin 运行时实例实际就是 BrushableBlockEntity，这里集中封装为 BlockEntity 访问，避免散落重复强转。
    @Unique
    @SuppressWarnings("DataFlowIssue")
    private BlockEntity unsuspiciousblock$asBlockEntity() {
        return (BlockEntity) (Object) this;
    }

    // 将状态变化同步回方块实体并通知区块更新
    @Unique
    private void unsuspiciousblock$syncBlockEntity() {
        BlockEntity blockEntity = this.unsuspiciousblock$asBlockEntity();
        BlockEntitySync.markChanged(blockEntity,
                level -> level.getBlockState(blockEntity.getBlockPos()));
    }

    @Override
    public ScanIdentity unsuspiciousblock$scanIdentity() {
        return this.unsuspiciousblock$tracking.scan();
    }

    @Override
    public void unsuspiciousblock$onScanCleared() {
        this.unsuspiciousblock$tracking.pending().discard();
    }

    // ========== 战利品表状态接口实现 ========== //
    // 返回当前缓存的战利品表名称
    @Override
    @Nullable
    public ResourceLocation unsuspiciousblock$getLootTableName() {
        return this.unsuspiciousblock$tracking.table();
    }


    // 返回当前缓存的战利品
    @Override
    public ItemStack unsuspiciousblock$getItem() {
        return this.item;
    }

    @Override
    public Extraction unsuspiciousblock$takeScannedLoot(ServerPlayer player) {
        if (!unsuspiciousblock$isScanner(player.getUUID()) || item.isEmpty()) return Extraction.EMPTY;
        ItemStack extracted = item;
        this.item = ItemStack.EMPTY;
        unsuspiciousblock$markBlockEntityChanged();
        return new Extraction(extracted, null);
    }

    // ========== 日志追踪接口实现 ========== //
    @Override
    public PendingJournal unsuspiciousblock$pendingJournal() {
        return this.unsuspiciousblock$tracking.pending();
    }

    // 解析战利品表并返回生成的物品——委托给原版 unpackLootTable
    @Override
    public ItemStack unsuspiciousblock$resolveAndGetLoot(Player player) {
        ((BrushableBlockEntity) (Object) this).unpackLootTable(player);
        return this.item.copy();
    }

    // 标记方块实体已变更并同步到客户端
    @Override
    public void unsuspiciousblock$markBlockEntityChanged() {
        this.unsuspiciousblock$syncBlockEntity();
    }

    // ========== Mixin 注入 ========== //
    // 在刷拭开始时记录本次刷拭与时间信息，并缓存实际使用的刷子
    @Inject(method = "brush", at = @At("HEAD"))
    private void unsuspiciousblock$onBrushStart(long gameTime, Player player, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        this.unsuspiciousblock$brushContext = true;
        this.unsuspiciousblock$brushGameTime = gameTime;
        this.unsuspiciousblock$brushDayTime = player.level().getDayTime();
        // brush() 签名不携带 ItemStack，此处扫描双手确定实际使用的刷子：
        // 主手优先——原版 BrushItem.useOn 用 context.getItemInHand() 调用 brush()，
        // 若玩家副手持刷，主手为空或非刷子时，使用副手刷子
        ItemStack mainHand = player.getMainHandItem();
        if (UnsuspiciousBlockInteractions.isBrush(mainHand)) {
            this.unsuspiciousblock$brushTool = mainHand;
        } else {
            ItemStack offHand = player.getOffhandItem();
            this.unsuspiciousblock$brushTool = UnsuspiciousBlockInteractions.isBrush(offHand)
                    ? offHand : ItemStack.EMPTY;
        }
    }

    // 在刷拭结束时清理本次刷拭信息
    @Inject(method = "brush", at = @At("TAIL"))
    private void unsuspiciousblock$onBrushEnd(long gameTime, Player player, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        this.unsuspiciousblock$brushContext = false;
        this.unsuspiciousblock$brushGameTime = -1L;
        this.unsuspiciousblock$brushDayTime = -1L;
        this.unsuspiciousblock$brushTool = ItemStack.EMPTY;
    }

    @Inject(method = "dropContent", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/block/entity/BrushableBlockEntity;unpackLootTable(Lnet/minecraft/world/entity/player/Player;)V"))
    private void unsuspiciousblock$prepareBrushDrop(Player player, CallbackInfo ci,
            @Share("brushOrigin") LocalRef<ItemStack> originRef,
            @Share("brushExtraCount") LocalIntRef extraCount) {
        // 仅在服务端、且有战利品表、且物品非空时走完整精掘+日志流程
        if (this.unsuspiciousblock$tracking.table() == null
                || !(player instanceof ServerPlayer sp)
                || this.item.isEmpty()) {
            return;
        }

        BrushableLootDropHelper.DropContext ctx = this.unsuspiciousblock$dropContext(sp);

        ItemStack origin = item.copy();
        originRef.set(origin);
        var result = BrushableLootDropHelper.rollBrushItemDrop(ctx.stroke(), item);
        item = result.rolledItem();
        for (ItemStack extra : BrushableLootDropHelper.spawnExtraDrops(ctx.stroke(), result.extraDrops())) {
            if (ItemStack.isSameItemSameComponents(origin, extra)) {
                extraCount.set(extraCount.get() + extra.getCount());
            }
        }
    }

    @WrapOperation(method = "dropContent", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean unsuspiciousblock$settleBrushDrop(Level level, Entity entity, Operation<Boolean> original,
            @Local(argsOnly = true) Player player,
            @Share("brushOrigin") LocalRef<ItemStack> originRef,
            @Share("brushExtraCount") LocalIntRef extraCount) {
        boolean spawned = original.call(level, entity);
        ItemStack origin = originRef.get();
        if (origin != null && player instanceof ServerPlayer serverPlayer) {
            ItemStack main = ((ItemEntity) entity).getItem();
            int mainCount = spawned && ItemStack.isSameItemSameComponents(origin, main) ? main.getCount() : 0;
            BrushableLootDropHelper.settleJournal(unsuspiciousblock$dropContext(serverPlayer),
                    origin, mainCount + extraCount.get());
        }
        return spawned;
    }

    @Unique
    private BrushableLootDropHelper.DropContext unsuspiciousblock$dropContext(ServerPlayer player) {
        BlockPos pos = this.unsuspiciousblock$asBlockEntity().getBlockPos();
        return new BrushableLootDropHelper.DropContext(
                new BrushStroke(player, pos, this.hitDirection, this.unsuspiciousblock$brushTool),
                this.unsuspiciousblock$brushGameTime, this.unsuspiciousblock$brushDayTime,
                this.unsuspiciousblock$tracking.table(), this.unsuspiciousblock$tracking.pending());
    }

    // 在方块实体保存附加数据时写入扫描与战利品表状态
    @Inject(method = "saveAdditional", at = @At("TAIL"))
    private void unsuspiciousblock$saveExtraData(CompoundTag tag, HolderLookup.Provider registries, CallbackInfo ci) {
        this.unsuspiciousblock$tracking.write(tag);
    }

    // 在方块实体读取附加数据时恢复扫描与战利品表状态
    @Inject(method = "loadAdditional", at = @At("TAIL"))
    private void unsuspiciousblock$loadExtraData(CompoundTag tag, HolderLookup.Provider registries, CallbackInfo ci) {
        this.unsuspiciousblock$tracking.read(tag);
    }

    // 在同步更新包时附带扫描与战利品表状态
    @Inject(method = "getUpdateTag", at = @At("RETURN"))
    private void unsuspiciousblock$appendExtraDataToUpdateTag(HolderLookup.Provider registries, CallbackInfoReturnable<CompoundTag> cir) {
        this.unsuspiciousblock$tracking.write(cir.getReturnValue());
    }

    // 在战利品表解析前捕获本次可疑方块使用的表标识与追踪上下文
    @Inject(method = "unpackLootTable", at = @At("HEAD"))
    private void unsuspiciousblock$captureLootTableName(Player player, CallbackInfo ci,
                                                        @Share("lootSession") LocalRef<CaptureHandle> lootSession) {
        lootSession.set(null);
        this.unsuspiciousblock$lootTableParsedThisCall = false;
        Level level = this.unsuspiciousblock$asBlockEntity().getLevel();
        if (this.lootTable == null || level == null || level.isClientSide() || level.getServer() == null) {
            return;
        }

        this.unsuspiciousblock$tracking.recordResolved(this.lootTable.location());
        this.unsuspiciousblock$lootTableParsedThisCall = true;
        // 扫描只在领取阶段登记，刷扫在根表抽取时登记。
        if (player instanceof ServerPlayer sp && level instanceof ServerLevel serverLevel) {
            long gameTime = this.unsuspiciousblock$brushContext && this.unsuspiciousblock$brushGameTime >= 0L
                    ? this.unsuspiciousblock$brushGameTime
                    : serverLevel.getGameTime();
            long dayTime = this.unsuspiciousblock$brushContext && this.unsuspiciousblock$brushDayTime >= 0L
                    ? this.unsuspiciousblock$brushDayTime
                    : serverLevel.getDayTime();
            BlockEntity blockEntity = this.unsuspiciousblock$asBlockEntity();
            BlockPos pos = blockEntity.getBlockPos();
            ResourceLocation sourceBlockId = BuiltInRegistries.BLOCK.getKey(blockEntity.getBlockState().getBlock());
            var source = new LootCapture.Source(sp, this.unsuspiciousblock$tracking.table(), LootSourceType.ARCHAEOLOGY,
                    pos, sourceBlockId, gameTime, dayTime);
            lootSession.set(unsuspiciousblock$brushContext ? LootCapture.begin(source) : LootCapture.beginScan(source));
        }
    }

    // 仅在 LootTable.getRandomItems 执行期间激活上下文，异常时由 Scope 自动恢复栈
    @WrapOperation(
            method = "unpackLootTable",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/storage/loot/LootTable;getRandomItems(Lnet/minecraft/world/level/storage/loot/LootParams;J)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;")
    )
    private ObjectArrayList<ItemStack> unsuspiciousblock$scopeLootRoll(
            LootTable lootTable, LootParams lootParams, long seed,
            Operation<ObjectArrayList<ItemStack>> original,
            @Share("lootSession") LocalRef<CaptureHandle> lootSession) {
        CaptureHandle capture = lootSession.get();
        ResourceLocation table = Objects.requireNonNull(this.lootTable).location();
        Supplier<ObjectArrayList<ItemStack>> roll = () -> {
            ObjectArrayList<ItemStack> drops = original.call(lootTable, lootParams, seed);
            ArchaeologyLootInjectors.get().maybeReplace(table, drops, RandomSource.create(seed));
            return drops;
        };
        return capture == null ? roll.get() : capture.roll(roll);
    }

    // 在战利品表解析后同步考古笔记状态并刷新方块实体
    @Inject(method = "unpackLootTable", at = @At("TAIL"))
    private void unsuspiciousblock$syncLootTableState(Player player, CallbackInfo ci,
                                                      @Share("lootSession") LocalRef<CaptureHandle> lootSession) {
        try (CaptureHandle capture = lootSession.get()) {
            boolean parsedThisCall = this.unsuspiciousblock$lootTableParsedThisCall;
            this.unsuspiciousblock$lootTableParsedThisCall = false;
            if (!parsedThisCall) return;
            if (capture != null) {
                capture.complete(item, LootSettlementTarget.brush(unsuspiciousblock$tracking.pending()));
            }
            this.unsuspiciousblock$syncBlockEntity();
        }
    }

    // 重新设置战利品表时清空旧的解析状态
    @Inject(method = "setLootTable", at = @At("TAIL"))
    private void unsuspiciousblock$clearLootTableState(ResourceKey<LootTable> lootTable, long seed, CallbackInfo ci) {
        boolean changed = this.unsuspiciousblock$tracking.clearResolved();
        this.unsuspiciousblock$lootTableParsedThisCall = false;
        if (changed) this.unsuspiciousblock$syncBlockEntity();
    }
}
