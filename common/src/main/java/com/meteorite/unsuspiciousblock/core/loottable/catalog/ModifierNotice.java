package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/** 单条修改器路径在当前表的影响和已知条件。 */
public record ModifierNotice(ResourceLocation id, String owner, Component source, Impact impact, boolean worldDependent,
                             List<LootConditionInfo> conditions, String diagnostic) {
    public static final String DECLARATION_METADATA = "modifier_declaration";
    public static final int MAX_NOTICES = 12;
    public static final int MAX_DIAGNOSTIC_LENGTH = 240;

    public ModifierNotice {
        conditions = NormalizedRulePool.freeze(conditions);
    }

    /** 此路径的诊断是否带有分析缺口。 */
    public boolean incomplete() {
        return switch (diagnostic) {
            case "bytecode", "bytecode: loop fixed point", "bytecode + declarative",
                    "bytecode + declarative condition", "declarative", "built_in", "compiled" -> false;
            default -> true;
        };
    }

    /** 修改器如何改变传入的列表。 */
    public enum Impact { ADD, REMOVE, REPLACE, MAY_CHANGE }

    /** 按规则顺序保留的表级说明。 */
    public record Summary(List<ModifierNotice> notices, int omitted) {
        public Summary {
            notices = List.copyOf(notices);
            if (notices.size() > MAX_NOTICES || omitted < 0) throw new IllegalArgumentException("Invalid loot modifier summary");
        }

        /** 当前表是否存在介入。 */
        public boolean isEmpty() {
            return notices.isEmpty() && omitted == 0;
        }
    }
}
