package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture.RuleDependencies;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierRuntimeProfiler;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Diagnostic;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.StaticLootConditions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootResolver.Outer;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootResolver.ResolvedSlot;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootResolver.Slot;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** 以 NeoForge 当前调度顺序向目录发布按表激活的领域规则。 */
public final class NeoForgeLootPipeline {
    private final NeoForgeLootResolver resolver;
    private final List<Slot> slots;
    private final Map<ResourceLocation, IGlobalLootModifier> modifiers;
    private final LootRuleCapture capture;
    private volatile ActiveRules diagnosticSource;

    private NeoForgeLootPipeline(MinecraftServer server) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        var context = new AnalysisContext(server, ops);
        var spi = LootSemanticsRegistry.snapshot();
        var conditions = NeoForgeLootConditionSemantics.capture(context, spi);
        var active = (ActiveLootModifierAccess) LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        modifiers = Map.copyOf(active.unsuspiciousblock$rules());
        var ordered = new ArrayList<Slot>();
        active.unsuspiciousblock$rules().forEach((id, modifier) ->
                ordered.add(new Slot(ordered.size(), id, modifier, new NeoForgeLootCodec(modifier, ops))));
        slots = List.copyOf(ordered);
        var resources = server.getResourceManager();
        resolver = new NeoForgeLootResolver(context, spi,
                new NeoForgeLootTypeTemplates(resources, ops), new LootRuleDeclarations(context, resources));
        long revision = NeoForgeLootConditionSemantics.configRevision();
        var phases = slots.stream().map(slot -> new PhaseSlot(slot, resolver.captureOuter(slot, conditions))).toList();
        diagnosticSource = new ActiveRules(conditions, phases, revision);
        capture = new LootRuleCapture(diagnosticSource);
    }

    Optional<List<ItemStack>> probe(BlackboxLootTrial trial) {
        var modifier = modifiers.get(trial.modifier());
        return modifier == null ? Optional.empty() : NeoForgeBlackboxLootProbe.apply(modifier, trial);
    }

    /** 在服务端线程登记生效槽位。由公共目录通过引用闭包逐次激活。 */
    public static NeoForgeLootPipeline capture(MinecraftServer server) {
        return new NeoForgeLootPipeline(server);
    }

    /** 将当前资源代接入公共目录构建，后续更新使用 LootRuleCapture.refresh 的返回值。 */
    public LootRuleCapture lootRules() {
        return capture;
    }

    /** 与捕获器共享本资源代的条件声明和 SPI 注册快照。 */
    public NeoForgeLootConditionSemantics conditions() {
        return diagnosticSource.conditions;
    }

    /** 调试命令可在任意线程读取已解析槽位。读取快照本身不会解析槽位或调用 Codec。 */
    public List<SlotSnapshot> snapshots() {
        return diagnosticSource.inspected;
    }

    /** 查询指定表或修改器的有序槽位，编码只在显式命令调用时执行。 */
    public List<LootModifierDiagnostics.Slot> inspect(ResourceLocation target) {
        boolean modifierTarget = slots.stream().anyMatch(slot -> slot.id().equals(target));
        return diagnosticSource.inspect(target, modifierTarget);
    }

    /** 提供当前资源代的稳定修改器到 Codec 类型映射，不触发规则求解或修改器执行。 */
    public Map<ResourceLocation, ResourceLocation> modifierTypes() {
        var result = new LinkedHashMap<ResourceLocation, ResourceLocation>();
        for (var slot : slots) {
            var type = slot.codec().type().id();
            if (type != null) result.put(slot.id(), type);
        }
        return Map.copyOf(result);
    }

    /** 对已加载的修改器或类型按需编码，第三方 apply 不会被调用。 */
    public @Nullable LootModifierDiagnostics.DraftSource draft(ResourceLocation identifier) {
        boolean modifierTarget = slots.stream().anyMatch(slot -> slot.id().equals(identifier));
        var matches = slots.stream().filter(slot -> modifierTarget
                ? slot.id().equals(identifier) : identifier.equals(slot.codec().type().id())).toList();
        if (matches.isEmpty()) return null;
        var selected = matches.getFirst();
        var encoding = selected.codec().reader().encode();
        if (encoding.canonical() == null) return null;
        var profiles = LootModifierRuntimeProfiler.profiles(identifier);
        return new LootModifierDiagnostics.DraftSource(selected.id(), selected.codec().type().id(),
                encoding.canonical(), !modifierTarget, profiles);
    }

    /** 以零起始调度序位定位规则，Codec 字段在对应输入已解析时可用。 */
    public record SlotSnapshot(int index, ResourceLocation id, @Nullable ResourceLocation codecType,
                               RuleProvenance provenance, TableScope outerScope, @Nullable String codecDigest,
                               List<Diagnostic> diagnostics) {
        public SlotSnapshot {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    private final class ActiveRules implements LootRuleCapture.Provider {
        private final NeoForgeLootConditionSemantics conditions;
        private final List<PhaseSlot> slots;
        private final Set<PhaseSlot> configurationSlots = new LinkedHashSet<>();
        private final Set<PhaseSlot> dynamicSlots = new LinkedHashSet<>();
        private final Set<ResourceLocation> tracked = new LinkedHashSet<>();
        private final Map<LootModifierRule, RuleDependencies> semantic = new IdentityHashMap<>();
        private long checkedConfigRevision;
        private volatile List<LootModifierRule> published = List.of();
        private volatile List<SlotSnapshot> inspected = List.of();

        private ActiveRules(NeoForgeLootConditionSemantics conditions, List<PhaseSlot> slots, long revision) {
            this.conditions = conditions;
            this.slots = slots;
            checkedConfigRevision = revision;
            slots.forEach(this::watch);
        }

        @Override
        public List<LootModifierRule> rules() {
            return published;
        }

        @Override
        public StaticLootConditions conditions(DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions) {
            return conditions.authority();
        }

        @Override
        public LootConditionDescriptions descriptions(ResourceManager manager) {
            return conditions.descriptions();
        }

        @Override
        public LootRuleCapture.Activation ensureScope(Set<ResourceLocation> tables) {
            tracked.addAll(tables);
            boolean changed = false;
            for (var slot : slots) {
                if (slot.resolved != null) continue;
                if (!shouldActivate(slot.phase, tables)) continue;
                activate(slot);
                changed = true;
            }
            if (changed) publish();
            return new LootRuleCapture.Activation(published, changed);
        }

        private boolean shouldActivate(Outer phase, Set<ResourceLocation> tables) {
            if (phase.reduction().activeScope().isEmpty()) {
                return !tables.isEmpty() && (phase.reduction().potentialScope().isEmpty()
                        || tables.stream().anyMatch(phase.reduction().potentialScope()::includes));
            }
            return tables.stream().anyMatch(phase.reduction().activeScope()::includes);
        }

        @Override
        public boolean inputsChanged(Set<ResourceLocation> activeTables) {
            boolean checkConfig = checkedConfigRevision != NeoForgeLootConditionSemantics.configRevision();
            return conditions.publishedInputsChanged(checkConfig)
                    || watchedSlots(checkConfig).stream().anyMatch(slot -> needsRefresh(slot, activeTables, checkConfig));
        }

        @Override
        public LootRuleCapture refresh(LootRuleCapture previous, Set<ResourceLocation> activeTables) {
            long revision = NeoForgeLootConditionSemantics.configRevision();
            boolean checkConfig = checkedConfigRevision != revision;
            var changed = new LinkedHashSet<Slot>();
            watchedSlots(checkConfig).stream().filter(slot -> needsRefresh(slot, activeTables, checkConfig))
                    .map(slot -> slot.slot).forEach(changed::add);
            boolean configChanged = conditions.publishedInputsChanged(checkConfig)
                    || checkConfig && slots.stream().filter(slot -> slot.resolved == null)
                    .filter(slot -> activeTables.stream().anyMatch(slot.phase.reduction().potentialScope()::includes))
                    .anyMatch(slot -> slot.phase.reduction().dependencies().stream()
                            .anyMatch(dependency -> dependency.changed(true)));
            if (configChanged) {
                slots.stream().filter(slot -> slot.resolved == null)
                        .filter(slot -> activeTables.stream().anyMatch(slot.phase.reduction().potentialScope()::includes))
                        .filter(slot -> slot.phase.reduction().dependencies().stream().anyMatch(dependency -> dependency.changed(true)))
                        .map(slot -> slot.slot).forEach(changed::add);
            }
            if (changed.isEmpty() && !configChanged) {
                checkedConfigRevision = revision;
                return previous;
            }
            var fresh = conditions.freshSnapshot();
            var nextSlots = slots.stream().map(PhaseSlot::copy).toList();
            var next = new ActiveRules(fresh, List.copyOf(nextSlots), revision);
            next.tracked.addAll(tracked);
            next.tracked.addAll(activeTables);
            for (var slot : changed) {
                var replacement = nextSlots.get(slot.index());
                boolean wasResolved = replacement.resolved != null;
                replacement.phase = resolver.captureOuter(replacement.slot, fresh);
                replacement.resolved = null;
                next.watch(replacement);
                if (wasResolved || shouldActivate(replacement.phase, next.tracked)) next.activate(replacement);
            }
            next.publish();
            diagnosticSource = next;
            return new LootRuleCapture(next);
        }

        private Set<PhaseSlot> watchedSlots(boolean checkConfig) {
            if (!checkConfig || configurationSlots.isEmpty()) return dynamicSlots;
            var all = new LinkedHashSet<>(configurationSlots);
            all.addAll(dynamicSlots);
            return all;
        }

        private boolean needsRefresh(PhaseSlot slot, Set<ResourceLocation> activeTables, boolean checkConfig) {
            if (activeTables.stream().noneMatch(slot.phase.reduction().potentialScope()::includes)) return false;
            if (slot.resolved != null) return slot.resolved.changed(checkConfig);
            return slot.phase.reduction().dependencies().stream().anyMatch(dependency -> dependency.changed(checkConfig));
        }

        private void activate(PhaseSlot slot) {
            slot.resolved = resolver.resolve(slot.slot, slot.phase, conditions, slot.slot.codec().reader());
            slot.phase = slot.resolved.outer();
            watch(slot);
        }

        private void watch(PhaseSlot slot) {
            configurationSlots.remove(slot);
            dynamicSlots.remove(slot);
            if (slot.phase.reduction().potentialScope().isEmpty()) return;
            var dependencies = slot.resolved == null ? slot.phase.reduction().dependencies() : slot.resolved.dependencies();
            for (var dependency : dependencies) {
                if (dependency.currentState() == null) continue;
                if (dependency.config() == null) dynamicSlots.add(slot);
                else configurationSlots.add(slot);
            }
            if (slot.resolved != null && !slot.resolved.tokens().isEmpty()) dynamicSlots.add(slot);
        }

        @Override
        public LootRuleCapture.Stats stats() {
            int compiled = published.size();
            return new LootRuleCapture.Stats(slots.size(), compiled, slots.size() - compiled);
        }

        @Override
        public RuleDependencies dependencies(LootModifierRule rule) {
            var dependencies = semantic.get(rule);
            return dependencies == null ? LootRuleCapture.Provider.super.dependencies(rule) : dependencies;
        }

        @Override
        public @Nullable LootCacheDigest nativeChain(Predicate<ResourceLocation> allowed) {
            // 原生 FULL 绕过建模分支，必须核验全部槽位。
            var chain = new ArrayList<LootCacheDigest>(slots.size());
            for (var slot : slots) {
                var resolved = slot.resolved;
                if (!allowed.test(slot.slot.id()) || resolved == null) return null;
                var rule = resolved.rule();
                var domain = rule.domain();
                var codec = resolved.snapshot().codecDigest();
                var ownerVersion = ModVersionRange.installed(rule.owner());
                var instanceVersion = ModVersionRange.installed(rule.id().getNamespace());
                if (!domain.cacheable() || codec == null || codec.isBlank()
                        || ownerVersion == null || instanceVersion == null) return null;
                chain.add(LootCacheDigest.of(out -> {
                    out.text(rule.id().toString());
                    out.text(rule.owner());
                    out.text(ownerVersion);
                    out.text(instanceVersion);
                    out.text(domain.provenance().semanticVersion());
                    out.text(codec);
                    out.integer(domain.stateTokens().size());
                    for (var token : domain.stateTokens()) {
                        out.text(token.namespace());
                        out.text(token.key());
                        out.text(token.digest());
                    }
                }));
            }
            return LootCacheDigest.of(out -> chain.forEach(out::digest));
        }

        private void publish() {
            var rules = new ArrayList<LootModifierRule>();
            var snapshots = new ArrayList<SlotSnapshot>();
            for (var slot : slots) {
                if (slot.resolved == null) continue;
                semantic.put(slot.resolved.rule(), slot.resolved.semantic());
                rules.add(slot.resolved.rule());
                snapshots.add(slot.resolved.snapshot());
            }
            published = List.copyOf(rules);
            inspected = List.copyOf(snapshots);
        }

        private List<LootModifierDiagnostics.Slot> inspect(ResourceLocation target, boolean modifierTarget) {
            var result = new ArrayList<LootModifierDiagnostics.Slot>();
            for (var entry : slots) {
                var slot = entry.slot;
                if (modifierTarget && !slot.id().equals(target)) {
                    continue;
                }
                var reader = slot.codec().reader();
                var resolved = entry.resolved;
                if (resolved == null) {
                    if (!modifierTarget && !entry.phase.reduction().potentialScope().includes(target)) {
                        continue;
                    }
                    // 诊断临时解析不改变目录闭包或已发布的依赖监听。
                    resolved = resolver.resolve(slot, entry.phase, conditions, reader);
                }
                var rule = resolved.rule();
                if (!modifierTarget && !rule.domain().scope().includes(target)) {
                    continue;
                }

                var diagnostics = new ArrayList<String>();
                rule.diagnostics().stream().map(Diagnostic::message).forEach(diagnostics::add);
                var encoding = reader.encode();
                if (encoding.failure() != null && rule.diagnostics().stream().noneMatch(d -> d.stage().equals("codec_encoding"))) {
                    diagnostics.add("codec_encoding: " + encoding.failure());
                }
                var outer = resolved.outer();
                var summaries = outer.conditions().stream().map(NeoForgeLootPipeline::conditionSummary).toList();
                result.add(new LootModifierDiagnostics.Slot(slot.index(), slot.id(), slot.codec().type().id(),
                        rule.domain().provenance(), outer.reduction().activeScope(), summaries,
                        outer.reduction().chanceUpperBound(), encoding.digest(), rule.domain().cacheable(), true,
                        encoding.canonical(), diagnostics, resolved.bindings()));
            }
            return List.copyOf(result);
        }
    }

    private static String conditionSummary(LootItemCondition condition) {
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        return (id == null ? "unknown" : id.toString()) + " " + condition;
    }

    private static final class PhaseSlot {
        private final Slot slot;
        private Outer phase;
        private @Nullable ResolvedSlot resolved;

        private PhaseSlot(Slot slot, Outer phase) {
            this.slot = slot;
            this.phase = phase;
        }

        private PhaseSlot copy() {
            var copy = new PhaseSlot(slot, phase);
            copy.resolved = resolved;
            return copy;
        }
    }

}
