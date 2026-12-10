package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.level.ChunkEvent;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** 通过 NeoForge 的原生 GLM 入口记录隔离试抽可观察到的环境。 */
public final class OpaqueDraw implements IGlobalLootModifier {
    static final String ID = "usb_probe_blackbox";
    private static final ResourceLocation BURIAL = ResourceLocation.withDefaultNamespace("chests/buried_treasure");
    static final MapCodec<OpaqueDraw> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Codec.STRING.fieldOf("mode").forGetter(draw -> draw.mode),
            Codec.INT.optionalFieldOf("amount", 2).forGetter(draw -> draw.amount)
    ).apply(instance, OpaqueDraw::new));
    private static boolean trackingChunks;
    private static final Set<String> loadedChunks = new LinkedHashSet<>();

    private final String mode;
    private final int amount;
    private final Set<String> origins = new LinkedHashSet<>();
    private final Set<String> biomes = new LinkedHashSet<>();
    private final Set<Integer> trialTicks = new LinkedHashSet<>();
    private int trials;
    private int realDraws;
    private int unsafe;

    private OpaqueDraw(String mode, int amount) {
        this.mode = mode;
        this.amount = amount;
    }

    @Override
    public MapCodec<OpaqueDraw> codec() {
        return CODEC;
    }

    @Override
    public ObjectArrayList<ItemStack> apply(ObjectArrayList<ItemStack> drops, LootContext context) {
        if (!BURIAL.equals(context.getQueriedLootTableId())) return drops;
        var entity = context.getParamOrNull(LootContextParams.THIS_ENTITY);
        if (!(entity instanceof ServerPlayer player)) return drops;
        var level = context.getLevel();
        var origin = BlockPos.containing(context.getParam(LootContextParams.ORIGIN));
        var biome = level.getBiome(origin);
        if (player instanceof FakePlayer) {
            trials++;
            trialTicks.add(level.getServer().getTickCount());
            var noise = level.getNoiseBiome(QuartPos.fromBlock(origin.getX()),
                    QuartPos.fromBlock(origin.getY()), QuartPos.fromBlock(origin.getZ()));
            if (!biome.equals(noise) || !level.isInWorldBounds(origin) || level.getChunkSource().getChunkNow(
                    SectionPos.blockToSectionCoord(origin.getX()), SectionPos.blockToSectionCoord(origin.getZ())) == null
                    || level.getEntity(player.getUUID()) != null || level.getServer().getPlayerList().getPlayer(player.getUUID()) != null
                    || !player.getInventory().isEmpty() || mode.equals("reward") && drops.stream().anyMatch(
                            stack -> stack.is(Items.APPLE) && stack.getCount() != 1)) {
                unsafe++;
            }
            biomes.add(biome.getRegisteredName());
            origins.add(level.dimension().location() + "/" + origin.toShortString());
            // 每次调用后留下局部状态，下一次必须收到空背包。
            player.getInventory().setItem(0, new ItemStack(Items.STICK));
            switch (mode) {
                case "error" -> throw new IllegalStateException("opaque fixture failure");
                case "slow" -> pause(60);
                case "reward" -> {
                    if (trials == 1) pause(70);
                }
                default -> {}
            }
        } else {
            realDraws++;
        }
        if (!mode.equals("reward")) return drops;
        if (biome.is(Biomes.DESERT)) {
            drops.add(new ItemStack(Items.DIAMOND));
            drops.add(new ItemStack(Items.AMETHYST_SHARD));
            drops.add(new ItemStack(Items.QUARTZ));
            drops.add(new ItemStack(Items.LAPIS_LAZULI));
        }
        if (biome.is(BiomeTags.IS_BEACH)) {
            var apple = drops.stream().filter(stack -> stack.is(Items.APPLE)).findFirst();
            if (apple.isPresent()) apple.get().grow(amount);
            else drops.add(new ItemStack(Items.APPLE, amount));
            drops.add(new ItemStack(Items.EMERALD));
        }
        return drops;
    }

    private static void pause(long millis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (System.nanoTime() < deadline) LockSupport.parkNanos(deadline - System.nanoTime());
    }

    /** 返回实际进入当前 GLM 实例的调用及其上下文。 */
    public Map<String, ?> observation() {
        return Map.of("trials", trials, "realDraws", realDraws, "unsafe", unsafe, "ticks", trialTicks.size(),
                "origins", origins.toArray(String[]::new), "biomes", biomes.toArray(String[]::new));
    }

    /** 从下一次区块事件开始记录服务端区块加载。 */
    public static void watchChunks() {
        loadedChunks.clear();
        trackingChunks = true;
    }

    /** 返回观察窗口内实际触发加载事件的区块。 */
    public static String[] finishWatchingChunks() {
        trackingChunks = false;
        return loadedChunks.toArray(String[]::new);
    }

    static void chunkLoaded(ChunkEvent.Load event) {
        if (trackingChunks && event.getLevel() instanceof ServerLevel level) {
            loadedChunks.add(level.dimension().location() + "/" + event.getChunk().getPos());
        }
    }
}
