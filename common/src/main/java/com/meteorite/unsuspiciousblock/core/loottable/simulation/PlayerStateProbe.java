package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.storage.loot.LootContext;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.meteorite.unsuspiciousblock.platform.services.IAccessoryHelper.Equipped;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 玩家主动触发的当前状态快照：读取手持工具、附魔、幸运以及当前所处世界条件并转为可勾选条件集合；
 * 缺失的组内读取沿用当前选项或签发默认值，独立前提可保留原勾选。
 */
public final class PlayerStateProbe {
    private static final Set<String> READABLE_SCENARIO_TYPES = Set.of(
            "weather_check", "time_check", "entity_properties", "entity_scores");
    private static final String BIOME_FALLBACK_NOTE = "probe_biome_fallback";

    private PlayerStateProbe() {
    }

    /** 状态读取结果：标准化输入与供界面展示的补充提示。 */
    public record Result(SimulationInput input, List<Component> notes) {
    }

    /** 读取玩家当前环境与装备，填入目录允许范围内的合法输入。 */
    public static Result probe(ServerPlayer player, SimulationConstraintCatalog catalog, SimulationInput previous,
                               LootHost host) {
        List<Component> notes = new ArrayList<>();
        var held = player.getMainHandItem();
        ResourceLocation tool = BuiltInRegistries.ITEM.getKey(held.getItem());
        if (catalog.tool(tool) == null) {
            tool = previous.params().toolId();
            notes.add(note("probe_tool"));
        }
        Map<ResourceLocation, Integer> levels = new LinkedHashMap<>(previous.params().toolEnchantments());
        var enchantments = held.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        for (var entry : catalog.enchantmentMaxLevels().entrySet()) {
            int found = 0;
            for (var holder : enchantments.keySet()) {
                if (holder.is(ResourceKey.create(Registries.ENCHANTMENT, entry.getKey()))) {
                    found = enchantments.getLevel(holder);
                }
            }
            if (found > entry.getValue()) {
                notes.add(note("probe_level", entry.getKey().toString()));
            } else {
                levels.put(entry.getKey(), found);
            }
        }
        float luck = player.getLuck();
        if (luck < -5 || luck > 10 || !Float.isFinite(luck)) {
            luck = previous.params().luck();
            notes.add(note("probe_luck"));
        }
        Entity entity = !catalog.baseProfile().fishingContext() ? player : player.fishing;
        LootContext context = LootContextParamFiller.createConditionTestContext(
                player.serverLevel(), player.position(), held, entity, luck);

        Set<String> previousEnabled = Set.copyOf(previous.enabledConditions());
        var world = catalog.worldConstraints();
        var groups = world.probeGroups(catalog.controls(), previous, context);
        Set<String> desired = new LinkedHashSet<>(groups.selected());
        boolean opening = host.actor() == LootHost.Actor.PLAYER
                && !previousEnabled.contains(ConditionOption.negativeId(LootHost.PLAYER_CONTEXT.key()));
        Map<EquipmentRequirement, Equipped> equipment = new LinkedHashMap<>();
        for (ConditionOption option : catalog.conditions()) {
            if (option.inverted() || !option.active(previous.disabledMods())) continue;
            LootConditionInfo info = option.condition();
            var controlled = (Controlled) info.semantics();
            String previousChoice = previousEnabled.contains(option.id())
                    ? option.id() : ConditionOption.negativeId(option.id());
            if (controlled.mode() == Controlled.Control.HYPOTHETICAL
                    || controlled.mode() == Controlled.Control.PLAYER_CONTEXT) {
                var requirement = EquipmentRequirement.from(info);
                Equipped result = requirement == null ? Equipped.UNAVAILABLE
                        : equipment.computeIfAbsent(requirement, needed -> opening
                                && needed.role() != EquipmentRequirement.Role.ATTACKING_ENTITY
                                ? Services.ACCESSORY.equipped(needed.provider(), player, BuiltInRegistries.ITEM.get(needed.item()))
                                : Equipped.UNAVAILABLE);
                if (result == Equipped.ABSENT) {
                    desired.add(ConditionOption.negativeId(option.id()));
                } else if (result == Equipped.PRESENT) {
                    desired.add(option.id());
                } else if (previousEnabled.contains(previousChoice)) {
                    desired.add(previousChoice);
                }
                if (requirement != null && result == Equipped.UNAVAILABLE) {
                    notes.add(note("probe_equipment_unavailable", info.description()));
                }
                continue;
            }
            var source = info.source();
            String type = info.conditionType().getPath();
            Boolean value = switch (source) {
                case LocationCheck check -> LoadedLootLocation.test(player.serverLevel(), player.position(), check);
                case LootWorldCondition condition -> condition.read(context);
                case null, default -> readCondition(info, type, context);
            };
            if (value == null) {
                if (!option.location() && controlled.mode() != Controlled.Control.WORLD
                        && previousEnabled.contains(previousChoice)) {
                    desired.add(previousChoice);
                }
                notes.add(note("probe_missing", info.description()));
            } else if (value) {
                desired.add(option.id());
            } else if (controlled.explicit()) {
                desired.add(ConditionOption.negativeId(option.id()));
            }
        }
        var params = new ScenarioParams(luck, tool, levels);
        var draft = new SimulationInput(List.copyOf(desired), previous.disabledMods(), params, Environment.CONCRETE);
        var alignment = world.alignBiomePartitions(catalog.controls(), draft, groups.biomes());
        if (alignment.usedFallback()) notes.add(note(BIOME_FALLBACK_NOTE));
        var aligned = alignment.input();
        var resolved = catalog.resolve(aligned.enabledConditions(), aligned.disabledMods(), params, aligned.environment());
        if (resolved.isEmpty()) notes.add(note("assist_invalid"));
        return new Result(resolved.orElse(previous), List.copyOf(notes));
    }

    private static @Nullable Boolean readCondition(LootConditionInfo info, String type, LootContext context) {
        var source = info.source();
        if (!info.conditionType().getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE)
                || !READABLE_SCENARIO_TYPES.contains(type) || source == null
                || !source.getReferencedContextParams().stream().allMatch(context::hasParam)) return null;
        try {
            return source.test(context);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Component note(String key, Object... args) {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.simulation." + key, args);
    }
}
