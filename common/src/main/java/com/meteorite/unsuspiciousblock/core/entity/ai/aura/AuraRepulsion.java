package com.meteorite.unsuspiciousblock.core.entity.ai.aura;

import com.meteorite.unsuspiciousblock.core.world.aura.AuraEffect;
import com.meteorite.unsuspiciousblock.core.world.aura.BlockAuras;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.Set;

/** 光环驱避的统一决策；原版 AI Adapter 负责提供候选与执行时机。 */
public final class AuraRepulsion {
    private AuraRepulsion() {
    }

    /** 按注册类型启用驱避，供原版苦力怕与幻翼在有光环源的服务端世界使用。 */
    public static boolean isActive(LivingEntity entity) {
        return supportedType(entity) && BlockAuras.hasSources(entity.level());
    }

    /** 地面接入只约束原版苦力怕的主动移动。 */
    public static boolean governsGroundMovement(LivingEntity entity) {
        return entity.getType() == EntityType.CREEPER && entity instanceof Mob mob && !mob.isNoAi()
                && BlockAuras.hasSources(entity.level());
    }

    /** 受保护实体按脚部所在格判定。 */
    public static boolean isProtectedTarget(LivingEntity attacker, @Nullable LivingEntity target) {
        return target != null && target.level() == attacker.level() && supportedType(attacker)
                && covers(attacker, target.blockPosition());
    }

    /** 过滤当前动作实际读取到的攻击目标。 */
    public static @Nullable LivingEntity attackTarget(LivingEntity attacker, @Nullable LivingEntity target) {
        return isProtectedTarget(attacker, target) ? null : target;
    }

    /** 拒绝受保护的新候选时保留仍可追踪的当前目标。 */
    public static @Nullable LivingEntity selectTarget(Mob mob, @Nullable LivingEntity proposed) {
        if (!isProtectedTarget(mob, proposed)) {
            return proposed;
        }
        LivingEntity current = mob.getTarget();
        return current != null && current.isAlive() && current.level() == mob.level()
                && !covers(mob, current.blockPosition()) ? current : null;
    }

    /** 生成流程独立于索敌，按被选玩家的脚部位置检查区域光环。 */
    public static boolean hasPhantomSpawnProtection(ServerPlayer player) {
        return BlockAuras.hasEffect(player.level(), player.blockPosition(), AuraEffect.MONSTER_REPULSION);
    }

    /** 启用驱避时，移动目的地须在区外，区内怪物仍可沿合法边自行离开。 */
    public static boolean canMoveTo(Mob mob, BlockPos target) {
        return !covers(mob, target);
    }

    /** 为已启用驱避的实体检查脚部移动段，包含区外端点之间穿越区域的情况。 */
    public static boolean blocksMovement(Mob mob, Vec3 destination) {
        return BlockAuras.blocksEntry(mob.level(), mob.position(), destination);
    }

    /** 保留原目标集合，只有实际出现受保护位置时才复制。 */
    public static Set<BlockPos> filterDestinations(Mob mob, Set<BlockPos> targets) {
        Set<BlockPos> allowed = null;
        for (BlockPos target : targets) {
            if (covers(mob, target)) {
                if (allowed == null) {
                    allowed = new HashSet<>(targets);
                }
                allowed.remove(target);
            }
        }
        return allowed == null ? targets : allowed;
    }

    private static boolean covers(LivingEntity entity, BlockPos position) {
        return BlockAuras.hasEffect(entity.level(), position, AuraEffect.MONSTER_REPULSION);
    }

    private static boolean supportedType(LivingEntity entity) {
        EntityType<?> type = entity.getType();
        return type == EntityType.CREEPER || type == EntityType.PHANTOM;
    }
}
