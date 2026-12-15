package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/** 目录和详情共用的已签发调用视图。 */
public final class LootInvocationCatalog {
    private LootInvocationCatalog() {}

    /** 表的目录默认入口、搜索预览及当前玩家可读的实际入口。 */
    public record Entries(@Nullable LootInvocationRef defaultRef, LootInvocationRef previewRef,
                          List<LootInvocationRef> entryRefs) {
        public Entries {
            entryRefs = List.copyOf(entryRefs);
        }
    }

    /** 选中调用的场景选项、签发分支及可见子卡。 */
    public record Descriptor(LootInvocationRef ref, @Nullable SimulationOptions options, boolean revalidate, boolean personal,
                             List<ScenarioBranch> branches, List<ChildGroup> children, Entries entries,
                             Map<ResourceLocation, List<LootConditionInfo>> childConditions) {
        public Descriptor {
            branches = List.copyOf(branches);
            children = List.copyOf(children);
            childConditions = Map.copyOf(childConditions);
        }
    }

    /** 同一目录子卡的有序物理调用，保留折叠层中的每条边。 */
    public record ChildGroup(ResourceLocation tableId, List<LootInvocationRef> calls) {
        public ChildGroup {
            calls = List.copyOf(calls);
        }
    }
}
