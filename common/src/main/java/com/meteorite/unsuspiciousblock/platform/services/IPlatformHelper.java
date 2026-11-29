package com.meteorite.unsuspiciousblock.platform.services;

import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import java.io.IOException;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import java.nio.file.Path;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import net.minecraft.server.MinecraftServer;

/** 平台抽象接口——提供平台名、Mod 加载检测、游戏目录与注入描述 */
public interface IPlatformHelper {

    String getPlatformName();

    boolean isModLoaded(String modId);

    default String getModDisplayName(String modId) {
        return "minecraft".equals(modId) ? "Minecraft" : modId;
    }

    // 获取游戏运行目录（即 .minecraft 所在目录），用于存放运行期产物
    Path getGameDir();

    /**
     * 判断物品栈是否具备平台特有的方块剪刀能力（如 NeoForge ItemAbility）。
     *
     * @param stack 待判定的工具物品栈
     * @return 具备平台级剪刀采集或修剪能力时返回 {@code true}，默认返回 {@code false}
     */
    default boolean canShearBlock(ItemStack stack) {
        return false;
    }

    default List<DeclaredLootInjection> describeLootInjections(
            ResourceLocation table) {
        return List.of();
    }

    /** 返回当前资源代次中的平台表引用。 */
    default List<InjectionEdge> activeLootTableInjections(MinecraftServer server) {
        return RuntimeLootLinks.injectionEdges();
    }

    default List<String> lootInjectionHashInputs(ResourceManager resources)
            throws IOException {
        return List.of();
    }

    /** 取得本次重载实际启用的修改器，保留执行次序。 */
    default List<LootModifierRule> lootSimulationModifiers(MinecraftServer server, ResourceLocation root) {
        return List.of();
    }

    /** 识别平台自己的表 ID 条件。 */
    default @Nullable ResourceLocation lootSimulationTableCondition(LootItemCondition condition) {
        return null;
    }

}
