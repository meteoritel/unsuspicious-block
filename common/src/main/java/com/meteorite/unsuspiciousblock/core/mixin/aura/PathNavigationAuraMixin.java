package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.control.MoveControl;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.Set;

/** 路径复用前复核目标，提交实际 waypoint 时复核移动段。 */
@Mixin(PathNavigation.class)
public abstract class PathNavigationAuraMixin {
    @Shadow @Final protected Mob mob;
    @Shadow protected Path path;

    @Shadow public abstract void stop();
    @Shadow public abstract void recomputePath();
    @Shadow public abstract BlockPos getTargetPos();
    @Shadow protected abstract double getGroundY(Vec3 waypoint);

    @ModifyVariable(method = "createPath(Ljava/util/Set;IZIF)Lnet/minecraft/world/level/pathfinder/Path;",
            at = @At("HEAD"), argsOnly = true)
    private Set<BlockPos> unsuspiciousblock$filterAuraDestinations(Set<BlockPos> targets) {
        return unsuspiciousblock$hasGroundRepulsion() ? AuraRepulsion.filterDestinations(mob, targets) : targets;
    }

    @WrapOperation(method = "followThePath", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/pathfinder/Path;advance()V"))
    private void unsuspiciousblock$checkEarlyAdvance(Path active, Operation<Void> original) {
        int nextIndex = active.getNextNodeIndex() + 1;
        if (unsuspiciousblock$hasGroundRepulsion() && nextIndex < active.getNodeCount()) {
            Vec3 next = active.getEntityPosAtNode(mob, nextIndex);
            if (AuraRepulsion.blocksMovement(mob, new Vec3(next.x, getGroundY(next), next.z))) {
                return;
            }
        }
        original.call(active);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/ai/control/MoveControl;setWantedPosition(DDDD)V"))
    private void unsuspiciousblock$checkWaypoint(MoveControl control, double x, double y, double z, double speed,
                                                Operation<Void> original) {
        if (!unsuspiciousblock$hasGroundRepulsion() || !AuraRepulsion.blocksMovement(mob, new Vec3(x, y, z))) {
            original.call(control, x, y, z, speed);
            return;
        }
        // 外部直接交付的路径可能没有登记导航自己的重算目标。
        BlockPos target = getTargetPos();
        boolean canRecompute = target != null && target.equals(path.getTarget());
        stop();
        if (canRecompute) {
            recomputePath();
        }
    }

    private boolean unsuspiciousblock$hasGroundRepulsion() {
        return (Object) this instanceof GroundPathNavigation && AuraRepulsion.governsGroundMovement(mob);
    }
}
