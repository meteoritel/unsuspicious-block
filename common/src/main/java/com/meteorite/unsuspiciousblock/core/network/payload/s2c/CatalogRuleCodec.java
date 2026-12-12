package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionDisplayRow;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionEffectKind;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionFidelity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo.StaticCount;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.NormalizedRulePool;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.NormalizedRulePool.TableView;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionBudget;
import com.meteorite.unsuspiciousblock.core.network.payload.SimulationInputCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogEncodingProfile.Section;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogStreamCodec.readCount;

/** 条件与函数按子节点先写的顺序编码，可在读取引用时验证范围和树深。 */
final class CatalogRuleCodec {
    private static final int MAX_FUNCTIONS_PER_PATH = 64;
    private static final int MAX_FUNCTION_DEPTH = 16;
    private static final int MAX_CONDITION_DEPTH = 128;
    private static final long MAX_EXPANDED_RULE_NODES = ProjectionBudget.DEFAULT.generationWork();

    private CatalogRuleCodec() {}

    static final class Writer {
        private final NormalizedRulePool pool;
        private final TableView view;
        private final Map<LootConditionInfo, Integer> conditions = new IdentityHashMap<>();
        private final Map<LootFunctionInfo, Integer> functions = new IdentityHashMap<>();
        private final Map<LootConditionInfo, LootConditionInfo> aliases;
        private final Set<LootFunctionInfo> truncatedFunctions = Collections.newSetFromMap(new IdentityHashMap<>());

        private Writer(NormalizedRulePool pool, TableView view, Map<LootConditionInfo, LootConditionInfo> aliases) {
            this.pool = pool;
            this.view = view;
            this.aliases = aliases;
            for (int i = 0; i < view.conditions().size(); i++) conditions.put(pool.condition(view.conditions().get(i)), i);
            for (int i = 0; i < view.functions().size(); i++) functions.put(pool.function(view.functions().get(i)), i);
        }

        static Writer detail(NormalizedRulePool pool, TableView view) {
            return new Writer(pool, view, Map.of());
        }

        static Writer descriptor(Descriptor descriptor) {
            var builder = new NormalizedRulePool.Builder();
            var aliases = new IdentityHashMap<LootConditionInfo, LootConditionInfo>();
            var scopes = new ArrayList<List<LootConditionInfo>>();
            var options = descriptor.options();
            if (options != null) options.conditions().forEach(option -> scopes.add(List.of(option.condition())));
            descriptor.branches().forEach(branch -> {
                scopes.add(branch.conditions());
                scopes.add(branch.requirements());
            });
            descriptor.children().forEach(child -> scopes.add(descriptor.childConditions().getOrDefault(child.tableId(), List.of())));
            var reachable = new LinkedHashSet<Integer>();
            for (var scope : scopes) {
                var slice = builder.conditions(scope);
                for (int i = 0; i < slice.size(); i++) {
                    aliases.put(scope.get(i), slice.get(i));
                    reachable.add(slice.indexAt(i));
                }
            }
            var pool = builder.build();
            // Id 分配时子节点先于父节点。描述中的条件池从 0 开始，无其它规则进入。
            int size = reachable.stream().mapToInt(Integer::intValue).max().orElse(-1) + 1;
            var ids = new ArrayList<Integer>(size);
            for (int i = 0; i < size; i++) ids.add(i);
            return new Writer(pool, new TableView(ids, List.of()), aliases);
        }

        void write(RegistryFriendlyByteBuf buf, Symbols symbols, @Nullable CatalogEncodingProfile profile) {
            if (profile != null) profile.pool(conditions.size(), functions.size());
            int start = CatalogEncodingProfile.mark(profile);
            buf.writeVarInt(conditions.size());
            for (int id : view.conditions()) writeCondition(buf, symbols, id, profile);
            CatalogEncodingProfile.section(profile, Section.CONDITIONS, start);
            start = CatalogEncodingProfile.mark(profile);
            buf.writeVarInt(functions.size());
            var depths = new IdentityHashMap<LootFunctionInfo, Integer>();
            for (int id : view.functions()) {
                var info = pool.function(id);
                var children = pool.functionLinks(id).children();
                int count = Math.min(children.size(), LootFunctionInfo.MAX_CHILDREN_PER_NODE);
                int depth = 1;
                for (int i = 0; i < count; i++) depth = Math.max(depth, 1 + depths.get(children.get(i)));
                Map<String, String> metadata = info.metadata();
                if (depth > MAX_FUNCTION_DEPTH || children.size() > count) {
                    var marked = new LinkedHashMap<>(metadata);
                    marked.put(LootFunctionInfo.METADATA_TRUNCATED, depth > MAX_FUNCTION_DEPTH ? "depth" : "children");
                    metadata = marked;
                    if (depth > MAX_FUNCTION_DEPTH) {
                        count = 0;
                        depth = 1;
                    }
                }
                metadata = FunctionSemantics.wireMetadata(metadata);
                if (metadata.containsKey(LootFunctionInfo.METADATA_TRUNCATED)
                        || children.subList(0, count).stream().anyMatch(truncatedFunctions::contains)) {
                    truncatedFunctions.add(info);
                }
                depths.put(info, depth);
                symbols.writeId(buf, info.functionType());
                JournalTextCodec.write(buf, info.description());
                buf.writeEnum(info.fidelity());
                buf.writeEnum(info.effect());
                writeConditions(buf, pool.functionLinks(id).conditions(), profile);
                writeFunctionRefs(buf, children, count, profile);
                writeFunctionMetadata(buf, symbols, metadata);
                var value = info.staticCount();
                buf.writeBoolean(value != null);
                if (value != null) {
                    buf.writeDouble(value.min());
                    buf.writeDouble(value.max());
                    buf.writeBoolean(value.add());
                }
            }
            CatalogEncodingProfile.section(profile, Section.FUNCTIONS, start);
        }

        private void writeCondition(RegistryFriendlyByteBuf buf, Symbols symbols, int id,
                                    @Nullable CatalogEncodingProfile profile) {
            var info = pool.condition(id);
            symbols.writeId(buf, info.conditionType());
            JournalTextCodec.write(buf, info.description());
            var probability = info.probability();
            buf.writeBoolean(probability != null);
            if (probability != null) buf.writeFloat(probability);
            symbols.write(buf, info.identity().key());
            buf.writeBoolean(info.identity().semantic());
            buf.writeEnum(info.kind());
            writeConditions(buf, pool.conditionChildren(id), profile);
            writeDisplayRows(buf, symbols, info.displayRows());
            writeConditionMetadata(buf, symbols, info.metadata());
            writeSemantics(buf, symbols, info.semantics());
        }

        void writeConditions(RegistryFriendlyByteBuf buf, List<LootConditionInfo> nodes, @Nullable CatalogEncodingProfile profile) {
            buf.writeVarInt(nodes.size());
            for (var node : nodes) writeConditionRef(buf, node, profile);
        }

        void writeConditionRef(RegistryFriendlyByteBuf buf, LootConditionInfo node, @Nullable CatalogEncodingProfile profile) {
            int index = conditions.get(aliases.getOrDefault(node, node));
            buf.writeVarInt(index);
            if (profile != null) profile.reference(true, index);
        }

        boolean writePathFunctions(RegistryFriendlyByteBuf buf, List<LootFunctionInfo> nodes, @Nullable CatalogEncodingProfile profile) {
            int count = Math.min(nodes.size(), MAX_FUNCTIONS_PER_PATH);
            writeFunctionRefs(buf, nodes, count, profile);
            return count < nodes.size() || nodes.stream().anyMatch(truncatedFunctions::contains);
        }

        private void writeFunctionRefs(RegistryFriendlyByteBuf buf, List<LootFunctionInfo> nodes, int count,
                                       @Nullable CatalogEncodingProfile profile) {
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                int index = functions.get(nodes.get(i));
                buf.writeVarInt(index);
                if (profile != null) profile.reference(false, index);
            }
        }
    }

    static final class Reader {
        private final List<LootConditionInfo> conditions = new ArrayList<>();
        private final List<LootFunctionInfo> functions = new ArrayList<>();
        private final Map<Object, RuleShape> shapes = new IdentityHashMap<>();
        private long remainingNodes = MAX_EXPANDED_RULE_NODES;

        Reader(RegistryFriendlyByteBuf buf, Symbols symbols) {
            int conditionCount = readCount(buf);
            for (int i = 0; i < conditionCount; i++) {
                ResourceLocation type = symbols.readId(buf);
                Component description = JournalTextCodec.read(buf);
                Float probability = buf.readNullable(FriendlyByteBuf::readFloat);
                ConditionIdentity identity = new ConditionIdentity(symbols.read(buf), buf.readBoolean());
                ConditionTree.Kind kind = buf.readEnum(ConditionTree.Kind.class);
                var children = readConditions(buf);
                var rows = readDisplayRows(buf, symbols, 0);
                var shape = shape(children, MAX_CONDITION_DEPTH, 1 + rowCount(rows));
                var node = new LootConditionInfo(type, description, probability, kind, children, rows,
                        readConditionMetadata(buf, symbols), null, identity, readSemantics(buf, symbols));
                conditions.add(node);
                shapes.put(node, shape);
            }
            int functionCount = readCount(buf);
            for (int i = 0; i < functionCount; i++) {
                ResourceLocation type = symbols.readId(buf);
                Component description = JournalTextCodec.read(buf);
                var fidelity = buf.readEnum(FunctionFidelity.class);
                var effect = buf.readEnum(FunctionEffectKind.class);
                var tests = readConditions(buf);
                var children = readFunctions(buf, LootFunctionInfo.MAX_CHILDREN_PER_NODE);
                long ownNodes = 1;
                for (var test : tests) ownNodes += shapes.get(test).nodes();
                var shape = shape(children, MAX_FUNCTION_DEPTH, ownNodes);
                var metadata = readFunctionMetadata(buf, symbols);
                var count = buf.readNullable(input -> new StaticCount(input.readDouble(), input.readDouble(), input.readBoolean()));
                var node = new LootFunctionInfo(type, description, fidelity, effect, tests, children, metadata, count);
                functions.add(node);
                shapes.put(node, shape);
            }
        }

        private record RuleShape(int depth, long nodes) {}

        private RuleShape shape(List<?> children, int limit, long ownNodes) {
            int depth = 1;
            long nodes = ownNodes;
            for (var child : children) {
                var shape = shapes.get(child);
                depth = Math.max(depth, 1 + shape.depth());
                nodes += shape.nodes();
            }
            if (depth > limit) throw new DecoderException("Catalog rule tree depth exceeded");
            if (nodes > MAX_EXPANDED_RULE_NODES) throw new DecoderException("Catalog rule tree exceeds the expansion budget");
            return new RuleShape(depth, nodes);
        }

        private static long rowCount(List<ConditionDisplayRow> rows) {
            long count = rows.size();
            for (var row : rows) count += rowCount(row.displayChildren());
            return count;
        }

        // 规则池只存一份节点，显示与求值仍可能遍历每次引用的完整子树。
        private <T> T readRef(RegistryFriendlyByteBuf buf, List<T> pool) {
            T node = at(pool, buf.readVarInt());
            remainingNodes -= shapes.get(node).nodes();
            if (remainingNodes < 0) throw new DecoderException("Catalog rules exceed the shared expansion budget");
            return node;
        }

        List<LootConditionInfo> readConditions(RegistryFriendlyByteBuf buf) {
            return readRefs(buf, conditions, readCount(buf));
        }

        LootConditionInfo readConditionRef(RegistryFriendlyByteBuf buf) {
            return readRef(buf, conditions);
        }

        List<LootFunctionInfo> readPathFunctions(RegistryFriendlyByteBuf buf) {
            return readFunctions(buf, MAX_FUNCTIONS_PER_PATH);
        }

        private List<LootFunctionInfo> readFunctions(RegistryFriendlyByteBuf buf, int limit) {
            return readRefs(buf, functions, SimulationInputCodec.count(buf, limit));
        }

        private <T> List<T> readRefs(RegistryFriendlyByteBuf buf, List<T> pool, int count) {
            List<T> result = new ArrayList<>(count);
            for (int i = 0; i < count; i++) result.add(readRef(buf, pool));
            return List.copyOf(result);
        }
    }

    static <T> T at(List<T> pool, int index) {
        if (index < 0 || index >= pool.size()) throw new DecoderException("Catalog pool index out of bounds");
        return pool.get(index);
    }

    static final class Symbols {
        private final Map<String, Integer> ids = new LinkedHashMap<>();
        private final List<String> values = new ArrayList<>();

        void write(FriendlyByteBuf buf, String value) {
            int id = ids.computeIfAbsent(value, key -> {
                values.add(key);
                return values.size() - 1;
            });
            buf.writeVarInt(id);
        }

        void writeId(FriendlyByteBuf buf, ResourceLocation id) {
            write(buf, id.toString());
        }

        void writeOptionalId(FriendlyByteBuf buf, @Nullable ResourceLocation id) {
            buf.writeBoolean(id != null);
            if (id != null) writeId(buf, id);
        }

        String read(FriendlyByteBuf buf) {
            return at(values, buf.readVarInt());
        }

        ResourceLocation readId(FriendlyByteBuf buf) {
            return ResourceLocation.parse(read(buf));
        }

        void writeHeader(RegistryFriendlyByteBuf buf) {
            buf.writeCollection(values, FriendlyByteBuf::writeUtf);
        }

        static Symbols readHeader(RegistryFriendlyByteBuf buf) {
            var symbols = new Symbols();
            int size = readCount(buf);
            for (int i = 0; i < size; i++) symbols.values.add(buf.readUtf());
            return symbols;
        }
    }

    private static void writeFunctionMetadata(RegistryFriendlyByteBuf buf, Symbols symbols, Map<String, String> metadata) {
        var entries = metadata.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList();
        buf.writeVarInt(entries.size());
        for (var entry : entries) {
            symbols.write(buf, entry.getKey());
            symbols.write(buf, JournalTextCodec.plain(entry.getValue()));
        }
    }

    private static Map<String, String> readFunctionMetadata(RegistryFriendlyByteBuf buf, Symbols symbols) {
        int count = SimulationInputCodec.count(buf, FunctionSemantics.MAX_METADATA);
        var metadata = new LinkedHashMap<String, String>();
        for (int i = 0; i < count; i++) metadata.put(symbols.read(buf), symbols.read(buf));
        return metadata;
    }

    private enum SemanticKind {UNKNOWN, CONTROLLED, CHANCE, ENCHANTED, TOOL, UNIFORM, SURVIVES_EXPLOSION, ATTACKER_CHANCE, TOOL_ABILITY}

    private static void writeSemantics(RegistryFriendlyByteBuf buf, Symbols symbols, ConditionSemantics semantics) {
        switch (semantics) {
            case ConditionSemantics.Unknown unknown -> {
                buf.writeEnum(SemanticKind.UNKNOWN);
                symbols.write(buf, unknown.reason());
            }
            case ConditionSemantics.Controlled controlled -> {
                buf.writeEnum(SemanticKind.CONTROLLED);
                buf.writeEnum(controlled.mode());
            }
            case ConditionSemantics.Chance chance -> {
                buf.writeEnum(SemanticKind.CHANCE);
                buf.writeFloat(chance.probability());
            }
            case ConditionSemantics.UniformChance fact -> {
                buf.writeEnum(SemanticKind.UNIFORM);
                buf.writeFloat(fact.min());
                buf.writeFloat(fact.max());
            }
            case ConditionSemantics.SurvivesExplosion ignored -> buf.writeEnum(SemanticKind.SURVIVES_EXPLOSION);
            case ConditionSemantics.AttackerChance chance -> {
                buf.writeEnum(SemanticKind.ATTACKER_CHANCE);
                buf.writeFloat(chance.unenchantedChance());
            }
            case ConditionSemantics.EnchantedChance chance -> {
                buf.writeEnum(SemanticKind.ENCHANTED);
                symbols.writeId(buf, chance.enchantment());
                buf.writeVarInt(chance.probabilities().size());
                chance.probabilities().forEach(buf::writeFloat);
            }
            case ConditionSemantics.ToolAbility ability -> {
                buf.writeEnum(SemanticKind.TOOL_ABILITY);
                symbols.write(buf, ability.name());
            }
            case ConditionSemantics.ToolPredicate tool -> {
                buf.writeEnum(SemanticKind.TOOL);
                writeSemanticIds(buf, symbols, tool.items());
                buf.writeBoolean(tool.anyItem());
                buf.writeVarInt(tool.minCount());
                buf.writeVarInt(tool.maxCount());
                buf.writeVarInt(tool.components().size());
                for (var component : tool.components()) {
                    buf.writeEnum(component.component());
                    buf.writeVarInt(component.requirements().size());
                    for (var requirement : component.requirements()) {
                        writeSemanticIds(buf, symbols, requirement.ids());
                        buf.writeBoolean(requirement.anyEnchantment());
                        buf.writeVarInt(requirement.min());
                        buf.writeVarInt(requirement.max());
                    }
                }
                buf.writeVarInt(tool.unboundConstraints().size());
                tool.unboundConstraints().stream().sorted().forEach(value -> symbols.write(buf, value));
            }
        }
    }

    private static ConditionSemantics readSemantics(RegistryFriendlyByteBuf buf, Symbols symbols) {
        return switch (buf.readEnum(SemanticKind.class)) {
            case UNKNOWN -> new ConditionSemantics.Unknown(symbols.read(buf));
            case CONTROLLED ->
                    new ConditionSemantics.Controlled(buf.readEnum(ConditionSemantics.Controlled.Control.class));
            case CHANCE -> new ConditionSemantics.Chance(buf.readFloat());
            case UNIFORM -> new ConditionSemantics.UniformChance(buf.readFloat(), buf.readFloat());
            case SURVIVES_EXPLOSION -> new ConditionSemantics.SurvivesExplosion();
            case ATTACKER_CHANCE -> new ConditionSemantics.AttackerChance(buf.readFloat());
            case ENCHANTED -> {
                ResourceLocation id = symbols.readId(buf);
                int count = SimulationInputCodec.count(buf, 4096);
                List<Float> probabilities = new ArrayList<>(count);
                for (int i = 0; i < count; i++) probabilities.add(buf.readFloat());
                yield new ConditionSemantics.EnchantedChance(id, probabilities);
            }
            case TOOL_ABILITY -> new ConditionSemantics.ToolAbility(symbols.read(buf));
            case TOOL -> {
                Set<ResourceLocation> items = readSemanticIds(buf, symbols);
                boolean any = buf.readBoolean();
                int min = buf.readVarInt();
                int max = buf.readVarInt();
                int count = SimulationInputCodec.count(buf, ConditionSemantics.EnchantmentComponent.values().length);
                List<ConditionSemantics.EnchantmentPredicate> components = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    var component = buf.readEnum(ConditionSemantics.EnchantmentComponent.class);
                    int size = SimulationInputCodec.count(buf, 256);
                    List<ConditionSemantics.EnchantmentRequirement> requirements = new ArrayList<>(size);
                    for (int j = 0; j < size; j++) {
                        requirements.add(new ConditionSemantics.EnchantmentRequirement(
                                readSemanticIds(buf, symbols), buf.readBoolean(), buf.readVarInt(), buf.readVarInt()));
                    }
                    components.add(new ConditionSemantics.EnchantmentPredicate(component, requirements));
                }
                int residualCount = readCount(buf);
                Set<String> unboundConstraints = new LinkedHashSet<>();
                for (int i = 0; i < residualCount; i++) unboundConstraints.add(symbols.read(buf));
                yield new ConditionSemantics.ToolPredicate(items, any, min, max, components, unboundConstraints);
            }
        };
    }

    private static void writeSemanticIds(RegistryFriendlyByteBuf buf, Symbols symbols, Set<ResourceLocation> ids) {
        buf.writeVarInt(ids.size());
        ids.stream().sorted(Comparator.comparing(ResourceLocation::toString))
                .forEach(id -> symbols.writeId(buf, id));
    }

    private static Set<ResourceLocation> readSemanticIds(RegistryFriendlyByteBuf buf, Symbols symbols) {
        int count = SimulationInputCodec.count(buf, 4096);
        Set<ResourceLocation> ids = new LinkedHashSet<>();
        for (int i = 0; i < count; i++) ids.add(symbols.readId(buf));
        return ids;
    }

    private static void writeDisplayRows(RegistryFriendlyByteBuf buf, Symbols symbols, List<ConditionDisplayRow> rows) {
        buf.writeVarInt(rows.size());
        for (ConditionDisplayRow row : rows) {
            symbols.writeId(buf, row.conditionType());
            JournalTextCodec.write(buf, row.description());
            buf.writeBoolean(row.probability() != null);
            if (row.probability() != null) buf.writeFloat(row.probability());
            writeDisplayRows(buf, symbols, row.displayChildren());
            writeConditionMetadata(buf, symbols, row.metadata());
        }
    }

    private static List<ConditionDisplayRow> readDisplayRows(RegistryFriendlyByteBuf buf, Symbols symbols, int depth) {
        if (depth > MAX_CONDITION_DEPTH) throw new DecoderException("Catalog condition display depth exceeded");
        int count = readCount(buf);
        List<ConditionDisplayRow> rows = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            ResourceLocation type = symbols.readId(buf);
            Component description = JournalTextCodec.read(buf);
            Float probability = buf.readBoolean() ? buf.readFloat() : null;
            rows.add(new ConditionDisplayRow(type, description, probability, readDisplayRows(buf, symbols, depth + 1),
                    readConditionMetadata(buf, symbols)));
        }
        return List.copyOf(rows);
    }

    private static void writeConditionMetadata(RegistryFriendlyByteBuf buf, Symbols symbols, Map<String, String> metadata) {
        buf.writeVarInt(metadata.size());
        metadata.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            symbols.write(buf, entry.getKey());
            symbols.write(buf, JournalTextCodec.plain(entry.getValue()));
        });
    }

    private static Map<String, String> readConditionMetadata(RegistryFriendlyByteBuf buf, Symbols symbols) {
        int count = readCount(buf);
        Map<String, String> metadata = new LinkedHashMap<>();
        for (int index = 0; index < count; index++) metadata.put(symbols.read(buf), symbols.read(buf));
        return metadata;
    }
}
