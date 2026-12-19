package com.meteorite.unsuspiciousblock.platform.loot.spi;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken.Usage;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.function.Function;

/** 在首个服务端资源代前注册，推荐使用 FMLCommonSetupEvent 的主线程工作队列。 */
public final class LootSemanticsRegistry {
    private static final Channel<LootModifierSemanticsProvider> MODIFIERS = new Channel<>("spi",
            LootModifierSemanticsProvider.class, LootModifierSemanticsProvider::target);
    private static final Channel<LootConditionSemanticsProvider> CONDITIONS = new Channel<>("condition_spi",
            LootConditionSemanticsProvider.class, LootConditionSemanticsProvider::target);
    private static final Channel<PersonalLootProvider> PERSONAL = new Channel<>("personal_spi",
            PersonalLootProvider.class, PersonalLootProvider::target);
    private static boolean frozen;

    private LootSemanticsRegistry() {}

    /** 注册外部个人态规则，在下一次资源代捕获时生效。 */
    @SuppressWarnings("unused")
    public static void registerPersonal(PersonalLootProvider provider) {
        PERSONAL.register(provider, Layer.EXTERNAL_EXPLICIT);
    }

    /** 注册外部修改器语义，优先于服务发现。 */
    @SuppressWarnings("unused")
    public static void registerModifier(LootModifierSemanticsProvider provider) {
        MODIFIERS.register(provider, Layer.EXTERNAL_EXPLICIT);
    }

    /** 注册外部条件语义，优先于服务发现。 */
    @SuppressWarnings("unused")
    public static void registerCondition(LootConditionSemanticsProvider provider) {
        CONDITIONS.register(provider, Layer.EXTERNAL_EXPLICIT);
    }

    /** 仅供本模组平台侧可选联动注册最低层候选。 */
    @ApiStatus.Internal
    public static final class Builtins {
        private Builtins() {}

        /** 外部修改器语义均退让时才参与绑定。 */
        public static void modifier(LootModifierSemanticsProvider provider) {
            MODIFIERS.register(provider, Layer.BUILTIN_FALLBACK);
        }

        /** 外部条件未取得归属时才参与绑定。 */
        public static void condition(LootConditionSemanticsProvider provider) {
            CONDITIONS.register(provider, Layer.BUILTIN_FALLBACK);
        }

        /** 公共归属允许内置层时才参与绑定。 */
        public static void personal(PersonalLootProvider provider) {
            PERSONAL.register(provider, Layer.BUILTIN_FALLBACK);
        }
    }

    /** 声明顺序即裁决优先级。 */
    public enum Layer {
        EXTERNAL_EXPLICIT, SERVICE_LOADER, BUILTIN_FALLBACK;

        /** 诊断输出使用与区域设置无关的来源标识。 */
        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** 通过公开注册类型精确匹配，版本范围针对该类型所属模组。 */
    public record Target(ResourceLocation typeId, String sourceId, String semanticVersion,
                         @Nullable String modVersionRange) {
        public Target {
            Objects.requireNonNull(typeId);
            if (sourceId.isBlank() || semanticVersion.isBlank()) {
                throw new IllegalArgumentException("SPI sourceId and semanticVersion must be nonempty");
            }
        }
    }

    /** 绑定器共享当前服务端资源和带注册表的 Codec 操作。 */
    public record AnalysisContext(MinecraftServer server, DynamicOps<JsonElement> ops) {}

    /** 修改器和条件共享令牌契约，同时实现两种提供方时只继承一份默认策略。 */
    public interface StateUsage {
        /** 仅当捕获模型已完整表达该状态的影响时，才可返回 REFRESH_ONLY；两种用途均参与刷新。 */
        default Usage stateUsage(DynamicStateToken token) {
            return Usage.SEMANTIC;
        }
    }

    /** 发现故障可能没有目标类型，按通道独立保留。 */
    public record Snapshot(Map<ResourceLocation, List<Entry<LootModifierSemanticsProvider>>> modifiers,
                           Map<ResourceLocation, List<Entry<LootConditionSemanticsProvider>>> conditions,
                           Map<ResourceLocation, List<Entry<PersonalLootProvider>>> personal,
                           List<Binding> discoveryFailures) {
        public Snapshot(Map<ResourceLocation, List<Entry<LootModifierSemanticsProvider>>> modifiers,
                        Map<ResourceLocation, List<Entry<LootConditionSemanticsProvider>>> conditions,
                        Map<ResourceLocation, List<Entry<PersonalLootProvider>>> personal) {
            this(modifiers, conditions, personal, List.of());
        }
    }

    /** 元数据与来源在资源代捕获时冻结。 */
    public record Entry<T>(Target target, T provider, Layer layer, String kind) {
        public Entry(Target target, T provider) {
            this(target, provider, Layer.EXTERNAL_EXPLICIT, "spi");
        }

        /** 生成带有本候选归属的裁决记录。 */
        public Binding binding(String decision, @Nullable String reason) {
            return new Binding(kind, target.sourceId(), decision, layer.id(), target.semanticVersion(), reason);
        }
    }

    /** 一次冻结所有通道，在锁外调用第三方构造器和元数据方法。 */
    public static Snapshot snapshot() {
        List<Registration<LootModifierSemanticsProvider>> modifiers;
        List<Registration<LootConditionSemanticsProvider>> conditions;
        List<Registration<PersonalLootProvider>> personal;
        synchronized (LootSemanticsRegistry.class) {
            frozen = true;
            modifiers = List.copyOf(MODIFIERS.registrations);
            conditions = List.copyOf(CONDITIONS.registrations);
            personal = List.copyOf(PERSONAL.registrations);
        }
        var failures = new ArrayList<Binding>();
        return new Snapshot(MODIFIERS.collect(modifiers, failures), CONDITIONS.collect(conditions, failures),
                PERSONAL.collect(personal, failures), List.copyOf(failures));
    }

    private record Registration<T>(T provider, Layer layer) {}

    private static final class Channel<T> {
        private final String kind;
        private final Class<T> service;
        private final Function<T, Target> targetOf;
        private final List<Registration<T>> registrations = new ArrayList<>();

        private Channel(String kind, Class<T> service, Function<T, Target> targetOf) {
            this.kind = kind;
            this.service = service;
            this.targetOf = targetOf;
        }

        private void register(T provider, Layer layer) {
            Objects.requireNonNull(provider);
            synchronized (LootSemanticsRegistry.class) {
                if (registrations.stream().noneMatch(item -> item.provider() == provider && item.layer() == layer)) {
                    registrations.add(new Registration<>(provider, layer));
                }
                if (!frozen) {
                    return;
                }
            }
            String source;
            try {
                source = targetOf.apply(provider).sourceId();
            } catch (ServiceConfigurationError | LinkageError | RuntimeException | AssertionError failure) {
                source = provider.getClass().getName() + " (target unavailable: " + failure + ")";
            }
            Constants.LOG.warn("{}Late loot SPI registration for {} ({}): first snapshot already frozen, effective on next resource reload",
                    Constants.LOG_TAG, service.getSimpleName(), source);
        }

        private Map<ResourceLocation, List<Entry<T>>> collect(List<Registration<T>> registered, List<Binding> failures) {
            Map<ResourceLocation, List<Entry<T>>> result = new HashMap<>();
            var candidates = new ArrayList<>(registered);
            try {
                var discovered = ServiceLoader.load(service).iterator();
                while (discovered.hasNext()) {
                    try {
                        candidates.add(new Registration<>(discovered.next(), Layer.SERVICE_LOADER));
                    } catch (ServiceConfigurationError | LinkageError | RuntimeException | AssertionError failure) {
                        report(failures, Layer.SERVICE_LOADER, failure);
                    }
                }
            } catch (ServiceConfigurationError | LinkageError | RuntimeException | AssertionError failure) {
                report(failures, Layer.SERVICE_LOADER, failure);
            }

            candidates.sort(Comparator.comparing(Registration::layer));
            var seen = new IdentityHashMap<T, Layer>();
            for (var candidate : candidates) {
                T provider = candidate.provider();
                if (seen.putIfAbsent(provider, candidate.layer()) != null) {
                    continue;
                }
                try {
                    Target target = targetOf.apply(provider);
                    var entries = result.computeIfAbsent(target.typeId(), ignored -> new ArrayList<>());
                    boolean duplicate = entries.stream().anyMatch(entry -> entry.layer() != candidate.layer()
                            && entry.provider().getClass() == provider.getClass()
                            && entry.target().equals(target));
                    if (!duplicate) {
                        entries.add(new Entry<>(target, provider, candidate.layer(), kind));
                    }
                } catch (ServiceConfigurationError | LinkageError | RuntimeException | AssertionError failure) {
                    report(failures, candidate.layer(), failure);
                }
            }
            result.replaceAll((id, entries) -> List.copyOf(entries));
            return Map.copyOf(result);
        }

        private void report(List<Binding> failures, Layer layer, Throwable failure) {
            Constants.LOG.warn("{}Failed to discover loot SPI {} ({}): {}", Constants.LOG_TAG, service.getSimpleName(),
                    layer.id(), failure.toString());
            failures.add(new Binding(kind, service.getSimpleName(), "discovery_incomplete", layer.id(), null, failure.toString()));
        }
    }
}
