package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootParseUtil;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.SimulationContext;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

import java.util.HashMap;
import java.util.Map;
import org.jetbrains.annotations.Nullable;

/** 当前物理调用的参数存在性及实体角色，供场景条件和函数读取同一份上下文。 */
public record LootHost(LootContextParamSet parameters, Map<LootContextParam<?>, Fact> facts,
                       Actor actor, boolean bound, Values values) {
    private static final Values NO_VALUES = new Values(null, null, null);

    /** 当前调用确实绑定的专用附魔和爆炸参数。 */
    public record Values(@Nullable Boolean enchantmentActive, @Nullable Integer enchantmentLevel,
                         @Nullable Float explosionRadius) {}
    static final ConditionIdentity PLAYER_CONTEXT = new ConditionIdentity("host:player", true);

    /** 参数存在性，用于区分已知缺省与尚未绑定的事实。 */
    public enum Fact { PRESENT, ABSENT, UNBOUND }

    /** 抽取上下文中的 THIS_ENTITY 角色。 */
    public enum Actor { PLAYER, FISHING_HOOK, OTHER, UNRESOLVED }

    public LootHost {
        facts = Map.copyOf(facts);
    }

    /** 刷扫或容器抽取使用 CHEST 参数。无玩家开启容器时，该实体参数可缺省。 */
    public static LootHost chest(boolean brushing) {
        var facts = Map.<LootContextParam<?>, Fact>of(
                LootContextParams.THIS_ENTITY, brushing ? Fact.PRESENT : Fact.UNBOUND,
                LootContextParams.ATTACKING_ENTITY, Fact.ABSENT);
        return new LootHost(LootContextParamSets.CHEST, facts, Actor.PLAYER, true, NO_VALUES);
    }

    /** 游戏钓鱼入口传递鱼竿、原点及鱼钩。 */
    public static LootHost fishing() {
        Fact attacker = Services.PLATFORM.fishingBindsOwnerAsAttacker() ? Fact.PRESENT : Fact.ABSENT;
        var facts = Map.<LootContextParam<?>, Fact>of(
                LootContextParams.THIS_ENTITY, Fact.PRESENT,
                LootContextParams.ATTACKING_ENTITY, attacker);
        return new LootHost(LootContextParamSets.FISHING, facts, Actor.FISHING_HOOK, true, NO_VALUES);
    }

    /** 淘洗使用 BLOCK 参数集，实际始终传递玩家且省略爆炸半径。 */
    public static LootHost panning() {
        return new LootHost(LootContextParamSets.BLOCK, Map.of(
                LootContextParams.THIS_ENTITY, Fact.PRESENT,
                LootContextParams.EXPLOSION_RADIUS, Fact.ABSENT,
                LootContextParams.BLOCK_ENTITY, Fact.ABSENT), Actor.PLAYER, true, NO_VALUES);
    }

    /** 预览只读取表体，外部抽取参数保持未绑定。 */
    public static LootHost preview(LootContextParamSet declared) {
        return new LootHost(declared, Map.of(), Actor.UNRESOLVED, false, NO_VALUES);
    }

    /** 根据游戏调用处的绑定读取参数事实。 */
    public Fact fact(LootContextParam<?> parameter) {
        if (parameter == LootContextParams.ENCHANTMENT_ACTIVE && values.enchantmentActive() != null
                || parameter == LootContextParams.ENCHANTMENT_LEVEL && values.enchantmentLevel() != null
                || parameter == LootContextParams.EXPLOSION_RADIUS && values.explosionRadius() != null) {
            return Fact.PRESENT;
        }
        Fact captured = facts.get(parameter);
        if (captured != null) return captured;
        if (!bound) return Fact.UNBOUND;
        if (parameters.getRequired().contains(parameter)) return Fact.PRESENT;
        return parameters.isAllowed(parameter) ? Fact.UNBOUND : Fact.ABSENT;
    }

    /** 有效工具参数的存在性。 */
    public Fact toolFact() {
        return fact(LootContextParams.TOOL);
    }

    /** 抽取原点参数的存在性。 */
    public Fact originFact() {
        return fact(LootContextParams.ORIGIN);
    }

    /** 当前调用具有已确认存在的工具。 */
    public boolean tool() {
        return toolFact() == Fact.PRESENT;
    }

    /** 当前调用具有已确认存在的原点。 */
    public boolean origin() {
        return originFact() == Fact.PRESENT;
    }

    /** 表声明可确定玩法或必要原点时，预览使用与其匹配的代表宿主。 */
    public static LootHost representative(ResourceLocation table, String type, LootContextParamSet parameters) {
        String declared = LootParseUtil.normalizeType(type);
        if (parameters == LootContextParamSets.FISHING
                || RuntimeLootLinks.contextKind(type) == SimulationContext.FISHING) return fishing();
        if (declared.equals("archaeology") || table.getPath().startsWith("archaeology/")) return chest(true);
        if (declared.equals("panning") || table.getPath().startsWith("gameplay/panning/")) return panning();
        if (parameters == LootContextParamSets.CHEST || declared.equals("chest")) return chest(false);
        if (parameters.getRequired().contains(LootContextParams.ORIGIN)) {
            return new LootHost(parameters, Map.of(), Actor.UNRESOLVED, true, NO_VALUES);
        }
        return preview(parameters);
    }

    boolean mayHaveExplosionRadius() {
        return fact(LootContextParams.EXPLOSION_RADIUS) != Fact.ABSENT;
    }

    boolean mayHaveAttacker() {
        return fact(LootContextParams.ATTACKING_ENTITY) != Fact.ABSENT;
    }

    /** 当前场景是否能把指定实体角色绑定为玩家。 */
    boolean scenarioBindable(EntityTarget target) {
        return actor == Actor.PLAYER && target == EntityTarget.THIS
                && fact(LootContextParams.THIS_ENTITY) == Fact.UNBOUND;
    }

    /** 检查实机实体角色和原点与场景输入相符。 */
    public boolean matchesObservation(LootContext context) {
        var entity = context.getParamOrNull(LootContextParams.THIS_ENTITY);
        if (origin() && !context.hasParam(LootContextParams.ORIGIN)) {
            return false;
        }
        var fact = fact(LootContextParams.THIS_ENTITY);
        if (entity == null) return fact != Fact.PRESENT;
        if (fact == Fact.ABSENT) return false;
        return switch (actor()) {
            case PLAYER -> entity instanceof Player;
            case FISHING_HOOK -> entity instanceof FishingHook;
            case OTHER, UNRESOLVED -> false;
        };
    }

    LootHost bindScenario(SimulationProfile profile) {
        if (actor != Actor.PLAYER || fact(LootContextParams.THIS_ENTITY) != Fact.UNBOUND) return this;
        var boundFacts = new HashMap<>(facts);
        boolean player = !Boolean.FALSE.equals(profile.conditionOutcome(PLAYER_CONTEXT));
        boundFacts.put(LootContextParams.THIS_ENTITY, player ? Fact.PRESENT : Fact.ABSENT);
        return new LootHost(parameters, boundFacts, actor, bound, values);
    }

    /** 只向场景中已绑定为本人的角色签发佩戴资格。 */
    public @Nullable EquipmentRequirement.Role playerRole(EquipmentRequirement.Role requested) {
        if (requested != EquipmentRequirement.Role.ATTACKING_ENTITY
                && player(ContextRequirement.PlayerRole.THIS_ENTITY).equals(Gate.ALWAYS)) {
            return EquipmentRequirement.Role.THIS_ENTITY;
        }
        if (requested != EquipmentRequirement.Role.THIS_ENTITY
                && player(ContextRequirement.PlayerRole.ATTACKING_ENTITY).equals(Gate.ALWAYS)) {
            return EquipmentRequirement.Role.ATTACKING_ENTITY;
        }
        return null;
    }

    Gate test(ContextRequirement requirement) {
        return switch (requirement) {
            case ContextRequirement.RequiresOrigin ignored -> presence(originFact(), UnknownReason.WORLD_FACT);
            case ContextRequirement.RequiresBlockState ignored -> presence(fact(LootContextParams.BLOCK_STATE), UnknownReason.WORLD_FACT);
            case ContextRequirement.RequiresTool ignored -> presence(toolFact(), UnknownReason.WORLD_FACT);
            case ContextRequirement.RequiresPlayer(var role) -> player(role);
            case ContextRequirement.RequiresEquipment(var equipment) ->
                    player(ContextRequirement.PlayerRole.valueOf(equipment.role().name()));
        };
    }

    private Gate player(ContextRequirement.PlayerRole role) {
        var actorPlayer = switch (actor) {
            case PLAYER -> presence(fact(LootContextParams.THIS_ENTITY), UnknownReason.PLAYER_STATE);
            case FISHING_HOOK, OTHER -> Gate.NEVER;
            case UNRESOLVED -> fact(LootContextParams.THIS_ENTITY) == Fact.ABSENT ? Gate.NEVER
                    : new Gate(1, UnknownReason.PLAYER_STATE);
        };
        if (role == ContextRequirement.PlayerRole.THIS_ENTITY || role == ContextRequirement.PlayerRole.THIS_THEN_ATTACKING
                && actorPlayer.equals(Gate.ALWAYS)) return actorPlayer;
        Fact attackerFact = fact(LootContextParams.ATTACKING_ENTITY);
        Gate attacker = switch (attackerFact) {
            case ABSENT -> Gate.NEVER;
            case PRESENT -> actor == Actor.FISHING_HOOK ? Gate.ALWAYS : new Gate(1, UnknownReason.PLAYER_STATE);
            case UNBOUND -> new Gate(1, UnknownReason.PLAYER_STATE);
        };
        return role == ContextRequirement.PlayerRole.ATTACKING_ENTITY || attacker.chance() > 0 ? attacker : actorPlayer;
    }

    private static Gate presence(Fact fact, UnknownReason reason) {
        return switch (fact) {
            case PRESENT -> Gate.ALWAYS;
            case ABSENT -> Gate.NEVER;
            case UNBOUND -> new Gate(1, reason);
        };
    }

}
