package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import net.minecraft.core.HolderLookup;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;

import java.util.List;

/** 将本模组 NeoForge 修改器的执行语义映射为 common 领域规则。 */
interface NeoForgeLootRuleSource {
    /** 返回该规则模型适用的具体修改器类型，避免子类继承不匹配的执行语义。 */
    Class<? extends IGlobalLootModifier> ruleSourceType();

    /** 按当前注册表生成与修改器实际执行一致的规则分支。 */
    RuleBranch ruleBranch(HolderLookup.Provider registries);

    /** 为单一触发效果构造无额外条件和输入约束的通用分支。 */
    static RuleBranch singleEffect(RuleEffect effect, ExactChance chance) {
        return new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(), List.of(), List.of(), chance, effect,
                RuleBranch.BranchNotes.DEFAULT);
    }
}
