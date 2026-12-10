package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks;
import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;

/**
 * 通过 {@link LootTableEvents#MODIFY} 为钓鱼父表追加泥底打捞注入池，
 * 让玩法抽取与目录分析从生效的原生表读取同一入口门槛。
 */
public final class FishingLootInjection {

    private FishingLootInjection() {
    }

    /** 在 Fabric 战利品表修改事件上挂接注入池。 */
    public static void register() {
        LootTableEvents.MODIFY.register((lootTableId, tableBuilder, source, registries) -> {
            if (!lootTableId.location().equals(RuntimeLootLinks.FISHING_TABLE)) {
                return;
            }
            // 资格与概率都由父表的 pool 条件表达，子表自己的数据只描述"进来之后产出什么"
            LootPool pool = LootPool.lootPool()
                    .setRolls(ConstantValue.exactly(1.0f))
                    .add(NestedLootTable.lootTableReference(RuntimeLootLinks.MUD_DREDGING_TABLE_KEY))
                    .when(RuntimeLootLinks.MUD_DREDGING_GATE.condition(registries))
                    .build();
            tableBuilder.pool(pool);
        });
    }
}
