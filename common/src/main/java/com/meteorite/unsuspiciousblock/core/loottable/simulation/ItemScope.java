package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;

import java.util.Set;
import java.util.regex.Pattern;

/** 限定不透明动作可能新增的物品身份。 */
public sealed interface ItemScope {
    /** 返回指定物品可否被新增。 */
    default boolean includes(ResourceLocation item) {
        return switch (this) {
            case Unrestricted ignored -> true;
            case Namespaces(var namespaces) -> namespaces.contains(item.getNamespace());
            case Items(var items) -> items.contains(item);
        };
    }

    /** 输出可来自任意命名空间。 */
    record Unrestricted() implements ItemScope {}

    /** 输出限定在明确声明的命名空间。 */
    record Namespaces(Set<String> namespaces) implements ItemScope {
        private static final Pattern VALID_NAMESPACE = Pattern.compile("[a-z0-9_.-]+");

        public Namespaces {
            namespaces = Set.copyOf(namespaces);
            if (namespaces.isEmpty() || namespaces.stream().anyMatch(name -> !VALID_NAMESPACE.matcher(name).matches())) {
                throw new IllegalArgumentException("Expected at least one valid output namespace");
            }
        }
    }

    /** 输出限定在明确声明的物品集合。 */
    record Items(Set<ResourceLocation> items) implements ItemScope {
        public Items {
            items = Set.copyOf(items);
        }
    }
}
