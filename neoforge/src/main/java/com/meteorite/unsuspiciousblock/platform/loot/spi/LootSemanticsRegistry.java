package com.meteorite.unsuspiciousblock.platform.loot.spi;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** 将程序注册和服务发现合并为资源代次快照，避免构建过程中改变优先级。 */
public final class LootSemanticsRegistry {
    private static final CopyOnWriteArrayList<LootModifierSemanticsProvider> MODIFIERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<LootConditionSemanticsProvider> CONDITIONS = new CopyOnWriteArrayList<>();

    private static final CopyOnWriteArrayList<PersonalLootProvider> PERSONAL = new CopyOnWriteArrayList<>();

    private LootSemanticsRegistry() {}

    /** 在下次资源代捕获时按修改器类型绑定个人态，不改变公共规则的解析优先级。 */
    @SuppressWarnings("unused")
    public static void registerPersonal(PersonalLootProvider provider) {
        PERSONAL.addIfAbsent(Objects.requireNonNull(provider));
    }

    /** 在下一次捕获生效。相同类型的多个显式提供方会产生冲突诊断。 */
    @SuppressWarnings("unused") // 外部模组与可选联动的注册入口。
    public static void registerModifier(LootModifierSemanticsProvider provider) {
        MODIFIERS.addIfAbsent(Objects.requireNonNull(provider));
    }

    /** 在下一次捕获生效。相同类型的多个显式提供方会产生冲突诊断。 */
    @SuppressWarnings("unused") // 外部模组与可选联动的注册入口。
    public static void registerCondition(LootConditionSemanticsProvider provider) {
        CONDITIONS.addIfAbsent(Objects.requireNonNull(provider));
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

    /** 显式注册优先于服务发现，同优先级冲突交由下一层处理。 */
    public record Snapshot(Map<ResourceLocation, List<Entry<LootModifierSemanticsProvider>>> modifiers,
                           Map<ResourceLocation, List<Entry<LootConditionSemanticsProvider>>> conditions,
                           Map<ResourceLocation, List<Entry<PersonalLootProvider>>> personal) {}

    /** 提供方元数据在捕获时读取一次，后续解析使用同一匹配依据。 */
    public record Entry<T>(Target target, T provider) {}

    /** 在资源代边界捕获提供方，隔离服务加载和元数据读取失败。 */
    public static Snapshot snapshot() {
        return new Snapshot(collect(LootModifierSemanticsProvider.class, MODIFIERS, LootModifierSemanticsProvider::target),
                collect(LootConditionSemanticsProvider.class, CONDITIONS, LootConditionSemanticsProvider::target),
                collect(PersonalLootProvider.class, PERSONAL, PersonalLootProvider::target));
    }

    private static <T> Map<ResourceLocation, List<Entry<T>>> collect(Class<T> service, List<T> registered,
                                                                    Function<T, Target> targetOf) {
        Map<ResourceLocation, List<Entry<T>>> result = new HashMap<>();
        discover(service, targetOf, result);
        Map<ResourceLocation, List<Entry<T>>> explicit = new HashMap<>();
        for (T provider : registered) {
            try {
                collect(explicit, provider, targetOf);
            } catch (LinkageError | RuntimeException | AssertionError failure) {
                report(service, failure);
            }
        }
        result.putAll(explicit);
        result.replaceAll((id, entries) -> List.copyOf(entries));
        return Map.copyOf(result);
    }

    private static <T> void discover(Class<T> service, Function<T, Target> targetOf, Map<ResourceLocation, List<Entry<T>>> result) {
        try {
            var discovered = ServiceLoader.load(service).iterator();
            while (discovered.hasNext()) {
                try {
                    collect(result, discovered.next(), targetOf);
                } catch (ServiceConfigurationError | LinkageError | RuntimeException | AssertionError failure) {
                    report(service, failure);
                }
            }
        } catch (ServiceConfigurationError | LinkageError | RuntimeException | AssertionError failure) {
            report(service, failure);
        }
    }

    private static <T> void collect(Map<ResourceLocation, List<Entry<T>>> result, T provider, Function<T, Target> targetOf) {
        var target = targetOf.apply(provider);
        result.computeIfAbsent(target.typeId(), ignored -> new ArrayList<>()).add(new Entry<>(target, provider));
    }

    private static void report(Class<?> service, Throwable failure) {
        Constants.LOG.warn("{}Failed to discover loot SPI {}: {}", Constants.LOG_TAG, service.getSimpleName(), failure.toString());
    }
}
