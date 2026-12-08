package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootParseUtil;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.SimulationContext;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

import java.util.HashMap;
import java.util.Map;

/** 当前物理调用的参数存在性及实体角色，供场景条件和函数读取同一份上下文。 */
public record LootHost(LootContextParamSet parameters, Map<LootContextParam<?>, Fact> facts,
                       Actor actor, boolean bound) {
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
        return new LootHost(LootContextParamSets.CHEST, Map.of(
                LootContextParams.THIS_ENTITY, brushing ? Fact.PRESENT : Fact.UNBOUND), Actor.PLAYER, true);
    }

    /** 游戏钓鱼入口传递鱼竿、原点及鱼钩。 */
    public static LootHost fishing() {
        return new LootHost(LootContextParamSets.FISHING, Map.of(
                LootContextParams.THIS_ENTITY, Fact.PRESENT), Actor.FISHING_HOOK, true);
    }

    /** 淘洗使用 BLOCK 参数集，实际始终传递玩家且省略爆炸半径。 */
    public static LootHost panning() {
        return new LootHost(LootContextParamSets.BLOCK, Map.of(
                LootContextParams.THIS_ENTITY, Fact.PRESENT,
                LootContextParams.EXPLOSION_RADIUS, Fact.ABSENT,
                LootContextParams.BLOCK_ENTITY, Fact.ABSENT), Actor.PLAYER, true);
    }

    /** 预览只读取表体，外部抽取参数保持未绑定。 */
    public static LootHost preview(LootContextParamSet declared) {
        return new LootHost(declared, Map.of(), Actor.UNRESOLVED, false);
    }

    /** 新建钓鱼上下文传递父级的实体，且调用本身要求鱼竿和原点已存在。 */
    LootHost freshFishing() {
        return new LootHost(LootContextParamSets.FISHING,
                Map.of(LootContextParams.THIS_ENTITY, fact(LootContextParams.THIS_ENTITY)), actor, true);
    }

    /** 根据游戏调用处的绑定读取参数事实。 */
    public Fact fact(LootContextParam<?> parameter) {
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
            return new LootHost(parameters, Map.of(), Actor.UNRESOLVED, true);
        }
        return preview(parameters);
    }

    boolean mayHaveExplosionRadius() {
        // 淘洗的 LootParams 使用 BLOCK 参数集，抽取入口始终省略爆炸半径。
        return !(actor == Actor.PLAYER && parameters == LootContextParamSets.BLOCK)
                && fact(LootContextParams.EXPLOSION_RADIUS) != Fact.ABSENT;
    }

    boolean mayHaveAttacker() {
        return fact(LootContextParams.ATTACKING_ENTITY) != Fact.ABSENT;
    }

    boolean controlsPlayer(LootModifierRule.ParameterTest test) {
        return actor == Actor.PLAYER && test.parameter() == LootContextParams.THIS_ENTITY
                && fact(LootContextParams.THIS_ENTITY) == Fact.UNBOUND
                && (test.type() == null || test.type().isAssignableFrom(ServerPlayer.class));
    }

    /** 当前场景是否能把指定实体角色绑定为玩家。 */
    boolean scenarioBindable(EntityTarget target) {
        return actor == Actor.PLAYER && target == EntityTarget.THIS
                && fact(LootContextParams.THIS_ENTITY) == Fact.UNBOUND;
    }

    LootHost bindScenario(SimulationProfile profile) {
        if (actor != Actor.PLAYER || fact(LootContextParams.THIS_ENTITY) != Fact.UNBOUND) return this;
        var boundFacts = new HashMap<>(facts);
        boolean player = !Boolean.FALSE.equals(profile.conditionOutcome(PLAYER_CONTEXT));
        boundFacts.put(LootContextParams.THIS_ENTITY, player ? Fact.PRESENT : Fact.ABSENT);
        return new LootHost(parameters, boundFacts, actor, bound);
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
        var attacker = fact(LootContextParams.ATTACKING_ENTITY) == Fact.ABSENT ? Gate.NEVER
                : new Gate(1, UnknownReason.PLAYER_STATE);
        return role == ContextRequirement.PlayerRole.ATTACKING_ENTITY || attacker.chance() > 0 ? attacker : actorPlayer;
    }

    private static Gate presence(Fact fact, UnknownReason reason) {
        return switch (fact) {
            case PRESENT -> Gate.ALWAYS;
            case ABSENT -> Gate.NEVER;
            case UNBOUND -> new Gate(1, reason);
        };
    }

    Gate test(LootModifierRule.ParameterTest test) {
        if (!mightProvide(test.parameter())) return test.matches() ? Gate.NEVER : Gate.ALWAYS;
        if (test.type() == null && provides(test.parameter())) return test.matches() ? Gate.ALWAYS : Gate.NEVER;
        if (test.type() != null && test.parameter() == LootContextParams.THIS_ENTITY) {
            Class<?> type = switch (actor) {
                case PLAYER -> ServerPlayer.class;
                case FISHING_HOOK -> FishingHook.class;
                case OTHER, UNRESOLVED -> null;
            };
            if (type != null && test.type().isAssignableFrom(type)) {
                if (provides(test.parameter())) return test.matches() ? Gate.ALWAYS : Gate.NEVER;
            } else if (type != null && !test.type().isInterface() && !type.isAssignableFrom(test.type())) {
                return test.matches() ? Gate.NEVER : Gate.ALWAYS;
            }
        }
        return new Gate(1, UnknownReason.WORLD_FACT);
    }

    private boolean mightProvide(LootContextParam<?> parameter) {
        return fact(parameter) != Fact.ABSENT;
    }

    private boolean provides(LootContextParam<?> parameter) {
        return fact(parameter) == Fact.PRESENT;
    }
}
