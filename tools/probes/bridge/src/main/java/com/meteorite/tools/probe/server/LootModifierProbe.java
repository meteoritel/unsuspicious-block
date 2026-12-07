package com.meteorite.tools.probe.server;

import com.meteorite.unsuspiciousblock.platform.mixin.loot.ActiveLootModifierAccess;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 战利品专项读取 NeoForge 当前资源代次的实际修改器实例。 */
public final class LootModifierProbe {
    private LootModifierProbe() {}

    /** 返回正在使用的实例，供独立夹具和类加载审计比对。 */
    public static Map<ResourceLocation, IGlobalLootModifier> active() {
        var manager = LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        return Collections.unmodifiableMap(new LinkedHashMap<>(((ActiveLootModifierAccess) manager).unsuspiciousblock$rules()));
    }

    /** 按真实调用顺序返回正在使用的修改器资源 ID。 */
    public static List<String> activeOrder() {
        var manager = LootModifierManagerAccess.unsuspiciousblock$getLootModifierManager();
        var ids = new IdentityHashMap<IGlobalLootModifier, ResourceLocation>();
        ((ActiveLootModifierAccess) manager).unsuspiciousblock$rules().forEach((id, modifier) -> ids.put(modifier, id));
        return manager.getAllLootMods().stream().map(modifier -> {
            var id = ids.get(modifier);
            if (id == null) throw new IllegalStateException("Active modifier has no resource ID");
            return id.toString();
        }).toList();
    }
}
