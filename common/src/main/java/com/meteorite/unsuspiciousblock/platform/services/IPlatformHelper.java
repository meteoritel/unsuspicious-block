package com.meteorite.unsuspiciousblock.platform.services;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics;
import com.meteorite.unsuspiciousblock.core.loottable.rules.ConfigBinding;
import com.mojang.serialization.DynamicOps;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionSampling;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import java.util.List;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import java.nio.file.Path;
import net.minecraft.core.Holder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import net.minecraft.server.MinecraftServer;

/** 平台抽象接口——提供平台名、Mod 加载检测、游戏目录与注入描述 */
public interface IPlatformHelper {

    String getPlatformName();

    /** 读取战利品随机附魔筛选的栈兼容性。 */
    boolean supportsLootEnchantment(ItemStack stack, Holder<Enchantment> enchantment);

    /** 读取战利品等级附魔的主物品判定。 */
    boolean isPrimaryLootEnchantmentItem(ItemStack stack, Holder<Enchantment> enchantment);

    /** 读取战利品等级附魔的栈级附魔能力。 */
    int lootEnchantability(ItemStack stack);

    /** 读取工具的玩法附魔等级，模拟器在服务端绑定该事实。 */
    int effectiveEnchantmentLevel(ItemStack stack, Holder<Enchantment> enchantment);

    boolean isModLoaded(String modId);

    /** 返回指定模组当前已安装的版本字符串；未安装或无法读取时返回空。 */
    default @Nullable String getModVersion(String modId) {
        return null;
    }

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

    /** 按平台原生能力判断工具栈。 */
    @SuppressWarnings("unused")
    default boolean canPerformLootAbility(ItemStack stack, String ability) {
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

    /** 执行单步隔离试抽。空 Optional 表示当前平台、资源代或位置无法执行该调用。 */
    @SuppressWarnings("unused") // 由拥有不透明修改器的 Loader 实现。
    default Optional<List<ItemStack>> probeBlackboxLoot(BlackboxLootTrial trial) {
        return Optional.empty();
    }

    /** 返回已注册的条件领域语义。缺省值交由 Codec 声明及公共条件处理。 */
    @SuppressWarnings("unused") // 参数由平台覆盖实现消费。
    default @Nullable LootConditionSemanticResult resolveLootCondition(LootItemCondition condition,
                                                                        DynamicOps<JsonElement> ops) {
        return null;
    }

    /** 返回会以子表首个原始产物替换非空输入栈的池函数目标。空抽保留输入栈。 */
    @SuppressWarnings("unused")
    default @Nullable ResourceLocation lootStackReplacementTarget(LootItemConditionalFunction function,
                                                                  DynamicOps<JsonElement> ops) {
        return null;
    }

    /**
     * 只读查询标准配置绑定。平台返回已应用反转与显式默认值的结果，并按需附带状态令牌。
     * 缺省值表示绑定未能解析。
     */
    @SuppressWarnings("unused") // 参数由平台覆盖实现消费。
    default @Nullable LootConditionSemanticResult resolveLootConfig(ConfigBinding binding) {
        return null;
    }

    /** 只返回扩展提供方显式准入的条件试验。 */
    @SuppressWarnings("unused")
    default @Nullable ConditionSampling lootConditionSampling(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        return null;
    }

    /** 返回新建战利品上下文的初始查询 ID。 */
    default @Nullable ResourceLocation initialLootQueryId() {
        return null;
    }

    /** 将已知查询 ID 绑定到平台的条件试验上下文。 */
    @SuppressWarnings("unused") // 由带有查询 ID 的平台实现。
    default void bindLootTrialQuery(LootContext.Builder builder, ResourceLocation queryId) {
    }

    /** 当前平台的原版钓鱼入口是否将鱼钩所有者绑定为攻击者。 */
    default boolean fishingBindsOwnerAsAttacker() {
        return false;
    }

    /** 查询当前资源代的有序 GLM 链及匹配表域，不触发修改器执行。 */
    default List<LootModifierDiagnostics.Slot> inspectLootModifiers(MinecraftServer server,
                                                                      ResourceLocation target) {
        return List.of();
    }

    /** 对明确请求的活跃修改器或 Codec 类型进行只读编码，供待审校草案使用。 */
    default @Nullable LootModifierDiagnostics.DraftSource lootModifierDraft(MinecraftServer server,
                                                                             ResourceLocation identifier) {
        return null;
    }
}
