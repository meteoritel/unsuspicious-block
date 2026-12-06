package com.meteorite.unsuspiciousblock.platform.services;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import java.nio.file.Path;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import net.minecraft.server.MinecraftServer;

/** 平台抽象接口——提供平台名、Mod 加载检测、游戏目录与注入描述 */
public interface IPlatformHelper {

    String getPlatformName();

    boolean isModLoaded(String modId);

    /** 模组显示名；平台无法提供时退回可读名，不暴露裸模组 ID。 */
    default String getModDisplayName(String modId) {
        if ("minecraft".equals(modId)) {
            return "Minecraft";
        }
        String humanized = LootReadableFormat.humanizePath(modId);
        return humanized.isBlank() ? modId : humanized;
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

    /** 原料的物品列表是否完整描述匹配条件。 */
    default boolean ingredientMatchesByItem(Ingredient ingredient) {
        return true;
    }

    /** 战利品熔炼每份输入保留的配方产量。 */
    default int lootSmeltingYield(int recipeCount) {
        return 1;
    }

    /** 取得本次重载实际启用的修改器，保留执行次序。 */
    default LootRuleCapture captureLootRules(MinecraftServer server) {
        return new LootRuleCapture(List.of());
    }

    /** 返回已核实的纯配置条件概率。缺失值交由通用条件解释。 */
    default @Nullable Double lootConfigurationChance(LootItemCondition condition) {
        return null;
    }

    /** 识别平台自己的表 ID 条件。 */
    default @Nullable ResourceLocation lootSimulationTableCondition(LootItemCondition condition) {
        return null;
    }

    /** 返回新建战利品上下文的初始查询 ID。 */
    default @Nullable ResourceLocation initialLootQueryId() {
        return null;
    }
}
