package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.Active;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.Context;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.Snapshot;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule.State;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload.Entry;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload.Status;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.meteorite.unsuspiciousblock.platform.services.IAccessoryHelper.WornSlot;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 仅保留值和列表语义。玩家、库存与提供方读取上下文的生命周期止于本次捕获。 */
record PersonalLootSnapshot(String digest, List<Entry> entries, Map<ResourceLocation, BranchModel> effects,
                            Map<ResourceLocation, Reading> readings) {
    private record Token(List<String> slots, String state) {}
    private record Reading(@Nullable Token token, Snapshot snapshot) {}

    static PersonalLootSnapshot capture(ServerPlayer player, LootInvocationRef ref, LootInvocationPlan plan,
                                        @Nullable PersonalLootSnapshot previous) {
        var queried = new HashMap<EquipmentRequirement, List<WornSlot>>();
        var readings = new LinkedHashMap<ResourceLocation, Reading>();
        var entries = new ArrayList<Entry>();
        var effects = new LinkedHashMap<ResourceLocation, BranchModel>();
        for (var modifier : plan.modifiers()) {
            var rule = modifier.personal();
            if (rule == null || !rule.scope().includes(plan.modifierTable())) {
                continue;
            }
            var role = plan.host().playerRole(rule.equipment().role());
            if (role == null) {
                continue;
            }
            var slots = queried.computeIfAbsent(rule.equipment(), equipment ->
                    Services.ACCESSORY.wornSlots(equipment.provider(), player, equipment.item()).orElse(List.of()));
            if (slots.isEmpty()) {
                continue;
            }
            var id = modifier.id();
            var context = new Context(player, plan.address(), plan.host(), role, slots);
            var prior = previous == null ? null : previous.readings().get(id);
            var reading = read(id, rule, context, prior);
            readings.put(id, reading);
            if (reading.snapshot() == State.NOT_APPLICABLE) {
                continue;
            }
            Status status;
            String value = "";
            if (reading.snapshot() instanceof Active(var branches, var summary)) {
                effects.put(id, branches);
                value = summary;
                status = Status.ACTIVE;
            } else {
                status = reading.snapshot() == State.INACTIVE ? Status.INACTIVE : Status.UNREADABLE;
            }
            entries.add(new Entry(id, role, rule.nameKey(), rule.scopeKey(), status, value));
        }
        if (previous != null && previous.readings().equals(readings)) {
            return previous;
        }
        var digest = LootCacheDigest.of(out -> {
            out.text(ref.toString());
            out.text(plan.input().key());
            out.text(plan.host().toString());
            out.text(player.level().dimension().location().toString());
            readings.forEach((id, reading) -> {
                out.text(id.toString());
                var token = reading.token();
                if (token != null) {
                    out.integer(token.slots().size());
                    token.slots().forEach(out::text);
                    out.text(token.state());
                }
            });
            for (var entry : entries) {
                out.text(entry.modifier().toString());
                out.text(entry.role().name());
                out.text(entry.status().name());
                out.text(entry.value());
            }
        });
        return new PersonalLootSnapshot(digest.toString(), List.copyOf(entries), Map.copyOf(effects), Map.copyOf(readings));
    }

    private static Reading read(ResourceLocation id, PersonalLootRule rule, Context context, @Nullable Reading prior) {
        try {
            var slots = context.slots().stream().map(WornSlot::address).sorted().toList();
            var token = new Token(slots, Objects.requireNonNull(rule.reader().token(context)));
            if (prior != null && token.equals(prior.token())) {
                return prior;
            }
            return new Reading(token, Objects.requireNonNull(rule.reader().read(context)));
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            if (prior == null || prior.token() != null) {
                Constants.LOG.debug("{}Personal loot snapshot unavailable for {}", Constants.LOG_TAG, id, failure);
            }
            return new Reading(null, State.UNREADABLE);
        }
    }
}
