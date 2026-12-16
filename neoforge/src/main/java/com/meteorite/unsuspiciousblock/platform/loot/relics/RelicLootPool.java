package com.meteorite.unsuspiciousblock.platform.loot.relics;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 只复制生效缓存，不请求模板、重新加工遗物或持有上游匹配器。 */
record RelicLootPool(double chance, List<Ticket> tickets) {
    static final String MODIFIER = RelicsLootCompatibility.PACKAGE + "level.RelicLootModifier";
    private static final String CONFIG = RelicsLootCompatibility.PACKAGE + "init.RelicsConfigs";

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

    static RelicLootPool capture(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Relics pool needs the server thread");
        try {
            Object config = Class.forName(CONFIG).getField("LOOT_CONFIG").get(null);
            double chance = (double) config.getClass().getMethod("getRelicGenChance").invoke(config);
            if (!Double.isFinite(chance)) throw new IllegalArgumentException("Invalid relic generation chance");
            var entries = (List<?>) Class.forName(MODIFIER).getField("LOOT_ENTRIES").get(null);
            var type = Class.forName(MODIFIER + "$LootEntryCache");
            Method item = type.getMethod("getItem");
            Method weight = type.getMethod("getWeight");
            Method tables = type.getMethod("getTables");
            Method dimensions = type.getMethod("getDimensions");
            Method biomes = type.getMethod("getBiomes");
            var tickets = new ArrayList<Ticket>(entries.size());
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
            return new RelicLootPool(chance, List.copyOf(tickets));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Relics read-only API unavailable: " + failure, failure);
        }
    }

    private static List<Filter> filters(Method getter, Object entry) throws ReflectiveOperationException {
        return ((List<?>) getter.invoke(entry)).stream().map(Filter::decode).toList();
    }

    DynamicStateToken token() {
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
