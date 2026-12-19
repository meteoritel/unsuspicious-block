package com.meteorite.unsuspiciousblock.platform.loot.relics;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.platform.loot.NeoForgeLootConditionSemantics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** 只复制生效缓存，不请求模板、重新加工遗物或持有上游匹配器。 */
record RelicLootPool(double chance, List<Ticket> tickets) {
    static final String MODIFIER = RelicsLootCompatibility.PACKAGE + "level.RelicLootModifier";
    private static final String CONFIG = RelicsLootCompatibility.PACKAGE + "init.RelicsConfigs";

    private static final Comparator<Filter> FILTER_ORDER = Comparator.comparing(Filter::literal).thenComparing(Filter::source);
    private static final Comparator<Ticket> TICKET_ORDER = Comparator
            .comparing((Ticket ticket) -> BuiltInRegistries.ITEM.getKey(ticket.item()).toString())
            .thenComparingInt(Ticket::weight)
            .thenComparing(Ticket::tables, RelicLootPool::compareFilters)
            .thenComparing(Ticket::dimensions, RelicLootPool::compareFilters)
            .thenComparing(Ticket::biomes, RelicLootPool::compareFilters);

    private static int compareFilters(List<Filter> left, List<Filter> right) {
        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            int order = FILTER_ORDER.compare(left.get(i), right.get(i));
            if (order != 0) return order;
        }
        return Integer.compare(left.size(), right.size());
    }

    record Ticket(Item item, int weight, List<Filter> tables, List<Filter> dimensions, List<Filter> biomes) {}

    record Filter(String source, boolean literal) {
        Pattern compile() {
            return Pattern.compile(source, literal ? Pattern.LITERAL : 0);
        }

        // 匹配器是非公开类型。仅接受该版本公开的两种文本表示，保留表达式内部的括号。
        static Filter decode(Object matcher) {
            String type = matcher.getClass().getName();
            boolean literal = type.equals(MODIFIER + "$StringEntry");
            if (!literal && !type.equals(MODIFIER + "$RegexEntry")) {
                throw new IllegalArgumentException("Unsupported Relics matcher " + type);
            }
            String prefix = "RelicLootModifier." + matcher.getClass().getSimpleName() + "(entry=";
            String value = matcher.toString();
            if (!value.startsWith(prefix) || !value.endsWith(")")) {
                throw new IllegalArgumentException("Incompatible Relics matcher format " + type);
            }
            return new Filter(value.substring(prefix.length(), value.length() - 1), literal);
        }
    }

    record Snapshot(long revision, Object[] identities, RelicLootPool pool, DynamicStateToken token) {
        boolean matches(long currentRevision, double chance, List<?> entries) {
            if (revision != currentRevision || identities.length != entries.size()
                    || Double.doubleToRawLongBits(chance) != Double.doubleToRawLongBits(pool.chance())) {
                return false;
            }
            int index = 0;
            for (Object entry : entries) {
                if (entry != identities[index++]) {
                    return false;
                }
            }
            return true;
        }
    }

    /** 只在通过版本检查后打开反射句柄。失败时保留上一次完整快照。 */
    static final class Reader {
        private Access access;
        private Snapshot last;

        Snapshot capture(MinecraftServer server) {
            if (!server.isSameThread()) {
                throw new IllegalStateException("Relics pool needs the server thread");
            }
            try {
                if (access == null) {
                    access = Access.open();
                }
                long revision = NeoForgeLootConditionSemantics.configRevision();
                double chance = (double) access.chance.invoke(access.config.get(null));
                var entries = (List<?>) access.entries.get(null);
                if (last != null && last.matches(revision, chance, entries)) {
                    return last;
                }
                if (!Double.isFinite(chance)) {
                    throw new IllegalArgumentException("Invalid relic generation chance");
                }
                Object[] identities = entries.toArray();
                var pool = access.decode(chance, identities);
                last = new Snapshot(revision, identities, pool, pool.token());
                return last;
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Relics read-only API unavailable: " + failure, failure);
            }
        }
    }

    private record Access(Field config, Method chance, Field entries, Class<?> type, Method item, Method weight,
                          Method tables, Method dimensions, Method biomes) {
        static Access open() throws ReflectiveOperationException {
            var config = Class.forName(CONFIG).getField("LOOT_CONFIG");
            var chance = config.get(null).getClass().getMethod("getRelicGenChance");
            var entries = Class.forName(MODIFIER).getField("LOOT_ENTRIES");
            var type = Class.forName(MODIFIER + "$LootEntryCache");
            return new Access(config, chance, entries, type, type.getMethod("getItem"), type.getMethod("getWeight"),
                    type.getMethod("getTables"), type.getMethod("getDimensions"), type.getMethod("getBiomes"));
        }

        RelicLootPool decode(double probability, Object[] entries) throws ReflectiveOperationException {
            var tickets = new ArrayList<Ticket>(entries.length);
            for (Object entry : entries) {
                if (entry.getClass() != type) throw new IllegalArgumentException("Unexpected Relics loot entry");
                Item relic = (Item) item.invoke(entry);
                int value = (int) weight.invoke(entry);
                if (value <= 0 || relic == Items.AIR || BuiltInRegistries.ITEM.getResourceKey(relic).isEmpty()) {
                    throw new IllegalArgumentException("Unsupported Relics ticket " + relic + " weight=" + value);
                }
                tickets.add(new Ticket(relic, value, filters(tables, entry), filters(dimensions, entry),
                        filters(biomes, entry)));
            }
            tickets.sort(TICKET_ORDER);
            return new RelicLootPool(probability, List.copyOf(tickets));
        }
    }

    private static List<Filter> filters(Method getter, Object entry) throws ReflectiveOperationException {
        return ((List<?>) getter.invoke(entry)).stream().map(Filter::decode).sorted(FILTER_ORDER).toList();
    }

    private DynamicStateToken token() {
        var digest = LootCacheDigest.of(out -> {
            out.text(Double.toHexString(chance));
            out.integer(tickets.size());
            for (var ticket : tickets) {
                out.text(BuiltInRegistries.ITEM.getKey(ticket.item()).toString());
                out.integer(ticket.weight());
                encode(out, ticket.tables());
                encode(out, ticket.dimensions());
                encode(out, ticket.biomes());
            }
        });
        return new DynamicStateToken(RelicsLootCompatibility.MOD, "relic_loot", digest.toString());
    }

    private static void encode(LootCacheDigest.Writer out, List<Filter> filters) {
        out.integer(filters.size());
        for (var filter : filters) {
            out.integer(filter.literal() ? 1 : 0);
            out.text(filter.source());
        }
    }
}
