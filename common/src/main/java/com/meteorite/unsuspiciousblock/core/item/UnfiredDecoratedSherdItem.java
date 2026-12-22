package com.meteorite.unsuspiciousblock.core.item;

import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.entity.PotDecorations;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/** 未烧制纹饰陶片，使用原版 POT_DECORATIONS 组件保存对应花纹。 */
public class UnfiredDecoratedSherdItem extends Item {
    public UnfiredDecoratedSherdItem(Properties properties) {
        super(properties);
    }

    /** 原版将砖块编码为空面，不能用它表示压印纹饰。 */
    public static boolean isPattern(Item item) {
        return item != Items.AIR && item != Items.BRICK;
    }

    /** 陶片只有一种纹饰，四面写入相同的物品以便按完整组件匹配。 */
    public static PotDecorations decorations(Item pattern) {
        return new PotDecorations(pattern, pattern, pattern, pattern);
    }

    /** 陶轮加工与预览共用的压印坯件。 */
    public ItemStack imprint(Item pattern, int count) {
        var sherd = new ItemStack(this, count);
        sherd.set(DataComponents.POT_DECORATIONS, decorations(pattern));
        return sherd;
    }

    @Override
    public void appendHoverText(@NotNull ItemStack stack, @NotNull TooltipContext context,
                                @NotNull List<Component> tooltipLines, @NotNull TooltipFlag flag) {
        super.appendHoverText(stack, context, tooltipLines, flag);
        TooltipBuilder tooltip = new TooltipBuilder(tooltipLines);
        tooltip.intro("item.unsuspiciousblock.unfired_decorated_sherd.tooltip.desc");
        PotDecorations decorations = stack.get(DataComponents.POT_DECORATIONS);
        if (decorations != null && decorations.ordered().stream().findFirst().isPresent()) {
            Item pattern = decorations.ordered().getFirst();
            // 状态行：标签灰 + 纹饰名高亮
            tooltip.labelValue("item.unsuspiciousblock.unfired_decorated_sherd.tooltip.pattern",
                    pattern.getDescription().copy().withStyle(TooltipBuilder.BODY));
        }
    }
}
