package com.meteorite.unsuspiciousblock.core.loottable.cache;

import java.util.Objects;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.ChildContextKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Effect;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Slot;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.MergeMode;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

/** 资源代次持有的派生调用图。实机热路径只合并观测，资源校验和分片替换在目录边界执行。 */
public final class DiscoveredLootEdges {
    private static final int BUCKETS = 8;
    private static final long SHARD_BYTES = 16L << 20;
    static final LootCacheStorage.ShardFormat<List<Edge>> FORMAT = new LootCacheStorage.ShardFormat<>(
            "discovered_edges", 1, BUCKETS, SHARD_BYTES, List.of(), DiscoveredLootEdges::read, DiscoveredLootEdges::write);

    /** 试抽和实机可以见证同一条物理边。 */
    public enum Origin { PROBE, RUNTIME, BOTH }

    /** 只保存可重新校验的资源事实，环状态属于物理边。 */
    public record Edge(Slot slot, ChildCallKey key, Effect effect, Origin origin, boolean cycle,
                       String owner, @Nullable String codec, LootCacheDigest resources) {
        public LootCallSite site() {
            return key.site(slot);
        }

        public boolean admitted() {
            return key.context().supported() && effect == Effect.APPEND_VERBATIM;
        }

        public InjectionEdge injection() {
            var type = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "discovered_child");
            String label = "unsuspiciousblock.journal.discovered_child." + origin.name().toLowerCase(Locale.ROOT);
            var note = new LootConditionInfo(type, Component.translatable(label, slot.modifier().toString()), null);
            return new InjectionEdge(site(), slot.modifier(), owner, MergeMode.APPEND, List.of(), false,
                    List.of(note), owner);
        }

        private Edge merge(Effect observed, Origin seen, boolean recursive) {
            var combined = observed == effect ? effect : Effect.NON_PASSTHROUGH;
            return new Edge(slot, key, combined, origin == seen ? origin : Origin.BOTH,
                    cycle || recursive, owner, codec, resources);
        }
    }

    private final LootCacheStorage.Area<List<Edge>> area;
    private final LootTableSourceSnapshot tables;
    private final LootRuleSet rules;
    private final Map<Slot, Map<ChildCallKey, Edge>> edges = new LinkedHashMap<>();
    private final Set<Slot> rejected = new HashSet<>();
    private final Set<Integer> dirty = new HashSet<>();
    private final Map<LootCallSite, Origin> published = new HashMap<>();
    private final Set<LootCallSite> changes = new HashSet<>();
    private final Set<Observation> runtime = new HashSet<>();
    private record Observation(Slot slot, Set<ChildCallKey> keys, Effect effect, boolean cycle) {}

    public DiscoveredLootEdges(MinecraftServer server, LootTableSourceSnapshot tables, LootRuleSet rules) {
        this.tables = tables;
        this.rules = rules;
        area = LootCacheStorage.get(server).discovered();
        for (var bucket : area.slots()) {
            for (var stored : bucket.read()) {
                var current = resolve(stored.slot(), stored.key(), stored.effect(), stored.origin(), stored.cycle());
                if (!stored.equals(current)) {
                    dirty.add(bucket(stored.slot()));
                    continue;
                }
                edges.computeIfAbsent(stored.slot(), ignored -> new LinkedHashMap<>()).put(stored.key(), stored);
                if (!stored.cycle() && stored.effect() == Effect.NON_PASSTHROUGH) rejected.add(stored.slot());
            }
        }
        flush();
    }

    private @Nullable Edge resolve(Slot slot, ChildCallKey key, Effect effect, Origin origin, boolean cycle) {
        var ids = tables.tableIds();
        if (!ids.contains(slot.host()) || !ids.contains(key.tableId()) || !ids.contains(slot.query())) return null;
        for (var rule : rules.forTable(slot.query())) {
            if (!rule.id().equals(slot.modifier()) || rule.domain().provenance().tier() != Tier.OPAQUE_FALLBACK) continue;
            var digest = LootCacheDigest.of(out -> {
                out.digest(tables.canonicalTable(slot.host()).digest());
                out.digest(tables.canonicalTable(key.tableId()).digest());
                out.digest(tables.canonicalTable(slot.query()).digest());
            });
            return new Edge(slot, key, effect, origin, cycle, rule.owner(), rule.domain().codecDigest(), digest);
        }
        return null;
    }

    /** 实机回调只保留键。表编码、规则解析与缓存写入均移出掉落热路径。 */
    public void enqueue(Slot slot, Set<ChildCallKey> keys, Effect effect, boolean cycle) {
        runtime.add(new Observation(slot, Set.copyOf(keys), effect, cycle));
    }

    public void drain() {
        if (runtime.isEmpty()) return;
        for (var observation : runtime) {
            observe(observation.slot(), observation.keys(), observation.effect(), Origin.RUNTIME, observation.cycle());
        }
        runtime.clear();
    }

    /** 整个槽位共用一次列表差分，出现反例时撤销此前所有透传推断。 */
    public boolean observe(Slot slot, Set<ChildCallKey> keys, Effect effect, Origin origin, boolean cycle) {
        var calls = edges.computeIfAbsent(slot, ignored -> new LinkedHashMap<>());
        boolean added = false;
        boolean revoked = !cycle && effect != Effect.APPEND_VERBATIM && rejected.add(slot);
        if (revoked) {
            calls.replaceAll((key, edge) -> {
                var revokedEdge = edge.merge(Effect.NON_PASSTHROUGH, edge.origin(), false);
                markChanged(revokedEdge);
                return revokedEdge;
            });
        }
        var classification = rejected.contains(slot) ? Effect.NON_PASSTHROUGH : effect;
        for (var key : keys) {
            var prior = calls.get(key);
            var updated = prior == null ? resolve(slot, key, classification, origin, cycle)
                    : prior.merge(classification, origin, cycle);
            if (updated == null || updated.equals(prior)) continue;
            calls.put(key, updated);
            markChanged(updated);
            added |= prior == null && updated.admitted();
        }
        return added;
    }

    private void markChanged(Edge edge) {
        dirty.add(bucket(edge.slot()));
        var site = edge.site();
        var effective = edge.admitted() || edge.cycle() ? edge.origin() : null;
        if (published.get(site) == effective && !edge.cycle()) changes.remove(site);
        else changes.add(site);
    }

    public boolean changed() {
        return !changes.isEmpty();
    }

    /** 规范顺序与实机发现先后无关。 */
    public List<Edge> snapshot() {
        return edges.values().stream().flatMap(group -> group.values().stream())
                .sorted(Comparator.comparing((Edge edge) -> edge.slot().host())
                        .thenComparing(edge -> edge.site().position()).thenComparing(edge -> edge.key().tableId())
                        .thenComparing(edge -> edge.key().callMode())).toList();
    }

    /** 成功发布后才提交环判定，预览与失败候选均不修改已发布状态。 */
    public void published(Set<LootCallSite> disabled) {
        published.clear();
        for (var group : edges.values()) {
            group.replaceAll((key, edge) -> {
                var site = edge.site();
                if (edge.admitted() || edge.cycle()) published.put(site, edge.origin());
                if (edge.cycle() || !disabled.contains(site)) return edge;
                dirty.add(bucket(edge.slot()));
                return edge.merge(edge.effect(), edge.origin(), true);
            });
        }
        changes.clear();
        flush();
    }

    public void clear() {
        edges.clear();
        dirty.clear();
        rejected.clear();
        changes.clear();
        published.clear();
        runtime.clear();
    }

    /** 一批发现只拷贝一次受影响分片。缺少 Codec 摘要的槽位只在本代使用。 */
    public void flush() {
        if (dirty.isEmpty()) return;
        var buckets = new HashMap<Integer, List<Edge>>();
        for (int index : dirty) buckets.put(index, new ArrayList<>());
        edges.forEach((slot, calls) -> {
            var entries = buckets.get(bucket(slot));
            if (entries == null) return;
            for (var edge : calls.values()) {
                if (edge.codec() != null && !tables.hasPartialEncoding(slot.host())
                        && !tables.hasPartialEncoding(edge.key().tableId())) entries.add(edge);
            }
        });
        buckets.forEach((index, entries) -> area.slots().get(index).replace(List.copyOf(entries)));
        dirty.clear();
    }

    private static int bucket(Slot slot) {
        return LootCacheStorage.bucket(slot.host().toString(), BUCKETS);
    }

    private static List<Edge> read(CompoundTag tag, int index) throws IOException {
        var result = new ArrayList<Edge>();
        for (var entry : LootCacheStorage.compoundList(tag, "edges")) {
            var data = (CompoundTag) entry;
            var slot = new Slot(ResourceLocation.parse(data.getString("host")), ResourceLocation.parse(data.getString("query")),
                    ResourceLocation.parse(data.getString("modifier")));
            var key = new ChildCallKey(ResourceLocation.parse(data.getString("table")),
                    LootCallSite.Kind.valueOf(data.getString("mode")), ChildContextKey.valueOf(data.getString("context")));
            var digest = data.getByteArray("resources");
            if (bucket(slot) != index || digest.length != LootCacheDigest.BYTES || key.callMode() == LootCallSite.Kind.NATIVE_RAW) {
                throw new IOException("Invalid discovery shard entry");
            }
            result.add(new Edge(slot, key, Effect.valueOf(data.getString("effect")), Origin.valueOf(data.getString("origin")),
                    data.getBoolean("cycle"), data.getString("owner"), data.getString("codec"), LootCacheDigest.fromBytes(digest)));
        }
        return List.copyOf(result);
    }

    private static CompoundTag write(List<Edge> edges) {
        var tag = new CompoundTag();
        var entries = new ListTag();
        for (var edge : edges) {
            var data = new CompoundTag();
            data.putString("host", edge.slot().host().toString());
            data.putString("query", edge.slot().query().toString());
            data.putString("modifier", edge.slot().modifier().toString());
            data.putString("table", edge.key().tableId().toString());
            data.putString("mode", edge.key().callMode().name());
            data.putString("context", edge.key().context().name());
            data.putString("effect", edge.effect().name());
            data.putString("origin", edge.origin().name());
            data.putBoolean("cycle", edge.cycle());
            data.putString("owner", edge.owner());
            data.putString("codec", Objects.requireNonNull(edge.codec()));
            data.putByteArray("resources", edge.resources().bytes());
            entries.add(data);
        }
        tag.put("edges", entries);
        return tag;
    }
}
