package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootTableReferenceGraph;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryKind;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 将生效引用投影为当代目录。物理调用仍由原引用图与求值程序持有。 */
public final class CatalogTopology {
    public static final CatalogTopology EMPTY = new CatalogTopology(Map.of(), Map.of());
    private static final String VANILLA = ResourceLocation.DEFAULT_NAMESPACE;

    private final Map<ResourceLocation, View> tables;
    private final Map<ResourceLocation, List<ResourceLocation>> hosts;

    private CatalogTopology(Map<ResourceLocation, View> tables, Map<ResourceLocation, List<ResourceLocation>> hosts) {
        this.tables = Map.copyOf(tables);
        this.hosts = Map.copyOf(hosts);
    }

    /** 各宿主首个保留子表及抵达它们或物品所穿过的表。 */
    public record View(List<ResourceLocation> children, Set<ResourceLocation> folded) {
        public static final View EMPTY = new View(List.of(), Set.of());

        public View {
            children = List.copyOf(children);
            folded = Set.copyOf(folded);
        }

        /** 原样越过内联调用，命中首个保留子表后锁定目录来源。 */
        public Route<LootCallSite> follow(Route<LootCallSite> route, @Nullable LootCallSite site) {
            if (!route.open() || site == null) return route;
            boolean retained = this.children.contains(site.target());
            return advance(route, site, retained, retained || this.folded.contains(site.target()),
                    site.kind() == LootCallSite.Kind.NATIVE_RAW ? nativeSource(site.source(), site.target()) : null);
        }
    }

    /** 父表视角下的路径归属，子表身份由调用方按观测粒度提供。 */
    public record Route<T>(boolean open, @Nullable T child, @Nullable String inlineSource,
                           @Nullable String injectionOwner, boolean unreadableCondition) {
        public static final Route<LootCallSite> ROOT = begin(null);

        /** 从原生根表或已有来源的修改器开始观察。 */
        public static <T> Route<T> begin(@Nullable String source) {
            return new Route<>(true, null, source, null, false);
        }

        /** 记录当前输出的注入出处。首个黑箱门槛留下的来源随其产物向下传递。 */
        public Route<T> enterInjection(String owner, boolean unreadable) {
            String source = open && inlineSource == null ? injectionSource(owner) : inlineSource;
            String outputOwner = unreadableCondition ? injectionOwner : owner;
            return new Route<>(open, child, source, outputOwner, unreadableCondition || unreadable);
        }

        /** 将表内条件限制应用于当前注入路径。 */
        public Route<T> withUnreadableCondition(boolean unreadable) {
            if (!unreadable || unreadableCondition || injectionOwner == null) {
                return this;
            }
            return new Route<>(open, child, inlineSource, injectionOwner, true);
        }

        /** 黑箱产物在组件编码和抽样计数前收敛为来源限定的注册名。 */
        public @Nullable LootResultSignature similarSignature(ResourceLocation itemId) {
            String owner = similarInjectionSource();
            return owner == null ? null : LootResultSignature.similarInjection(itemId, owner);
        }

        /** 黑箱输出归属独立于目录中的折叠和保留子表。 */
        public @Nullable String similarInjectionSource() {
            return unreadableCondition ? injectionOwner : null;
        }
    }

    // 已通过静态准入检查的原生边也可从折叠表开始投影。
    Route<ResourceLocation> followNative(Route<ResourceLocation> route, ResourceLocation source, ResourceLocation target) {
        if (!route.open()) return route;
        return advance(route, target, retains(target), true, nativeSource(source, target));
    }

    private static <T> Route<T> advance(Route<T> route, T child, boolean retained, boolean admitted,
                                        @Nullable String source) {
        if (retained || !admitted) {
            return new Route<>(false, retained ? child : null, null, route.injectionOwner(), route.unreadableCondition());
        }
        if (route.inlineSource() == null && source != null) {
            return new Route<>(true, null, source, route.injectionOwner(), route.unreadableCondition());
        }
        return route;
    }

    /** 沿有效收录路径归并独立用途，然后为每个保留表收缩目录边。 */
    public static CatalogTopology build(Set<ResourceLocation> roots, Set<ResourceLocation> valid,
            LootTableReferenceGraph graph, LootTableSourceSnapshot sources,
            List<InjectionEdge> injections) {
        Map<LootCallSite, String> owners = new HashMap<>();
        for (InjectionEdge injection : injections) {
            owners.put(injection.call(), injection.owner());
        }
        Map<ResourceLocation, Shape> shapes = new HashMap<>();
        Set<ResourceLocation> retained = new LinkedHashSet<>();
        Set<Visit> seen = new HashSet<>();
        ArrayDeque<Visit> queue = new ArrayDeque<>();
        for (ResourceLocation root : roots) {
            if (valid.contains(root) && retained.add(root)) {
                queue.add(new Visit(root, true, false));
            }
        }
        while (!queue.isEmpty()) {
            Visit visit = queue.removeFirst();
            if (!seen.add(visit)) {
                continue;
            }
            for (LootCallSite edge : graph.directEdges(visit.id())) {
                if (!admitted(edge, valid, visit.fullCall())) {
                    continue;
                }
                ResourceLocation target = edge.target();
                Shape shape = shapes.computeIfAbsent(target, id -> classify(sources, id));
                boolean external = visit.external() || external(edge, owners);
                if (edge.discovered() || retained.contains(target) || firstParty(target.getNamespace()) || shape == Shape.OPAQUE
                        || !external && shape == Shape.BRANCH) {
                    if (retained.add(target)) {
                        queue.add(new Visit(target, true, false));
                    }
                } else {
                    queue.add(new Visit(target, edge.kind().runsModifiers(), external));
                }
            }
        }

        Map<ResourceLocation, View> tables = new LinkedHashMap<>();
        Map<ResourceLocation, Set<ResourceLocation>> hosts = new HashMap<>();
        for (ResourceLocation host : retained) {
            View view = project(host, retained, valid, graph);
            tables.put(host, view);
            for (ResourceLocation folded : view.folded()) {
                hosts.computeIfAbsent(folded, ignored -> new LinkedHashSet<>()).add(host);
            }
        }
        Map<ResourceLocation, List<ResourceLocation>> orderedHosts = new HashMap<>();
        hosts.forEach((id, parents) -> orderedHosts.put(id, parents.stream().sorted().toList()));
        return new CatalogTopology(tables, orderedHosts);
    }

    /** 目录成员具有独立进度和概率。 */
    public boolean retains(ResourceLocation id) {
        return this.tables.containsKey(id);
    }

    /** 读取宿主的导航及观测范围。 */
    public View view(ResourceLocation host) {
        return this.tables.getOrDefault(host, View.EMPTY);
    }

    /** 返回折叠表在正式目录中所归入的宿主。 */
    public List<ResourceLocation> hosts(ResourceLocation table) {
        return this.hosts.getOrDefault(table, List.of());
    }

    private static View project(ResourceLocation host, Set<ResourceLocation> retained,
            Set<ResourceLocation> valid, LootTableReferenceGraph graph) {
        Set<ResourceLocation> children = new LinkedHashSet<>();
        Set<ResourceLocation> folded = new LinkedHashSet<>();
        Set<Visit> expanded = new HashSet<>();
        ArrayDeque<LootCallSite> edges = new ArrayDeque<>(graph.directEdges(host));
        while (!edges.isEmpty()) {
            LootCallSite edge = edges.removeFirst();
            if (!admitted(edge, valid, true) || host.equals(edge.target())) {
                continue;
            }
            if (retained.contains(edge.target())) {
                children.add(edge.target());
            } else {
                folded.add(edge.target());
                boolean full = edge.kind().runsModifiers();
                if (!expanded.add(new Visit(edge.target(), full, false))) continue;
                for (LootCallSite nested : graph.directEdges(edge.target())) {
                    if (admitted(nested, valid, full)) edges.add(nested);
                }
            }
        }
        return new View(List.copyOf(children), folded);
    }

    private static boolean admitted(LootCallSite edge, Set<ResourceLocation> valid, boolean fullCall) {
        return (fullCall || edge.kind() == LootCallSite.Kind.NATIVE_RAW)
                && !edge.source().equals(edge.target()) && valid.contains(edge.target());
    }

    private static boolean external(LootCallSite edge, Map<LootCallSite, String> owners) {
        String target = edge.target().getNamespace();
        if (firstParty(target)) {
            return false;
        }
        return edge.kind() == LootCallSite.Kind.NATIVE_RAW
                ? nativeSource(edge.source(), edge.target()) != null
                : modifierSource(owners.get(edge)) != null;
    }

    /** 生效原生引用能识别的第三方来源命名空间。 */
    public static @Nullable String nativeSource(ResourceLocation from, ResourceLocation to) {
        String namespace = to.getNamespace();
        return firstParty(namespace) || from.getNamespace().equals(namespace) ? null : namespace;
    }

    /** 有序修改器自身已声明的第三方来源命名空间。 */
    public static @Nullable String modifierSource(String owner) {
        return firstParty(owner) ? null : owner;
    }

    /** 平台注入规则与修改器归属的模组命名空间；原版命名空间不单独作为联动来源展示。 */
    public static @Nullable String injectionSource(@Nullable String owner) {
        return owner == null || owner.isBlank() || VANILLA.equals(owner) ? null : owner;
    }

    private static boolean firstParty(String namespace) {
        return VANILLA.equals(namespace) || Constants.MOD_ID.equals(namespace);
    }

    private static Shape classify(LootTableSourceSnapshot sources, ResourceLocation id) {
        TableShape table = sources.shape(id);
        if (sources.hasPartialEncoding(id) || !table.known()) {
            return Shape.OPAQUE;
        }
        if (table.pools().isEmpty()) {
            return Shape.WRAPPER;
        }
        if (table.pools().size() != 1) {
            return Shape.BRANCH;
        }
        var pool = table.pools().getFirst();
        if (pool.entries().size() != 1) {
            return Shape.BRANCH;
        }
        var entry = pool.entries().getFirst();
        if (entry.kind() == EntryKind.NAMED_TABLE || entry.kind() == EntryKind.EMPTY) {
            return Shape.WRAPPER;
        }
        boolean singleRoll = pool.pool().rolls instanceof ConstantValue(float value) && value == 1
                && pool.pool().bonusRolls instanceof ConstantValue(float bonus) && bonus == 0;
        return singleRoll && entry.kind() == EntryKind.ITEM ? Shape.WRAPPER : Shape.BRANCH;
    }

    private record Visit(ResourceLocation id, boolean fullCall, boolean external) {}

    private enum Shape { WRAPPER, BRANCH, OPAQUE }
}
