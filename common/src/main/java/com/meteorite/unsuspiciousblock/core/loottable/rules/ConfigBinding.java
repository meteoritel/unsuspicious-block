package com.meteorite.unsuspiciousblock.core.loottable.rules;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 声明按平台配置规范只读查找的路径。布尔值可按零或一转换为概率。 */
public record ConfigBinding(String modId, String configType, List<String> path, boolean invert,
                            @Nullable Double defaultChance) {
    public ConfigBinding {
        path = List.copyOf(path);
        if (modId.isBlank() || configType.isBlank() || path.isEmpty() || path.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Invalid configuration binding");
        }
        if (defaultChance != null && (!Double.isFinite(defaultChance) || defaultChance < 0 || defaultChance > 1)) {
            throw new IllegalArgumentException("Invalid configuration default chance");
        }
    }
}
