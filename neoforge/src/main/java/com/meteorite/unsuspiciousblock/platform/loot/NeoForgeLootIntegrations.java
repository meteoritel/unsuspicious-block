package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Scope;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 已核查版本的第三方 GLM。只读取其配置和规则数据，纯求值由 common 执行。 */
final class NeoForgeLootIntegrations {
    private static final String LANTEA_SHARDS = "io.github.aqueoxx.lantea.worldgen.loot.LocationShardModifier";
    private static final String RELICS = "relics";
    private static final String RELICS_VERSION = "0.12.8";
    private static final String RELIC_MODIFIER = "it.hurts.sskirillss.relics.level.RelicLootModifier";
    private static final String GREED_MODIFIER = "it.hurts.sskirillss.relics.level.GreedLootModifier";
    private static final String HEARTWOOD = "com.heartwood.colossus.loot.HeartwoodLootModifier";
    private static final String GROWN_CRYSTAL = "dev.createthaumaturgy.crystal.GrownCrystalLoot";
    private static final String SCP_HARVEST = "net.rai.scp_unleashed.scp3700.world.Scp3700HarvestModifier";
    private static final String SCP_SALVAGE = "net.rai.scp_unleashed.scp3008.gear.loot.Scp3008SalvageModifier";
    private static final String CROSSROADS_PIGLIN = "com.Da_Technomancer.crossroads.crafting.loot_modifiers.PiglinBarterLootModifier";
    private static final String CROSSROADS_SIZED = "com.Da_Technomancer.crossroads.crafting.loot_modifiers.SizedMobDropsLootModifier";
    private static final String CHEST_PREFIX = "chests/";
    private static final String ARCHAEOLOGY_PREFIX = "archaeology/";

    private NeoForgeLootIntegrations() {}

    static @Nullable List<LootModifierRule> capture(MinecraftServer server, ResourceLocation id,
            IGlobalLootModifier modifier, List<LootItemCondition> conditions) {
        try {
            return switch (modifier.getClass().getName()) {
                case LANTEA_SHARDS -> matches("lantea", "0.8.0.0") ? lantea(id, modifier, conditions) : null;
                case RELIC_MODIFIER -> matches(RELICS, RELICS_VERSION) ? relics(server, id, modifier, conditions) : null;
                // 目录宿主使用无专属饰品效果的代表角色。
                case GREED_MODIFIER -> matches(RELICS, RELICS_VERSION) ? List.of() : null;
                case HEARTWOOD -> matches("heartwood_colossus", "0.8.7") ? List.of(
                        opaque(id, conditions, Operation.OPAQUE_APPEND, new Scope(false, Set.of(), CHEST_PREFIX)),
                        opaque(id, conditions, Operation.OPAQUE_APPEND, new Scope(false, Set.of(), "entities/", false,
                                Set.of(LootContextParams.THIS_ENTITY, LootContextParams.LAST_DAMAGE_PLAYER), Set.of()))) : null;
                case GROWN_CRYSTAL -> matches("create_thaumaturgy", "0.16.0")
                        ? List.of(opaque(id, conditions, Operation.UNKNOWN, needs(LootContextParams.BLOCK_STATE))) : null;
                case SCP_HARVEST -> matches("scp_unleashed", "0.0.6")
                        ? List.of(opaque(id, conditions, Operation.UNKNOWN, needs(LootContextParams.BLOCK_STATE))) : null;
                case SCP_SALVAGE -> matches("scp_unleashed", "0.0.6")
                        ? List.of(opaque(id, conditions, Operation.OPAQUE_APPEND, needs(LootContextParams.BLOCK_STATE))) : null;
                case CROSSROADS_PIGLIN -> matches("crossroads", "1.21.1-2.12.1")
                        ? List.of(opaque(id, conditions, Operation.UNKNOWN, new Scope(true, Set.of(), "", false,
                                Set.of(LootContextParams.THIS_ENTITY), Set.of(LootContextParams.ORIGIN)))) : null;
                case CROSSROADS_SIZED -> matches("crossroads", "1.21.1-2.12.1")
                        ? List.of(opaque(id, conditions, Operation.UNKNOWN, needs(LootContextParams.THIS_ENTITY,
                                LootContextParams.DAMAGE_SOURCE))) : null;
                default -> null;
            };
        } catch (ReflectiveOperationException | IllegalArgumentException exception) {
            Constants.LOG.warn("{}无法解析修改器 {} 的生效语义", Constants.LOG_TAG, id, exception);
            return null;
        }
    }

    private static Scope needs(LootContextParam<?>... parameters) {
        return new Scope(true, Set.of(), "", false, Set.of(parameters), Set.of());
    }

    private static LootModifierRule opaque(ResourceLocation id, List<LootItemCondition> conditions,
                                            Operation operation, Scope scope) {
        return new LootModifierRule(id, conditions, operation, 1, List.of(), null, scope);
    }

    private static List<LootModifierRule> lantea(ResourceLocation id, IGlobalLootModifier modifier,
            List<LootItemCondition> conditions) throws ReflectiveOperationException {
        Class<?> type = modifier.getClass();
        List<ItemStack> pieces = ((List<?>) field(type, modifier, "pieces")).stream().map(Item.class::cast)
                .map(ItemStack::new).toList();
        if (pieces.isEmpty()) return List.of();
        Set<ResourceLocation> replacement = new LinkedHashSet<>();
        Set<ResourceLocation> append = new LinkedHashSet<>();
        for (Object value : (List<?>) field(type, modifier, "tables")) {
            var table = (ResourceLocation) value;
            (table.getPath().startsWith(ARCHAEOLOGY_PREFIX) ? replacement : append).add(table);
        }
        List<LootModifierRule> rules = new ArrayList<>();
        float villageChance = (float) field(type, modifier, "villageChestChance");
        if (villageChance > 0) rules.add(new LootModifierRule(id, conditions, Operation.CONDITIONAL_APPEND,
                villageChance, pieces, null, new Scope(false, Set.of(), CHEST_PREFIX, true)));
        // 固定地点的判定来自世界种子和地点键。代表场景没有地点分布，其上界由可能发生性决定。
        if ((float) field(type, modifier, "chance") > 0) {
            if (!replacement.isEmpty()) rules.add(new LootModifierRule(id, conditions, Operation.CONDITIONAL_REPLACE,
                    1, pieces, null, new Scope(false, replacement, "", true)));
            if (!append.isEmpty()) rules.add(new LootModifierRule(id, conditions, Operation.CONDITIONAL_APPEND,
                    1, pieces, null, new Scope(false, append, "", true)));
        }
        return rules;
    }

    private static List<LootModifierRule> relics(MinecraftServer server, ResourceLocation id, IGlobalLootModifier modifier,
            List<LootItemCondition> conditions) throws ReflectiveOperationException {
        Map<Set<ResourceLocation>, List<ItemStack>> items = new LinkedHashMap<>();
        var tableIds = server.reloadableRegistries().getKeys(Registries.LOOT_TABLE);
        for (Object entry : (List<?>) field(modifier.getClass(), null, "LOOT_ENTRIES")) {
            if ((int) get(entry, "getWeight") <= 0) continue;
            var matches = new LinkedHashSet<ResourceLocation>();
            for (Object matcher : (List<?>) get(entry, "getTables")) {
                Object pattern = get(matcher, "getEntry");
                for (ResourceLocation table : tableIds) {
                    String key = table.toString();
                    if (pattern instanceof Pattern regex ? regex.matcher(key).matches() : pattern.equals(key)) matches.add(table);
                }
            }
            if (!matches.isEmpty()) items.computeIfAbsent(Set.copyOf(matches), ignored -> new ArrayList<>())
                    .add(((Item) get(entry, "getItem")).getDefaultInstance());
        }
        return items.entrySet().stream().map(entry -> new LootModifierRule(id, conditions, Operation.UNKNOWN_APPEND,
                1, entry.getValue(), null, new Scope(false, entry.getKey(), ""))).toList();
    }

    private static boolean matches(String mod, String version) {
        return ModList.get().getModContainerById(mod)
                .filter(container -> container.getModInfo().getVersion().toString().equals(version)).isPresent();
    }

    private static Object field(Class<?> type, Object instance, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static Object get(Object instance, String name) throws ReflectiveOperationException {
        Method method = instance.getClass().getMethod(name);
        method.setAccessible(true);
        return method.invoke(instance);
    }
}
