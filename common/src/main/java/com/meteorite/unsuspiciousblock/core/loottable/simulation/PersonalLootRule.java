package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement.Role;
import com.meteorite.unsuspiciousblock.platform.services.IAccessoryHelper.WornSlot;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.loot.LootContext;

import java.util.List;
import java.util.Objects;

/** 绑定到活跃修改器的个人列表语义。装备资格由服务端核实，提供方只读取已确认的槽。 */
public record PersonalLootRule(EquipmentRequirement equipment, TableScope scope, String nameKey,
                               String scopeKey, Reader reader) {
    public static final int MAX_TEXT = 256;

    public PersonalLootRule {
        Objects.requireNonNull(equipment);
        Objects.requireNonNull(scope);
        checkText(nameKey);
        checkText(scopeKey);
        Objects.requireNonNull(reader);
    }

    private static void checkText(String text) {
        if (text.isBlank() || text.length() > MAX_TEXT) {
            throw new IllegalArgumentException("Invalid personal loot description");
        }
    }

    /** 仅供服务端主线程本次调用使用。提供方不得保存玩家引用或改写任何游戏状态。 */
    public record Context(ServerPlayer player, LootInvocationAddress address, LootHost host, Role role,
                          List<WornSlot> slots) {
        public Context {
            slots = List.copyOf(slots);
        }
    }

    /** 只读适配契约。禁止执行修改器、发事件、读取 Tooltip、初始化组件或附件、消耗随机流。 */
    public interface Reader {
        /** 有效参数、装备实例或能力状态变化时必须变化的轻量令牌，包含所有外部依赖。 */
        String token(Context context);

        /** 使用与令牌相同的槽快照，列表语义替换当前修改器在该调用中的公共占位。 */
        Snapshot read(Context context);

        /** 常规槽命中时，仅在可以证实本次抽取无影响时返回 false。 */
        boolean mayAffect(ServerPlayer player, LootContext context);
    }

    /** 未佩戴和角色不适用由宿主判定，提供方也可按调用进一步收窄范围。 */
    public sealed interface Snapshot permits State, Active {}

    /** 无列表效果的状态。未适用条目仅留在服务端。 */
    public enum State implements Snapshot { NOT_APPLICABLE, INACTIVE, UNREADABLE }

    /** 已生效的有序列表规则及其简短数值文本。作用范围由规则的本地化键说明。 */
    public record Active(BranchModel branches, String value) implements Snapshot {
        public Active {
            checkText(value);
            Objects.requireNonNull(branches);
            if (branches.branches().isEmpty()) {
                throw new IllegalArgumentException("Missing personal loot effect");
            }
            for (var branch : branches.branches()) {
                if (branch.effect() instanceof RuleEffect.InvokeTable || branch.effect() instanceof RuleEffect.OpaqueEffect) {
                    throw new IllegalArgumentException("Personal effects must be modeled list operations");
                }
            }
        }
    }
}
