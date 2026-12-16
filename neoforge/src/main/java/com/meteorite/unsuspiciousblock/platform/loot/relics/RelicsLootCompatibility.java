package com.meteorite.unsuspiciousblock.platform.loot.relics;

import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootModifierSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Target;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

/** 仅在 Relics 已加载时注册，版本和实例契约由每个资源代的 SPI 解析器核对。 */
public final class RelicsLootCompatibility implements LootModifierSemanticsProvider {
    static final String MOD = "relics";
    static final String PACKAGE = "it.hurts.sskirillss.relics.";
    private static final String SUPPORTED = "[0.12.8]";
    private static final Target TARGET = target("relic_loot");

    private RelicsLootCompatibility() {}

    /** 将公共掉落池和装备效果分别交给公共与个人场景通道。 */
    public static void register() {
        if (!ModList.get().isLoaded(MOD)) return;
        LootSemanticsRegistry.registerModifier(new RelicsLootCompatibility());
        var greed = new GreedLootCompatibility();
        LootSemanticsRegistry.registerModifier(greed);
        LootSemanticsRegistry.registerPersonal(greed);
    }

    static Target target(String type) {
        return new Target(ResourceLocation.fromNamespaceAndPath(MOD, type),
                "unsuspiciousblock:relics/" + type, "1", SUPPORTED);
    }

    static RuleProvenance provenance(Target target) {
        return new RuleProvenance(RuleProvenance.Tier.SPI, target.sourceId(), target.semanticVersion());
    }

    @Override
    public Target target() {
        return TARGET;
    }

    @Override
    public Resolution resolve(ResourceLocation ruleId, IGlobalLootModifier modifier, Supplier<JsonObject> lazyCodecJson,
                              AnalysisContext context) {
        if (!modifier.getClass().getName().equals(RelicLootPool.MODIFIER)) {
            throw new IllegalArgumentException("Unexpected Relics loot modifier " + modifier.getClass());
        }
        var pool = RelicLootPool.capture(context.server());
        return new Resolution(RelicLootRules.compile(pool, context.server(), provenance(TARGET)),
                List.of(pool.token()), null);
    }

    @Override
    public @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
        var server = ServerLifecycleHooks.getCurrentServer();
        return server == null ? null : RelicLootPool.capture(server).token();
    }
}
