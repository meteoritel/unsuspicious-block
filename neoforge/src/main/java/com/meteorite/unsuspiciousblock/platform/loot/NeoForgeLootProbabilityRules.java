package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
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
        return pipeline.lootRules();
    }

    /** 共享当前资源代条件语义，服务端停止后释放资源引用。 */
    public static @Nullable NeoForgeLootConditionSemantics conditions() {
        var snapshot = current;
        return snapshot == null ? null : snapshot.pipeline().conditions();
    }

    /** 诊断读取保持加载顺序，既有目录无需为查询新增解析工作。 */
    @SuppressWarnings("unused") // 目录诊断入口。
    public static List<NeoForgeLootPipeline.SlotSnapshot> snapshots() {
        var snapshot = current;
        return snapshot == null ? List.of() : snapshot.pipeline().snapshots();
    }

    /** 只清除正在关闭的服务端所拥有的捕获。 */
    @SuppressWarnings("resource") // 服务端生命周期由 NeoForge 管理，这里只核对归属。
    public static void clear(MinecraftServer server) {
        var snapshot = current;
        if (snapshot != null && snapshot.server() == server) current = null;
    }

    /** 旧条件调用方仅消费精确概率。 */
    public static @Nullable Double configurationChance(LootItemCondition condition) {
        var semantics = conditions();
        var result = semantics == null ? null : semantics.resolveCondition(condition);
        return result != null && result.trigger() instanceof ExactChance(var probability) ? probability : null;
    }

    /** 为只需要单个查询表 ID 的公共调用方复用内置绑定。 */
    public static @Nullable ResourceLocation tableCondition(LootItemCondition condition) {
        return NeoForgeLootConditionSemantics.tableId(condition);
    }

    private record Capture(MinecraftServer server, NeoForgeLootPipeline pipeline) {}
}
