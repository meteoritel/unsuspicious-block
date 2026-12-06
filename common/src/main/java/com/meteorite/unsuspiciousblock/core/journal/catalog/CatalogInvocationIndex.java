package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable.ReferenceSite;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.ChildGroup;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Entries;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Mode;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** 依玩家可见目录把独立入口和折叠调用链签发为当代引用。 */
final class CatalogInvocationIndex {
    private static final Comparator<LootEntryFacts.Entry> ENTRY_ORDER = Comparator
            .comparing(LootEntryFacts.Entry::conventional).reversed().thenComparing(LootEntryFacts.Entry::id);

    private final LootTableAnalysisSession session;
    private final CatalogTopology topology;
    private final Set<ResourceLocation> members;
    private final Map<ResourceLocation, List<ResourceLocation>> parents;
    private final Map<ResourceLocation, LootEntryFacts.Entry> entries;
    private final Map<ResourceLocation, List<LootEntryFacts.Entry>> directEntries = new HashMap<>();
    private final Map<ResourceLocation, List<LootCallSite>> nativeSites = new HashMap<>();
    private final Map<CallTable, Map<ResourceLocation, List<List<LootCallSite>>>> displayed = new HashMap<>();
    private final String token;

    CatalogInvocationIndex(LootTableAnalysisSession session, CatalogTopology topology, Set<ResourceLocation> members,
                           Map<ResourceLocation, List<ResourceLocation>> parents,
                           Map<ResourceLocation, LootEntryFacts.Entry> entries, String token) {
        this.session = session;
        this.topology = topology;
        this.members = members;
        this.parents = parents;
        this.entries = entries;
        this.token = token;
        entries.values().stream().filter(entry -> members.contains(entry.table())).sorted(ENTRY_ORDER)
                .forEach(entry -> directEntries.computeIfAbsent(entry.table(), ignored -> new ArrayList<>()).add(entry));
    }

    @Nullable LootEntryFacts.Entry entry(ResourceLocation id) {
        return entries.get(id);
    }

    Entries bootstrap(ResourceLocation table) {
        var preview = sign(new LootInvocationAddress(Kind.PREVIEW, table, table, List.of()));
        var direct = directEntries.getOrDefault(table, List.of());
        var preferred = direct.stream().filter(LootEntryFacts.Entry::preferred).findFirst();
        var chosen = preferred.orElseGet(() -> direct.isEmpty() ? null : direct.getFirst());
        var first = chosen == null ? preview
                : sign(new LootInvocationAddress(Kind.ENTRY, chosen.id(), table, List.of()));
        return new Entries(first, preview, List.of());
    }

    @Nullable Entries entries(ResourceLocation table, Predicate<ResourceLocation> visible) {
        if (!members.contains(table) || !visible.test(table)) return null;
        var bootstrap = bootstrap(table);
        List<LootInvocationRef> refs = new ArrayList<>();
        var pending = new ArrayDeque<ReversePath>();
        pending.addLast(new ReversePath(table, List.of(), Set.of(table)));
        while (!pending.isEmpty()) {
            ReversePath path = pending.removeFirst();
            for (var entry : directEntries.getOrDefault(path.table(), List.of())) {
                refs.add(sign(new LootInvocationAddress(Kind.ENTRY, entry.id(), entry.table(), path.suffix())));
            }
            for (ResourceLocation parent : parents.getOrDefault(path.table(), List.of())) {
                if (path.visited().contains(parent) || !visible.test(parent)) continue;
                var fullPaths = children(parent, true).getOrDefault(path.table(), List.of());
                var rawPaths = children(parent, false).getOrDefault(path.table(), List.of());
                for (var relative : fullPaths) {
                    if (!canExtend(path.suffix().size(), relative)) continue;
                    List<LootCallSite> suffix = new ArrayList<>(relative);
                    suffix.addAll(path.suffix());
                    if (!rawPaths.contains(relative)) {
                        for (var entry : directEntries.getOrDefault(parent, List.of())) {
                            refs.add(sign(new LootInvocationAddress(Kind.ENTRY, entry.id(), parent, suffix)));
                        }
                        continue;
                    }
                    var visited = new HashSet<>(path.visited());
                    visited.add(parent);
                    pending.addLast(new ReversePath(parent, suffix, visited));
                }
            }
        }
        refs.removeIf(ref -> !readable(ref.address(), visible));
        return new Entries(bootstrap.defaultRef(), bootstrap.previewRef(), refs);
    }

    boolean accepts(LootInvocationRef ref, Predicate<ResourceLocation> visible) {
        return ref.generation() == session.generation() && token.equals(ref.token()) && readable(ref.address(), visible);
    }

    @Nullable LootInvocationRef rebind(LootInvocationAddress address, Predicate<ResourceLocation> visible) {
        return readable(address, visible) ? sign(address) : null;
    }

    List<ChildGroup> children(LootInvocationAddress parent, Predicate<ResourceLocation> visible) {
        List<ChildGroup> result = new ArrayList<>();
        children(parent.tableId(), parent.mode() == Mode.FULL).forEach((table, paths) -> {
            if (!visible.test(table)) return;
            var refs = paths.stream().filter(path -> canExtend(parent.path().size(), path)).map(parent::descend)
                    .filter(address -> readable(address, visible)).map(this::sign).toList();
            if (!refs.isEmpty()) result.add(new ChildGroup(table, refs));
        });
        return List.copyOf(result);
    }

    Set<ResourceLocation> children(ResourceLocation table, Mode mode) {
        return children(table, mode == Mode.FULL).keySet();
    }

    private static boolean canExtend(int depth, List<LootCallSite> relative) {
        return depth + relative.size() <= LootInvocationAddress.MAX_PATH
                && relative.stream().noneMatch(step -> step.position().length() > LootInvocationAddress.MAX_POSITION);
    }

    private boolean readable(LootInvocationAddress address, Predicate<ResourceLocation> visible) {
        ResourceLocation root = address.rootTable();
        if (!members.contains(root) || !visible.test(root)) return false;
        if (address.kind() == Kind.ENTRY) {
            var entry = entries.get(address.entryId());
            if (entry == null || !entry.table().equals(root)) return false;
        }
        var visited = new HashSet<ResourceLocation>();
        visited.add(root);
        ResourceLocation displayHost = root;
        int segmentStart = 0;
        var path = address.path();
        for (int index = 0; index < path.size(); index++) {
            ResourceLocation target = path.get(index).target();
            if (!visited.add(target)) return false;
            if (!members.contains(target)) continue;
            if (!visible.test(target)) return false;
            boolean full = segmentStart == 0 && address.kind() == Kind.ENTRY;
            if (!children(displayHost, full).getOrDefault(target, List.of()).contains(path.subList(segmentStart, index + 1))) {
                return false;
            }
            segmentStart = index + 1;
            displayHost = target;
        }
        return segmentStart == path.size();
    }

    private LootInvocationRef sign(LootInvocationAddress address) {
        return new LootInvocationRef(session.generation(), address, token);
    }

    private Map<ResourceLocation, List<List<LootCallSite>>> children(ResourceLocation table, boolean full) {
        return displayed.computeIfAbsent(new CallTable(table, full), this::project);
    }

    private Map<ResourceLocation, List<List<LootCallSite>>> project(CallTable parent) {
        var view = topology.view(parent.table());
        var pending = new ArrayDeque<List<LootCallSite>>();
        for (var site : calls(parent.table(), parent.full())) pending.addLast(List.of(site));
        var result = new LinkedHashMap<ResourceLocation, List<List<LootCallSite>>>();
        while (!pending.isEmpty()) {
            var path = pending.removeFirst();
            var target = path.getLast().target();
            if (target.equals(parent.table())) continue;
            if (view.children().contains(target) && members.contains(target)) {
                result.computeIfAbsent(target, ignored -> new ArrayList<>()).add(path);
            } else if (view.folded().contains(target)) {
                for (var call : calls(target, false)) {
                    if (path.stream().anyMatch(site -> site.target().equals(call.target()))) continue;
                    var extended = new ArrayList<>(path);
                    extended.add(call);
                    pending.addLast(List.copyOf(extended));
                }
            }
        }
        result.replaceAll((table, paths) -> List.copyOf(paths));
        return Collections.unmodifiableMap(result);
    }

    private List<LootCallSite> calls(ResourceLocation source, boolean full) {
        List<LootCallSite> nativeCalls = nativeSites.computeIfAbsent(source, id -> {
            CompiledLootTable compiled = session.compiledTables().get(id);
            return compiled == null ? List.of() : compiled.events().stream()
                    .filter(ReferenceSite.class::isInstance).map(ReferenceSite.class::cast)
                    .map(ReferenceSite::call).distinct().toList();
        });
        if (!full) return nativeCalls;
        List<LootCallSite> calls = new ArrayList<>(nativeCalls);
        session.referenceGraph().directEdges(source).stream()
                .filter(call -> call.kind() != LootCallSite.Kind.NATIVE_RAW).forEach(calls::add);
        return calls;
    }

    private record ReversePath(ResourceLocation table, List<LootCallSite> suffix, Set<ResourceLocation> visited) {}
    private record CallTable(ResourceLocation table, boolean full) {}
}
