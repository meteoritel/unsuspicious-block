package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/** 由具名表和路径前缀组成的正向表域，在解析及目录构建间共享。 */
public sealed interface TableScope {
    /** 判断当前表是否落在表域内。 */
    boolean includes(ResourceLocation table);

    /** 判断表域是否没有可能成员。 */
    boolean isEmpty();

    /** 求交，前缀交集保留共同命名空间约束及较长路径。 */
    default TableScope intersect(TableScope other) {
        return switch (this) {
            case Unrestricted ignored -> other;
            case ExactTables(var ids) -> new ExactTables(ids.stream().filter(other::includes).collect(Collectors.toSet()));
            case Union(var exact, var prefixes) -> exact.intersect(other).union(prefixes.intersect(other));
            case PrefixTables(var prefixes) -> switch (other) {
                case Unrestricted ignored -> this;
                case ExactTables exact -> exact.intersect(this);
                case Union union -> union.intersect(this);
                case PrefixTables(var right) -> {
                    Set<Prefix> shared = new LinkedHashSet<>();
                    for (var left : prefixes) {
                        for (var candidate : right) {
                            var overlap = left.intersect(candidate);
                            if (overlap != null) shared.add(overlap);
                        }
                    }
                    yield new PrefixTables(shared);
                }
            };
        };
    }

    /** 求并，聚合精确表和前缀并移除已被前缀涵盖的精确成员。 */
    default TableScope union(TableScope other) {
        if (this instanceof Unrestricted || other instanceof Unrestricted) return Unrestricted.INSTANCE;
        var ids = new LinkedHashSet<ResourceLocation>();
        var prefixes = new LinkedHashSet<Prefix>();
        collect(this, ids, prefixes);
        collect(other, ids, prefixes);
        var ranges = new PrefixTables(prefixes);
        if (ranges.isEmpty()) return new ExactTables(ids);
        ids.removeIf(ranges::includes);
        return ids.isEmpty() ? ranges : new Union(new ExactTables(ids), ranges);
    }

    private static void collect(TableScope scope, Set<ResourceLocation> ids, Set<Prefix> prefixes) {
        switch (scope) {
            case ExactTables(var values) -> ids.addAll(values);
            case PrefixTables(var values) -> prefixes.addAll(values);
            case Union(ExactTables(var tables), PrefixTables(var ranges)) -> {
                ids.addAll(tables);
                prefixes.addAll(ranges);
            }
            case Unrestricted ignored -> throw new IllegalArgumentException("Unrestricted scope has no finite terms");
        }
    }

    /** 明确列出的表，空集合表示无适用表。 */
    record ExactTables(Set<ResourceLocation> ids) implements TableScope {
        public ExactTables { ids = Set.copyOf(ids); }
        public boolean includes(ResourceLocation table) { return ids.contains(table); }
        public boolean isEmpty() { return ids.isEmpty(); }
    }

    /** 路径前缀可限定命名空间，缺省时匹配任意命名空间。 */
    record Prefix(@Nullable String namespace, String path) {
        public Prefix {
            if ("".equals(namespace)) throw new IllegalArgumentException("Empty table namespace");
            ResourceLocation.fromNamespaceAndPath(namespace == null ? ResourceLocation.DEFAULT_NAMESPACE : namespace, path);
        }

        boolean includes(ResourceLocation table) {
            return (namespace == null || namespace.equals(table.getNamespace())) && table.getPath().startsWith(path);
        }

        private @Nullable Prefix intersect(Prefix other) {
            if (namespace != null && other.namespace != null && !namespace.equals(other.namespace)) return null;
            String commonNamespace = namespace == null ? other.namespace : namespace;
            if (path.startsWith(other.path)) return new Prefix(commonNamespace, path);
            if (other.path.startsWith(path)) return new Prefix(commonNamespace, other.path);
            return null;
        }

        /** 解析命名空间可选的路径前缀，保留末尾分隔符。 */
        public static Prefix parse(String value) {
            int separator = value.indexOf(':');
            return separator < 0 ? new Prefix(null, value)
                    : new Prefix(value.substring(0, separator), value.substring(separator + 1));
        }
    }

    /** 多个可替代的表路径前缀。 */
    record PrefixTables(Set<Prefix> prefixes) implements TableScope {
        public PrefixTables { prefixes = Set.copyOf(prefixes); }
        public boolean includes(ResourceLocation table) { return prefixes.stream().anyMatch(prefix -> prefix.includes(table)); }
        public boolean isEmpty() { return prefixes.isEmpty(); }
    }

    /** 具有精确成员及前缀成员的组合表域。 */
    record Union(ExactTables exact, PrefixTables prefixes) implements TableScope {
        public boolean includes(ResourceLocation table) { return exact.includes(table) || prefixes.includes(table); }
        public boolean isEmpty() { return exact.isEmpty() && prefixes.isEmpty(); }
    }

    /** 在所有表上参与求值。 */
    enum Unrestricted implements TableScope {
        INSTANCE;
        public boolean includes(ResourceLocation table) { return true; }
        public boolean isEmpty() { return false; }
    }
}
