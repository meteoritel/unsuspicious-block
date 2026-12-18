package com.meteorite.unsuspiciousblock.core.loottable.graph;

import java.util.function.Function;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import net.minecraft.resources.ResourceLocation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;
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
    @SuppressWarnings("unused") // 保留无排除集的公共遍历入口。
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
    @SuppressWarnings("unused") // 保留以完整入口收集目录依赖的公共方法。
    public Set<ResourceLocation> catalogDependencies(ResourceLocation rootId, Set<ResourceLocation> compiled) {
        return catalogDependencies(rootId, compiled, true);
    }

    /** 按各调用入口的执行方式收集所有可能读取的表。 */
    @SuppressWarnings("unused") // 程序依赖查询可供调用图消费者使用。
    public Set<ResourceLocation> programDependencies(ResourceLocation rootId) {
        return dependencies(rootId, nodes(), true);
    }

    /** 读取绑定调用可执行的子表；平台操作仅在完整入口参与。 */
    public Set<ResourceLocation> catalogDependencies(ResourceLocation rootId, Set<ResourceLocation> compiled, boolean full) {
        return dependencies(rootId, compiled, full);
    }

    private Set<ResourceLocation> dependencies(ResourceLocation root, Set<ResourceLocation> admitted, boolean full) {
        LinkedHashSet<ResourceLocation> result = new LinkedHashSet<>();
        record Call(ResourceLocation id, boolean full) {}
        Set<Call> visited = new LinkedHashSet<>();
        ArrayDeque<Call> pending = new ArrayDeque<>();
        pending.push(new Call(root, full));
        while (!pending.isEmpty()) {
            var call = pending.pop();
            if (!admitted.contains(call.id()) || !visited.add(call)) continue;
            result.add(call.id());
            for (LootCallSite edge : directEdges(call.id()).reversed()) {
                if (call.full() || edge.kind() == LootCallSite.Kind.NATIVE_RAW) {
                    pending.push(new Call(edge.target(), edge.kind().runsModifiers()));
                }
            }
        }
        return result;
    }

    /**
     * 用迭代 Tarjan 查找 scope 内的原生调用循环分量，避免深引用链消耗 Java 调用栈。
     * 原生引用沿 raw 入口执行，因此这里仅考察原生引用环。
     * <p>
     * 分量即强连通分量（SCC）：非平凡分量（成员数 &gt; 1）与带自环的单点分量都算循环。
     * 供调用方记录分组诊断，并将分量成员加入排除集。
     *
     * @param scope 参与找环的表 ID 集合，目录使用追踪根的初始可达集
     * @return 按 DFS 完成顺序排列的循环分量
     */
    public List<Set<ResourceLocation>> nativeCyclesIn(Set<ResourceLocation> scope) {
        return cycles(scope, id -> snapshot.shape(id).calls());
    }

    /** 在完整可达图上一次标号，只有两端处于同一循环分量的发现边需要停用。 */
    public Set<LootCallSite> dynamicCycleEdges(Set<ResourceLocation> scope, Set<LootCallSite> discoveries) {
        if (discoveries.isEmpty()) return Set.of();
        var component = new HashMap<ResourceLocation, Set<ResourceLocation>>();
        for (var cycle : cycles(scope, this::directEdges)) {
            for (var id : cycle) component.put(id, cycle);
        }
        var disabled = new LinkedHashSet<LootCallSite>();
        for (var call : discoveries) {
            var members = component.get(call.source());
            if (members != null && members.contains(call.target())) disabled.add(call);
        }
        return Set.copyOf(disabled);
    }

    private List<Set<ResourceLocation>> cycles(Set<ResourceLocation> scope,
                                               Function<ResourceLocation, List<LootCallSite>> outgoing) {
        Map<ResourceLocation, Integer> indexByNode = new HashMap<>();
        SequencedSet<ResourceLocation> componentStack = new LinkedHashSet<>();
        Deque<DfsFrame> frames = new ArrayDeque<>();
        List<Set<ResourceLocation>> components = new ArrayList<>();

        for (ResourceLocation root : scope) {
            if (!contains(root) || indexByNode.containsKey(root)) {
                continue;
            }
            frames.push(discoverNode(root, indexByNode, componentStack, outgoing.apply(root)));
            while (!frames.isEmpty()) {
                DfsFrame frame = frames.getFirst();
                if (frame.nextEdge < frame.edges.size()) {
                    ResourceLocation child = frame.edges.get(frame.nextEdge++).target();
                    if (!scope.contains(child) || !contains(child)) {
                        continue;
                    }
                    Integer childIndex = indexByNode.get(child);
                    if (childIndex == null) {
                        frames.push(discoverNode(child, indexByNode, componentStack, outgoing.apply(child)));
                    } else if (componentStack.contains(child)) {
                        frame.lowLink = Math.min(frame.lowLink, childIndex);
                        frame.selfLoop |= frame.node.equals(child);
                    }
                    continue;
                }

                frames.pop();
                if (frame.lowLink == frame.index) {
                    collectCycle(frame, componentStack, components);
                }
                if (!frames.isEmpty()) {
                    // 父帧在子帧完成后吸收低链接值，扫描中的栈内边则使用发现序号。
                    DfsFrame parent = frames.getFirst();
                    parent.lowLink = Math.min(parent.lowLink, frame.lowLink);
                }
            }
        }
        return List.copyOf(components);
    }

    private static DfsFrame discoverNode(ResourceLocation node, Map<ResourceLocation, Integer> indexByNode,
                                         SequencedSet<ResourceLocation> componentStack, List<LootCallSite> edges) {
        int index = indexByNode.size();
        indexByNode.put(node, index);
        componentStack.addLast(node);
        return new DfsFrame(node, index, edges);
    }

    private static void collectCycle(DfsFrame root, SequencedSet<ResourceLocation> componentStack,
                                           List<Set<ResourceLocation>> components) {
        ResourceLocation member = componentStack.removeLast();
        if (member.equals(root.node)) {
            if (root.selfLoop) {
                components.add(Set.of(root.node));
            }
            return;
        }

        Set<ResourceLocation> component = new LinkedHashSet<>();
        while (!member.equals(root.node)) {
            component.add(member);
            member = componentStack.removeLast();
        }
        component.add(root.node);
        components.add(Collections.unmodifiableSet(component));
    }

    private static final class DfsFrame {
        private final ResourceLocation node;
        private final int index;
        private final List<LootCallSite> edges;
        private int nextEdge;
        private int lowLink;
        private boolean selfLoop;

        private DfsFrame(ResourceLocation node, int index, List<LootCallSite> edges) {
            this.node = node;
            this.index = index;
            this.edges = edges;
            this.lowLink = index;
        }
    }
}
