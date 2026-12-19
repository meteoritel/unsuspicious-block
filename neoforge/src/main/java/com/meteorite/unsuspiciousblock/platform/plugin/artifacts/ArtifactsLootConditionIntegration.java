package com.meteorite.unsuspiciousblock.platform.plugin.artifacts;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken.Usage;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootConditionSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Target;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 将共用的 Artifacts 条件接入 NeoForge 的代次绑定与失效流程。 */
@SuppressWarnings("unused") // Artifacts 已加载时通过 OptionalModIntegration 实例化。
public final class ArtifactsLootConditionIntegration implements Runnable {
    private static final String VERSION_RANGE = "[13.0.0,14.0.0)";
    private static final String SEMANTIC_VERSION = "1";

    @Override
    public void run() {
        for (String path : List.of(ArtifactsLootConditions.CONFIG_VALUE, ArtifactsLootConditions.RARITY_CHANCE,
                ArtifactsLootConditions.CONFIG_CHANCE, ArtifactsLootConditions.APRIL_FOOLS)) {
            var id = ResourceLocation.fromNamespaceAndPath(ArtifactsLootConditions.MOD_ID, path);
            var target = new Target(id, "usb:artifacts/" + path, SEMANTIC_VERSION, VERSION_RANGE);
            LootSemanticsRegistry.Builtins.condition(new Provider(target));
        }
    }

    private record Provider(Target target) implements LootConditionSemanticsProvider {
        @Override
        public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, AnalysisContext context) {
            return ArtifactsLootConditions.resolve(condition, context.ops());
        }

        @Override
        public Usage stateUsage(DynamicStateToken token) {
            return ArtifactsLootConditions.STATE_USAGE;
        }

        @Override
        public @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
            return ArtifactsLootConditions.currentState(captured);
        }
    }
}
