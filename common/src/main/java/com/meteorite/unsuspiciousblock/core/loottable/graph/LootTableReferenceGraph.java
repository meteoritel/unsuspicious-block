package com.meteorite.unsuspiciousblock.core.loottable.graph;

import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import net.minecraft.resources.ResourceLocation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 战利品表引用关系图——引用关系的唯一权威：直接子表、可达集、子树（含自身）、
 * 原生调用的强连通环集合。解析器、目录加载器与哈希计算共用这份拓扑。
 * <p>
 * 出边保留各调用位点，目录导航按目标去重。原生引用在前，平台调用按生效顺序在后。
 */
public final class LootTableReferenceGraph {
    private final LootTableSourceSnapshot snapshot;
    private final Map<ResourceLocation, List<LootCallSite>> modifierCalls = new HashMap<>();
    private final Map<ResourceLocation, List<LootCallSite>> adjacency = new HashMap<>();
    private final Map<ResourceLocation, List<ResourceLocation>> children = new HashMap<>();

    private LootTableReferenceGraph(LootTableSourceSnapshot snapshot,
                                    List<InjectionEdge> injectionEdges) {
        this.snapshot = snapshot;
        for (InjectionEdge edge : injectionEdges) {
            modifierCalls.computeIfAbsent(edge.source(), ignored -> new ArrayList<>()).add(edge.call());
        }
    }

    /**
     * 绑定生效资源与平台声明。服务端主线程沿收录路径读取并缓存出边。
     */
    public static LootTableReferenceGraph build(LootTableSourceSnapshot snapshot,
                                                List<InjectionEdge> injectionEdges) {
        return new LootTableReferenceGraph(snapshot, injectionEdges);
    }

    /** 图中的全部节点（等于快照中的表，含无引用的叶子表）。 */
    public Set<ResourceLocation> nodes() {
        return this.snapshot.tableIds();
    }

    /** 该表是否在图中（即有资源）。 */
    public boolean contains(ResourceLocation tableId) {
        return nodes().contains(tableId);
    }

    /** 该表的全部出边（含目标缺失的悬空边，供诊断与告警使用）。 */
    public List<LootCallSite> directEdges(ResourceLocation tableId) {
        return contains(tableId) ? this.adjacency.computeIfAbsent(tableId, this::readEdges) : List.of();
    }

    private List<LootCallSite> readEdges(ResourceLocation tableId) {
        List<LootCallSite> edges = new ArrayList<>(snapshot.shape(tableId).calls());
        edges.addAll(modifierCalls.getOrDefault(tableId, List.of()));
        return List.copyOf(edges);
    }

    /**
     * 该表的直接子表 id——只返回快照中真实存在的目标，去重且保持出现顺序。
     * <p>
     * 注意这里不判断"子表是否有物品"：无物品的表是否作为目录子表入口，由投影层按
     * 不变量 #12 过滤，图保持纯拓扑。
     */
    public List<ResourceLocation> directChildren(ResourceLocation tableId) {
        return children.computeIfAbsent(tableId, id -> directEdges(id).stream().map(LootCallSite::target)
                .filter(this::contains).filter(target -> !target.equals(id)).distinct().toList());
    }

    /**
     * 从给定根集合出发的可达集合（含根自身），保持广度优先发现顺序。
     * 根或目标不在图中时跳过——这与今天"引用图里没有该节点就不再展开"的行为一致。
     */
    public Set<ResourceLocation> reachableFrom(Set<ResourceLocation> roots) {
        return reachableFrom(roots, Set.of());
    }

    /** 带排除集的可达集合：排除集中的节点既不进入结果也不再展开。 */
    public Set<ResourceLocation> reachableFrom(Set<ResourceLocation> roots, Set<ResourceLocation> excluded) {
        LinkedHashSet<ResourceLocation> result = new LinkedHashSet<>();
        ArrayList<ResourceLocation> queue = new ArrayList<>(roots);
        for (int index = 0; index < queue.size(); index++) {
            ResourceLocation current = queue.get(index);
            if (excluded.contains(current) || !contains(current) || !result.add(current)) {
                continue;
            }
            for (ResourceLocation child : directChildren(current)) {
                if (!excluded.contains(child)) {
                    queue.add(child);
                }
            }
        }
        return result;
    }

    /**
     * 以该表为根采集目录参数，沿有静态产物的调用遍历，遇到缺失产物时停止。
     */
    public Set<ResourceLocation> catalogDependencies(ResourceLocation rootId, Set<ResourceLocation> compiled) {
        return dependencies(rootId, compiled);
    }

    /** 按执行规则收集所有可能读取的表，平台修改器只在根表运行。 */
    public Set<ResourceLocation> programDependencies(ResourceLocation rootId) {
        return dependencies(rootId, nodes());
    }

    private Set<ResourceLocation> dependencies(ResourceLocation root, Set<ResourceLocation> admitted) {
        LinkedHashSet<ResourceLocation> result = new LinkedHashSet<>();
        ArrayDeque<ResourceLocation> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            ResourceLocation current = pending.pop();
            if (!admitted.contains(current) || !result.add(current)) continue;
            for (LootCallSite edge : directEdges(current).reversed()) {
                if (current.equals(root) || edge.kind() == LootCallSite.Kind.NATIVE_RAW) {
                    pending.push(edge.target());
                }
            }
        }
        return result;
    }

    /**
     * scope 内的原生调用循环分量列表。平台注入在根表抽取完成后调用子表，
     * 子表内部的原生引用不会再次运行平台修改器。
     * <p>
     * 分量即强连通分量（SCC）：非平凡分量（成员数 &gt; 1）与带自环的单点分量都算循环。
     * 供调用方按分量输出一次性日志、并把分量成员合并为排除集，避免同一环重复刷屏。
     * SCC 可全局计算，但排除与日志策略只作用于调用方给定的 scope（追踪根的初始可达集），
     * 与考古目录无关的第三方表循环不得新增告警。
     */
    public List<Set<ResourceLocation>> nativeCyclesIn(Set<ResourceLocation> scope) {
        Map<ResourceLocation, Integer> indexByNode = new HashMap<>();
        Map<ResourceLocation, Integer> lowLinkByNode = new HashMap<>();
        Deque<ResourceLocation> stack = new ArrayDeque<>();
        Set<ResourceLocation> onStack = new LinkedHashSet<>();
        List<Set<ResourceLocation>> components = new ArrayList<>();
        int[] nextIndex = {0};

        for (ResourceLocation node : scope) {
            if (contains(node) && !indexByNode.containsKey(node)) {
                tarjan(node, scope, indexByNode, lowLinkByNode, stack, onStack, components, nextIndex);
            }
        }
        return components;
    }

    // Tarjan 强连通分量：只在 scope 内的边上遍历，产出非平凡分量与自环单点分量
    private void tarjan(ResourceLocation node, Set<ResourceLocation> scope,
                        Map<ResourceLocation, Integer> indexByNode,
                        Map<ResourceLocation, Integer> lowLinkByNode,
                        Deque<ResourceLocation> stack, Set<ResourceLocation> onStack,
                        List<Set<ResourceLocation>> components, int[] nextIndex) {
        indexByNode.put(node, nextIndex[0]);
        lowLinkByNode.put(node, nextIndex[0]);
        nextIndex[0]++;
        stack.push(node);
        onStack.add(node);

        List<LootCallSite> references = snapshot.shape(node).calls();
        for (LootCallSite call : references) {
            ResourceLocation child = call.target();
            if (!scope.contains(child)) {
                continue;
            }
            if (!indexByNode.containsKey(child)) {
                tarjan(child, scope, indexByNode, lowLinkByNode, stack, onStack, components, nextIndex);
                lowLinkByNode.put(node, Math.min(lowLinkByNode.get(node), lowLinkByNode.get(child)));
            } else if (onStack.contains(child)) {
                lowLinkByNode.put(node, Math.min(lowLinkByNode.get(node), indexByNode.get(child)));
            }
        }

        if (!lowLinkByNode.get(node).equals(indexByNode.get(node))) {
            return;
        }
        LinkedHashSet<ResourceLocation> component = new LinkedHashSet<>();
        ResourceLocation popped;
        do {
            popped = stack.pop();
            onStack.remove(popped);
            component.add(popped);
        } while (!popped.equals(node));

        if (component.size() > 1) {
            components.add(component);
        } else if (references.stream().anyMatch(call -> call.target().equals(node))) {
            components.add(component);
        }
    }

}
