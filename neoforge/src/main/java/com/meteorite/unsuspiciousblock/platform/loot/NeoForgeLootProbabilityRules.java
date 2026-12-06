package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture.Activation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture.Stats;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.neoforged.neoforge.common.loot.AddTableLootModifier;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 在 NeoForge 侧按追踪范围懒捕获活跃修改器，避免未追踪表的 GLM 进入字节码解析。 */
public final class NeoForgeLootProbabilityRules {
    private NeoForgeLootProbabilityRules() {}

    /** 按 NeoForge 管理器实际遍历顺序建立轻量索引，真正编译推迟到表进入追踪范围时执行。 */
    public static LootRuleCapture capture(MinecraftServer server) {
        var declarations = new NeoForgeLootRuleDeclarations(server);
        List<ActiveModifier> activeModifiers = active();
        List<Slot> slots = new ArrayList<>(activeModifiers.size());
        for (int index = 0; index < activeModifiers.size(); index++) {
            slots.add(classify(server, index, activeModifiers.get(index)));
        }
        return new LootRuleCapture(new LazyCaptureProvider(server, declarations, slots));
    }

    private static Slot classify(MinecraftServer server, int index, ActiveModifier active) {
        LootModifierRule builtIn = builtInRule(server, active.id(), active.modifier());
        if (builtIn != null) {
            Set<ResourceLocation> scoped = restrictedTables(builtIn.conditions());
            if (scoped != null && scoped.isEmpty()) {
                return Slot.never(index, active);
            }
            return Slot.builtIn(index, active, builtIn, scoped);
        }
        Set<ResourceLocation> scoped = outerRestrictedTables(active.modifier());
        if (scoped != null) {
            return scoped.isEmpty() ? Slot.never(index, active) : Slot.scoped(index, active, scoped);
        }
        return Slot.unrestricted(index, active);
    }

    private static @Nullable Set<ResourceLocation> outerRestrictedTables(IGlobalLootModifier modifier) {
        if (!(modifier instanceof LootModifier)) return null;
        try {
            if (modifier.getClass().getMethod("apply", ObjectArrayList.class, LootContext.class)
                    .getDeclaringClass() != LootModifier.class) {
                return null;
            }
        } catch (NoSuchMethodException | SecurityException ignored) {
            return null;
        }
        LootItemCondition[] conditions = ((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions();
        return restrictedTables(List.of(conditions));
    }

    private static @Nullable Set<ResourceLocation> restrictedTables(List<LootItemCondition> conditions) {
        Set<ResourceLocation> intersection = null;
        for (LootItemCondition condition : conditions) {
            Set<ResourceLocation> current = restrictedTables(condition);
            if (current == null) continue;
            if (intersection == null) intersection = new HashSet<>(current);
            else intersection.retainAll(current);
        }
        return intersection;
    }

    private static @Nullable Set<ResourceLocation> restrictedTables(LootItemCondition condition) {
        ResourceLocation id = tableCondition(condition);
        if (id != null) return Set.of(id);
        if (condition instanceof LootItemRandomChanceCondition(var value) && value instanceof ConstantValue(float chance)
                && chance <= 0.0F) {
            return Set.of();
        }
        return switch (condition) {
            case AllOfCondition all -> restrictedTables(all.terms);
            case AnyOfCondition any -> {
                Set<ResourceLocation> union = new HashSet<>();
                for (LootItemCondition term : any.terms) {
                    Set<ResourceLocation> part = restrictedTables(term);
                    if (part == null) yield null;
                    union.addAll(part);
                }
                yield union;
            }
            default -> null;
        };
    }

    private static Compiled compileSlot(MinecraftServer server, NeoForgeLootRuleDeclarations declarations,
                                        ActiveModifier active, Set<ResourceLocation> tableScope) {
        var inputs = new LootModifierInputs();
        var rule = LootModifierCompiler.compile(server, active.id(), active.modifier(), inputs, tableScope)
                .map(compiled -> declarations.complete(compiled, active.modifier(), tableScope));
        return new Compiled(rule, inputs);
    }

    private static List<ActiveModifier> active() {
        var manager = LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        Map<IGlobalLootModifier, ArrayDeque<ResourceLocation>> ids = new IdentityHashMap<>();
        ((ActiveLootModifierAccess) manager).unsuspiciousblock$rules().forEach((id, modifier) ->
                ids.computeIfAbsent(modifier, ignored -> new ArrayDeque<>()).addLast(id));
        List<ActiveModifier> ordered = new ArrayList<>();
        for (IGlobalLootModifier modifier : manager.getAllLootMods()) {
            var keys = ids.get(modifier);
            ResourceLocation id = keys == null ? null : keys.pollFirst();
            if (id == null) {
                id = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unidentified_glm/" + ordered.size());
                Constants.LOG.warn("{}NeoForge did not provide a GLM resource ID for {}", Constants.LOG_TAG, modifier.getClass().getName());
            }
            ordered.add(new ActiveModifier(id, modifier));
        }
        return ordered;
    }

    private enum ScopeKind { NEVER, BUILTIN, SCOPED, UNRESTRICTED }

    private record ActiveModifier(ResourceLocation id, IGlobalLootModifier modifier) {}

    private record Compiled(Optional<LootModifierRule> rule, LootModifierInputs inputs) {}

    private static final class Slot {
        private final int index;
        private final ActiveModifier active;
        private final ScopeKind kind;
        private final @Nullable Set<ResourceLocation> restrictedTables;
        private boolean compiled;
        private @Nullable LootModifierRule rule;
        private @Nullable LootModifierInputs inputs;

        private Slot(int index, ActiveModifier active, ScopeKind kind, @Nullable Set<ResourceLocation> restrictedTables) {
            this.index = index;
            this.active = active;
            this.kind = kind;
            this.restrictedTables = restrictedTables == null ? null : Set.copyOf(restrictedTables);
        }

        private static Slot never(int index, ActiveModifier active) {
            return new Slot(index, active, ScopeKind.NEVER, Set.of());
        }

        private static Slot builtIn(int index, ActiveModifier active, LootModifierRule rule,
                                    @Nullable Set<ResourceLocation> restrictedTables) {
            Slot slot = new Slot(index, active, ScopeKind.BUILTIN, restrictedTables);
            slot.compiled = true;
            slot.rule = rule;
            return slot;
        }

        private static Slot scoped(int index, ActiveModifier active, Set<ResourceLocation> restrictedTables) {
            return new Slot(index, active, ScopeKind.SCOPED, restrictedTables);
        }

        private static Slot unrestricted(int index, ActiveModifier active) {
            return new Slot(index, active, ScopeKind.UNRESTRICTED, null);
        }

        private Slot copyState() {
            Slot clone = new Slot(index, active, kind, restrictedTables);
            clone.compiled = this.compiled;
            clone.rule = this.rule;
            clone.inputs = this.inputs;
            return clone;
        }

        private void apply(Compiled result) {
            this.compiled = true;
            this.rule = result.rule().orElse(null);
            this.inputs = result.inputs();
        }

        private boolean hasChangedInputs(Set<ResourceLocation> activeTables) {
            if (!compiled || inputs == null) return false;
            if (!activeTables.isEmpty() && kind != ScopeKind.UNRESTRICTED
                    && (restrictedTables == null || Collections.disjoint(restrictedTables, activeTables))) {
                return false;
            }
            return inputs.changed();
        }
    }

    private static final class LazyCaptureProvider implements LootRuleCapture.Provider {
        private final MinecraftServer server;
        private final NeoForgeLootRuleDeclarations declarations;
        private final List<Slot> slots;
        private final Map<ResourceLocation, List<Slot>> scopedByTable = new HashMap<>();
        private final List<Slot> unrestrictedSlots = new ArrayList<>();
        private final Set<ResourceLocation> unrestrictedDomain = new LinkedHashSet<>();
        private List<LootModifierRule> activeRules;

        private LazyCaptureProvider(MinecraftServer server, NeoForgeLootRuleDeclarations declarations,
                                    List<Slot> slots) {
            this(server, declarations, slots, Set.of());
        }

        private LazyCaptureProvider(MinecraftServer server, NeoForgeLootRuleDeclarations declarations,
                                    List<Slot> slots, Set<ResourceLocation> initialDomain) {
            this.server = server;
            this.declarations = declarations;
            this.slots = slots;
            this.unrestrictedDomain.addAll(initialDomain);
            for (Slot slot : slots) {
                switch (slot.kind) {
                    case SCOPED -> {
                        if (slot.restrictedTables != null) {
                            for (ResourceLocation table : slot.restrictedTables) {
                                scopedByTable.computeIfAbsent(table, ignored -> new ArrayList<>()).add(slot);
                            }
                        }
                    }
                    case UNRESTRICTED -> unrestrictedSlots.add(slot);
                    case NEVER, BUILTIN -> {}
                }
            }
            this.activeRules = collectActiveRules();
        }

        @Override
        public List<LootModifierRule> rules() {
            return activeRules;
        }

        @Override
        public Activation ensureScope(Set<ResourceLocation> tables) {
            if (tables.isEmpty()) {
                return new Activation(activeRules, false);
            }
            boolean changed = false;
            for (ResourceLocation table : tables) {
                List<Slot> candidates = scopedByTable.get(table);
                if (candidates == null) continue;
                for (Slot slot : candidates) {
                    if (slot.compiled) continue;
                    // 外层表限定型 GLM 仅在命中追踪表时按其限定表集编译一次并复用。
                    slot.apply(compileSlot(server, declarations, slot.active, slot.restrictedTables));
                    changed = true;
                }
            }
            if (!unrestrictedSlots.isEmpty() && !unrestrictedDomain.containsAll(tables)) {
                unrestrictedDomain.addAll(tables);
                Set<ResourceLocation> domainSnapshot = Set.copyOf(unrestrictedDomain);
                for (Slot slot : unrestrictedSlots) {
                    slot.apply(compileSlot(server, declarations, slot.active, domainSnapshot));
                }
                changed = true;
            }
            if (changed) {
                activeRules = collectActiveRules();
            }
            return new Activation(activeRules, changed);
        }

        @Override
        public boolean inputsChanged(Set<ResourceLocation> activeTables) {
            if (activeTables.isEmpty()) return false;
            for (Slot slot : slots) {
                if (slot.hasChangedInputs(activeTables)) return true;
            }
            return false;
        }

        @Override
        public LootRuleCapture refresh(LootRuleCapture previous, Set<ResourceLocation> activeTables) {
            if (activeTables.isEmpty()) return previous;
            List<Slot> nextSlots = null;
            Set<ResourceLocation> domainSnapshot = Set.copyOf(unrestrictedDomain);
            for (int index = 0; index < slots.size(); index++) {
                Slot slot = slots.get(index);
                if (!slot.hasChangedInputs(activeTables)) continue;
                if (nextSlots == null) {
                    nextSlots = new ArrayList<>(slots.size());
                    for (Slot existing : slots) nextSlots.add(existing.copyState());
                }
                Set<ResourceLocation> scope = slot.kind == ScopeKind.SCOPED && slot.restrictedTables != null
                        ? slot.restrictedTables : domainSnapshot;
                nextSlots.get(index).apply(compileSlot(server, declarations, slot.active, scope));
            }
            if (nextSlots == null) return previous;
            return new LootRuleCapture(new LazyCaptureProvider(server, declarations, nextSlots, domainSnapshot));
        }

        @Override
        public Stats stats() {
            int compiled = 0;
            for (Slot slot : slots) {
                if (slot.compiled) compiled++;
            }
            return new Stats(slots.size(), compiled, slots.size() - compiled);
        }

        private List<LootModifierRule> collectActiveRules() {
            List<LootModifierRule> result = new ArrayList<>();
            for (Slot slot : slots) {
                if (slot.compiled && slot.rule != null) {
                    result.add(slot.rule);
                }
            }
            return List.copyOf(result);
        }
    }

    private static @Nullable LootModifierRule builtInRule(MinecraftServer server, ResourceLocation id,
            IGlobalLootModifier modifier) {
        Class<?> type = modifier.getClass();
        if (type == AddItemLootModifier.class) return ((AddItemLootModifier) modifier).probabilityRule(id);
        if (type == InjectItemLootModifier.class) return ((InjectItemLootModifier) modifier).probabilityRule(id);
        if (type == AddTableLootModifier.class) {
            var conditions = ((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions();
            return new LootModifierRule(id, List.of(conditions), Operation.APPEND_SPLIT_TABLE, 1, List.of(),
                    ((AddTableLootModifier) modifier).table().location());
        }
        if (type == FishingLootModifier.class) {
            var conditions = ((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions();
            var gates = new ArrayList<>(List.of(conditions));
            gates.add(RuntimeLootLinks.MUD_DREDGING_GATE.condition(server.registryAccess()));
            return new LootModifierRule(id, gates, Operation.APPEND_FRESH_RAW_TABLE, 1, List.of(),
                    RuntimeLootLinks.MUD_DREDGING_TABLE);
        }
        return null;
    }

    /** 读取已知第三方条件的当前配置值。 */
    public static @Nullable Double configurationChance(LootItemCondition condition) {
        return LootModifierCompiler.configurationChance(condition);
    }

    /** 从 NeoForge 原生条件读取查询表 ID。 */
    public static @Nullable ResourceLocation tableCondition(LootItemCondition condition) {
        if (condition.getClass() != LootTableIdCondition.class) return null;
        var encoded = LootTableIdCondition.CODEC.codec().encodeStart(JsonOps.INSTANCE, (LootTableIdCondition) condition)
                .getOrThrow();
        return ResourceLocation.parse(encoded.getAsJsonObject().get("loot_table_id").getAsString());
    }
}
