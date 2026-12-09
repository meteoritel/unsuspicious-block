package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** 已准入第三方条件的输入契约。 */
public record ConditionSampling(boolean readsTool, boolean readsQuery, boolean readsLuck, Trial trial) {
    /**
     * 同一次抽取内的各调用与各试验须相互独立。实现只读声明的输入及给定随机流，
     * 单次执行工作须有界，不得访问世界、其他随机源或跨调用状态。
     */
    @FunctionalInterface
    public interface Trial {
        /** 观测一次条件，工具为试验私有副本，已知缺省用 null 表示。 */
        boolean test(RandomSource random, @Nullable ItemStack tool, @Nullable ResourceLocation query, float luck);
    }
}
