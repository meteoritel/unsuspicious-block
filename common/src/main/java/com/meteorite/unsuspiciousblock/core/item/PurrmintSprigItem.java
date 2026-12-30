package com.meteorite.unsuspiciousblock.core.item;

import com.meteorite.unsuspiciousblock.core.effect.ModEffects;
import net.minecraft.SharedConstants;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.level.block.SuspiciousEffectHolder;

import java.util.List;

/** 咕噜荆芥花枝，为原版迷之炖菜提供哈气效果。 */
final class PurrmintSprigItem extends DescribedItem implements SuspiciousEffectHolder {
    private static final int HISSING_DURATION_TICKS = 8 * SharedConstants.TICKS_PER_SECOND;

    PurrmintSprigItem(Properties properties) {
        super(properties, "item.unsuspiciousblock.purrmint_sprig.tooltip.desc");
    }

    @Override
    public SuspiciousStewEffects getSuspiciousEffects() {
        // 物品先于状态效果注册，构造花枝时还不能读取效果句柄。
        var hissing = new SuspiciousStewEffects.Entry(ModEffects.HISSING, HISSING_DURATION_TICKS);
        return new SuspiciousStewEffects(List.of(hissing));
    }
}
