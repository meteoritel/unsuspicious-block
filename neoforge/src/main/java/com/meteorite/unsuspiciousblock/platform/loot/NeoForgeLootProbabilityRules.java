package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import java.util.Optional;
import net.minecraft.world.item.ItemStack;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierRuntimeProfiler;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 将目录捕获、条件查询和槽位诊断绑定到同一资源代。 */
public final class NeoForgeLootProbabilityRules {
    private static volatile @Nullable Capture current;

    private NeoForgeLootProbabilityRules() {}

    /** 目录切换服务端资源代时按加载顺序登记新管线。 */
    public static LootRuleCapture capture(MinecraftServer server) {
        var pipeline = NeoForgeLootPipeline.capture(server);
        current = new Capture(server, pipeline);
        LootModifierRuntimeProfiler.resourceGenerationChanged(pipeline.modifierTypes());
        return pipeline.lootRules();
    }

    /** 共享当前资源代条件语义，服务端停止后释放资源引用。 */
    public static @Nullable NeoForgeLootConditionSemantics conditions() {
        var snapshot = current;
        return snapshot == null ? null : snapshot.pipeline().conditions();
    }

    /** 只回放请求所属服务端当前代次的活跃槽。 */
    @SuppressWarnings("resource")
    public static Optional<List<ItemStack>> probe(BlackboxLootTrial trial) {
        var snapshot = current;
        if (snapshot == null || snapshot.server() != trial.site().level().getServer()) {
            return Optional.empty();
        }
        return snapshot.pipeline().probe(trial);
    }

    /** 诊断读取保持加载顺序，既有目录无需为查询新增解析工作。 */
    @SuppressWarnings("unused") // 目录诊断入口。
    public static List<NeoForgeLootPipeline.SlotSnapshot> snapshots() {
        var snapshot = current;
        return snapshot == null ? List.of() : snapshot.pipeline().snapshots();
    }

    /** 仅允许当前服务端读取本资源代的有序 GLM 诊断槽位。 */
    @SuppressWarnings("resource") // 只核对调用服务端归属，资源生命周期由事件总线管理。
    public static List<LootModifierDiagnostics.Slot> inspect(MinecraftServer server, ResourceLocation target) {
        var snapshot = current;
        return snapshot == null || snapshot.server() != server ? List.of()
                : snapshot.pipeline().inspect(target);
    }

    /** 按需读取指定 GLM 或 Codec 类型的安全编码草案来源。 */
    @SuppressWarnings("resource") // 只核对调用服务端归属，资源生命周期由事件总线管理。
    public static @Nullable LootModifierDiagnostics.DraftSource draft(MinecraftServer server,
                                                                        ResourceLocation identifier) {
        var snapshot = current;
        return snapshot == null || snapshot.server() != server ? null : snapshot.pipeline().draft(identifier);
    }

    /** 只清除正在关闭的服务端所拥有的捕获。 */
    @SuppressWarnings("resource") // 服务端生命周期由 NeoForge 管理，这里只核对归属。
    public static void clear(MinecraftServer server) {
        var snapshot = current;
        if (snapshot != null && snapshot.server() == server) current = null;
    }

    private record Capture(MinecraftServer server, NeoForgeLootPipeline pipeline) {}
}
