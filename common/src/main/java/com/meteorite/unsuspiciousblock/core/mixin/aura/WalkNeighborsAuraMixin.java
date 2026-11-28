package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraGroundPath;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** 将区域通行约束施加在原版已经生成的候选边上。 */
@Mixin(WalkNodeEvaluator.class)
public abstract class WalkNeighborsAuraMixin extends NodeEvaluator {
    @Unique private Node unsuspiciousblock$auraStartNode;

    @ModifyReturnValue(method = "getStart", at = @At("RETURN"))
    private Node unsuspiciousblock$recordSearchStart(Node start) {
        unsuspiciousblock$auraStartNode = AuraRepulsion.governsGroundMovement(mob) ? start : null;
        return start;
    }

    @ModifyReturnValue(method = "getNeighbors", at = @At("RETURN"))
    private int unsuspiciousblock$filterAuraEdges(int count, Node[] neighbors, Node origin) {
        if (unsuspiciousblock$auraStartNode == null || count == 0) {
            return count;
        }
        return AuraGroundPath.filterNeighbors(mob, currentContext.level(), origin,
                origin == unsuspiciousblock$auraStartNode, neighbors, count);
    }
}
