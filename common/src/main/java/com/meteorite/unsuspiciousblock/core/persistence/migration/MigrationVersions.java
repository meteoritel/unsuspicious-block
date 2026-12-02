package com.meteorite.unsuspiciousblock.core.persistence.migration;

import java.util.Set;

/**
 * 一个持久化格式的独立版本轴；版本仅随字段、编码或文件组织变化推进。
 *
 * @param name 用于定位存档问题的格式名称
 * @param oldest 最早支持的版本；缺少版本标记的数据按该版本处理
 * @param current 当前写出的版本
 */
public record MigrationVersions(String name, int oldest, int current) {
    /** 创建版本范围；当前版本须不低于最早支持版本。 */
    public MigrationVersions {
        if (oldest < 0 || current < oldest) {
            throw new IllegalArgumentException(name + " has an invalid migration version range: " + oldest + " -> " + current);
        }
    }

    /**
     * 校验外部数据版本；未知旧版本与未来版本均在修改数据前拒绝。
     *
     * @throws IllegalArgumentException 版本不在支持范围内
     */
    public void validate(int version) {
        if (version < oldest) {
            throw new IllegalArgumentException(name + " has an invalid data version: " + version);
        }
        if (version > current) {
            throw new IllegalArgumentException(name + " uses a data version newer than supported: " + version);
        }
    }

    /** 校验一步迁移的起止版本，拒绝跳步和超出当前版本的目标。 */
    public void validateStep(int from, int to) {
        validate(from);
        validate(to);
        if (to != from + 1) {
            throw new IllegalArgumentException(name + " requires consecutive migration steps: " + from + " -> " + to);
        }
    }

    /** 校验注册的来源版本恰好覆盖最早支持版本到当前版本之间的每一步。 */
    public void validateCompleteChain(Set<Integer> fromVersions) {
        for (int from : fromVersions) {
            validateStep(from, from + 1);
        }
        for (int from = oldest; from < current; from++) {
            if (!fromVersions.contains(from)) {
                throw new IllegalArgumentException(name + " is missing migration v" + from
                        + " -> v" + (from + 1));
            }
        }
    }
}
