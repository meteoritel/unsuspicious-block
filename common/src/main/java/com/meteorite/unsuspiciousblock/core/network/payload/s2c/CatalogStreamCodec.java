package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler.UncertaintyLevel;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.ItemSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.TableSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.ChildGroup;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Entries;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootOriginKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogCategoryDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.NormalizedRulePool;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ParameterKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta.ChildReading;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta.Discovery;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta.ItemReading;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.TableDetailData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootMeasurementCodec;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioControls;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationScenarioPlanner;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ToolOption;
import com.meteorite.unsuspiciousblock.core.network.payload.JournalTargetCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.RemovalCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.SimulationInputCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogEncodingProfile.Section;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogRuleCodec.Symbols;
import com.meteorite.unsuspiciousblock.platform.Services;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import org.jetbrains.annotations.Nullable;
import static com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogEncodingProfile.section;

/** 四层目录契约共用的线格式，静态内容与调用和测量分别冻结。 */
public final class CatalogStreamCodec {
    private static final Probability PENDING = Probability.unknown(UnknownReason.NOT_SIMULATED);
    private static final int DIRECT = 1;
    private static final int COMPLETION = 2;
    private static final int CUSTOM_NAME = 4;
    private static final int ORIGIN_SHIFT = 3;

    private CatalogStreamCodec() {}

    static void writeIndex(RegistryFriendlyByteBuf buf, CatalogIndexData index) {
        var profile = CatalogEncodingProfile.start(buf);
        int start = CatalogEncodingProfile.mark(profile);
        buf.writeVarInt(index.catalog().size());
        section(profile, Section.HEADER, start);
        for (var table : index.catalog()) {
            start = CatalogEncodingProfile.mark(profile);
            buf.writeResourceLocation(table.id());
            buf.writeUtf(table.type());
            writeCoverage(buf, table.projectionCoverage());
            buf.writeByte((table.possibleUnlisted() ? 1 : 0) | (table.candidatesComplete() ? 2 : 0));
            buf.writeCollection(table.childTables(), FriendlyByteBuf::writeResourceLocation);
            var initialEntry = table.initialEntry();
            buf.writeBoolean(initialEntry != null);
            if (initialEntry != null) buf.writeResourceLocation(initialEntry);
            writeDigest(buf, table.detailHash());
            buf.writeCollection(table.removedItems().stream().sorted().toList(), FriendlyByteBuf::writeResourceLocation);
            section(profile, Section.HEADER, start);
            start = CatalogEncodingProfile.mark(profile);
            buf.writeVarInt(table.items().size());
            for (var item : table.items()) {
                JournalTargetCodec.write(buf, item.signature());
                int flags = originsMask(item.origins()) << ORIGIN_SHIFT;
                if (item.hasDirectSource()) flags |= DIRECT;
                if (item.countsForCompletion()) flags |= COMPLETION;
                if (item.customName() != null) flags |= CUSTOM_NAME;
                buf.writeByte(flags);
                if (item.customName() != null) JournalTextCodec.write(buf, item.customName());
            }
            section(profile, Section.ITEMS, start);
        }
        start = CatalogEncodingProfile.mark(profile);
        writeStructure(buf, index.structure());
        section(profile, Section.STRUCTURE, start);
        start = CatalogEncodingProfile.mark(profile);
        buf.writeVarInt(index.itemVariants().size());
        index.itemVariants().keySet().stream().sorted().forEach(id -> {
            buf.writeResourceLocation(id);
            buf.writeCollection(index.itemVariants().get(id), FriendlyByteBuf::writeResourceLocation);
        });
        section(profile, Section.DECLARATIONS, start);
        if (profile != null) profile.log("index", "catalog");
    }

    static CatalogIndexData readIndex(RegistryFriendlyByteBuf buf) {
        var tables = readList(buf, in -> {
            var id = in.readResourceLocation();
            var type = in.readUtf();
            var coverage = readCoverage(in);
            int coverageFlags = in.readUnsignedByte();
            var children = readList(in, FriendlyByteBuf::readResourceLocation);
            var initialEntry = in.readNullable(FriendlyByteBuf::readResourceLocation);
            var digest = readDigest(in);
            var removed = Set.copyOf(readList(in, FriendlyByteBuf::readResourceLocation));
            var items = readList(in, item -> {
                var signature = JournalTargetCodec.read(item);
                int flags = item.readUnsignedByte();
                return new ItemSummary(signature, (flags & DIRECT) != 0, (flags & COMPLETION) != 0,
                        originsFromMask(flags >> ORIGIN_SHIFT), (flags & CUSTOM_NAME) == 0 ? null : JournalTextCodec.read(item));
            });
            return new TableSummary(id, type, coverage, (coverageFlags & 1) != 0, (coverageFlags & 2) != 0,
                    children, initialEntry, digest, items, removed);
        });
        var structure = readStructure(buf);
        var declarations = new LinkedHashMap<ResourceLocation, List<ResourceLocation>>();
        int count = readCount(buf);
        for (int i = 0; i < count; i++) declarations.put(buf.readResourceLocation(), readList(buf, FriendlyByteBuf::readResourceLocation));
        return new CatalogIndexData(tables, structure, declarations);
    }

    /** 单表详情的规范未压缩字节供详情应答使用，并按需记录编码分段剖析。 */
    public static void writeDetail(RegistryFriendlyByteBuf buf, TableDetailData detail, NormalizedRulePool pool) {
        writeDetail(buf, detail, pool, true);
    }

    /** 启动期计算单表内容摘要时使用，生成完全一致的规范字节但不输出按需传输剖析日志。 */
    public static void writeDetailForHash(RegistryFriendlyByteBuf buf, TableDetailData detail, NormalizedRulePool pool) {
        writeDetail(buf, detail, pool, false);
    }

    private static void writeDetail(RegistryFriendlyByteBuf buf, TableDetailData detail, NormalizedRulePool pool,
                                    boolean recordProfile) {
        var table = detail.definition();
        var rules = CatalogRuleCodec.Writer.detail(pool, pool.tableView(table));
        writeWithSymbols(buf, "detail", table.id(), recordProfile, (out, symbols, profile) -> {
            rules.write(out, symbols, profile);
            int start = CatalogEncodingProfile.mark(profile);
            symbols.writeId(out, table.id());
            symbols.write(out, table.type());
            JournalTextCodec.write(out, table.displayName());
            out.writeBoolean(table.possibleUnlisted());
            out.writeCollection(table.childTables(), symbols::writeId);
            out.writeVarInt(table.items().size());
            section(profile, Section.HEADER, start);

            boolean nativeTruncated = false;
            boolean fullTruncated = false;
            for (int i = 0; i < table.items().size(); i++) {
                var item = table.items().get(i);
                start = CatalogEncodingProfile.mark(profile);
                JournalTargetCodec.write(out, item.signature());
                out.writeVarInt(originsMask(item.origins()));
                JournalTextCodec.writeOptional(out, CatalogIndexData.customName(item.id(), item.displayName()));
                int nativeCount = detail.nativePathCounts().get(i);
                out.writeVarInt(nativeCount + 1);
                out.writeVarInt(item.acquisitionPaths().size());
                section(profile, Section.ITEMS, start);
                start = CatalogEncodingProfile.mark(profile);
                JournalTextCodec.writeOptional(out, item.tooltipHint());
                section(profile, Section.HINTS, start);
                for (int j = 0; j < item.acquisitionPaths().size(); j++) {
                    if (writePath(out, symbols, rules, item.acquisitionPaths().get(j), profile)) {
                        fullTruncated = true;
                        nativeTruncated |= j < nativeCount;
                    }
                }
            }
            start = CatalogEncodingProfile.mark(profile);
            out.writeVarInt(table.childTableProbabilities().size());
            for (var child : table.childTableProbabilities()) {
                symbols.writeId(out, child.tableId());
                rules.writeConditions(out, child.conditions(), profile);
            }
            out.writeVarInt(table.sourceGroups().size());
            table.sourceGroups().keySet().stream().sorted().forEach(source -> symbols.write(out, source));
            out.writeVarInt(table.modifierNotices().omitted());
            out.writeVarInt(table.modifierNotices().notices().size());
            for (var notice : table.modifierNotices().notices()) {
                symbols.writeId(out, notice.id());
                out.writeUtf(notice.owner());
                JournalTextCodec.write(out, notice.source());
                out.writeEnum(notice.impact());
                out.writeBoolean(notice.worldDependent());
                symbols.write(out, JournalTextCodec.plain(notice.diagnostic()));
                rules.writeConditions(out, notice.conditions(), profile);
            }
            section(profile, Section.CHILDREN, start);
            start = CatalogEncodingProfile.mark(profile);
            writeCoverage(out, withDescriptionCoverage(detail.nativeCoverage(), nativeTruncated));
            writeCoverage(out, withDescriptionCoverage(table.projectionCoverage(), fullTruncated));
            section(profile, Section.HEADER, start);
        });
    }

    private static ProjectionCoverage withDescriptionCoverage(ProjectionCoverage coverage, boolean truncated) {
        return truncated ? coverage.merge(new ProjectionCoverage(Set.of(ProjectionCoverage.Gap.PATH_DESCRIPTION_TRUNCATED))) : coverage;
    }

    /** 校验池引用、规则预算和详情条目后恢复静态表。 */
    public static TableDetailData readDetail(RegistryFriendlyByteBuf buf) {
        var symbols = Symbols.readHeader(buf);
        var rules = new CatalogRuleCodec.Reader(buf, symbols);
        var id = symbols.readId(buf);
        var type = symbols.read(buf);
        var name = JournalTextCodec.read(buf);
        boolean possibleUnlisted = buf.readBoolean();
        var children = readList(buf, symbols::readId);
        int itemCount = readCount(buf);
        var items = new ArrayList<ItemDefinition>(itemCount);
        var nativePathCounts = new ArrayList<Integer>(itemCount);
        for (int i = 0; i < itemCount; i++) {
            var signature = JournalTargetCodec.read(buf);
            var item = signature.itemId();
            var origins = originsFromMask(buf.readVarInt());
            var customName = JournalTextCodec.readOptional(buf);
            int nativePaths = buf.readVarInt() - 1;
            int pathCount = readCount(buf);
            if (nativePaths < -1 || nativePaths > pathCount) throw new DecoderException("Invalid native path range");
            nativePathCounts.add(nativePaths);
            var hint = JournalTextCodec.readOptional(buf);
            var paths = new ArrayList<LootAcquisitionPath>(pathCount);
            for (int j = 0; j < pathCount; j++) paths.add(readPath(buf, symbols, rules));
            items.add(new ItemDefinition(item, CatalogIndexData.displayName(item, customName), hint, PENDING, signature, paths, origins));
        }
        var childProbabilities = readList(buf, in -> new ChildTableProbability(
                symbols.readId(in), PENDING, rules.readConditions(in), List.of()));
        var groups = new LinkedHashMap<String, Probability>();
        int groupCount = readCount(buf);
        for (int i = 0; i < groupCount; i++) groups.put(symbols.read(buf), PENDING);
        int omitted = buf.readVarInt();
        var notices = readList(buf, in -> {
            var rule = symbols.readId(in);
            var owner = in.readUtf();
            var source = JournalTextCodec.read(in);
            var impact = in.readEnum(ModifierNotice.Impact.class);
            boolean worldDependent = in.readBoolean();
            var diagnostic = symbols.read(in);
            return new ModifierNotice(rule, owner, source, impact, worldDependent, rules.readConditions(in), diagnostic);
        });
        var nativeCoverage = readCoverage(buf);
        var table = new TableDefinition(id, name, type, items, EvaluationStatus.PENDING, children, childProbabilities,
                readCoverage(buf), possibleUnlisted, groups, new ModifierNotice.Summary(notices, omitted));
        return new TableDetailData(table, nativeCoverage, nativePathCounts);
    }

    private static boolean writePath(RegistryFriendlyByteBuf buf, Symbols symbols, CatalogRuleCodec.Writer rules,
                                  LootAcquisitionPath path, @Nullable CatalogEncodingProfile profile) {
        int start = CatalogEncodingProfile.mark(profile);
        symbols.writeOptionalId(buf, path.sourceChildTable());
        symbols.writeOptionalId(buf, path.sourceItemTag());
        buf.writeEnum(path.functionUncertainty());
        buf.writeBoolean(path.luckAffected());
        writeLuckGate(buf, path.luckGate());
        buf.writeNullable(path.inlineSource(), symbols::write);
        buf.writeBoolean(path.countsForCompletion());
        buf.writeNullable(path.modifierSource(), symbols::write);
        var quantity = path.quantity();
        buf.writeBoolean(quantity != null);
        if (quantity != null) {
            buf.writeVarInt(quantity.min());
            buf.writeVarInt(quantity.max());
        }
        section(profile, Section.PATHS, start);
        start = CatalogEncodingProfile.mark(profile);
        rules.writeConditions(buf, path.entryConditions(), profile);
        rules.writeConditions(buf, path.inheritedConditions(), profile);
        section(profile, Section.CONDITIONS, start);
        start = CatalogEncodingProfile.mark(profile);
        boolean truncated = rules.writePathFunctions(buf, path.functions(), profile);
        section(profile, Section.FUNCTIONS, start);
        return truncated;
    }

    private static LootAcquisitionPath readPath(RegistryFriendlyByteBuf buf, Symbols symbols, CatalogRuleCodec.Reader rules) {
        var child = buf.readNullable(symbols::readId);
        var tag = buf.readNullable(symbols::readId);
        var uncertainty = buf.readEnum(UncertaintyLevel.class);
        boolean luckAffected = buf.readBoolean();
        var luck = readLuckGate(buf);
        var inline = buf.readNullable(symbols::read);
        boolean completion = buf.readBoolean();
        var modifier = buf.readNullable(symbols::read);
        var quantity = buf.readNullable(in -> new LootPathQuantity(in.readVarInt(), in.readVarInt()));
        return new LootAcquisitionPath(child, tag, rules.readConditions(buf), rules.readConditions(buf),
                uncertainty, luckAffected, luck, List.of(), rules.readPathFunctions(buf), inline, completion, modifier, quantity);
    }

    static void writeDescriptor(RegistryFriendlyByteBuf buf, Descriptor descriptor) {
        var rules = CatalogRuleCodec.Writer.descriptor(descriptor);
        writeWithSymbols(buf, "descriptor", descriptor.ref().address(), true, (out, symbols, profile) -> {
            rules.write(out, symbols, profile);
            int start = CatalogEncodingProfile.mark(profile);
            writeOptions(out, descriptor.options(), rules, profile);
            out.writeBoolean(descriptor.revalidate());
            out.writeBoolean(descriptor.personal());
            out.writeVarInt(descriptor.branches().size());
            for (var branch : descriptor.branches()) {
                out.writeUtf(branch.kind());
                JournalTargetCodec.writeKey(out, branch.target());
                rules.writeConditions(out, branch.conditions(), profile);
                rules.writeConditions(out, branch.requirements(), profile);
                writeLuckGate(out, branch.luck());
                out.writeBoolean(branch.uncertain());
                out.writeUtf(branch.injectionSource());
                out.writeUtf(branch.injectionMode());
                out.writeUtf(branch.reference());
                out.writeBoolean(branch.recommendable());
                out.writeUtf(branch.sourceKey());
            }
            section(profile, Section.HEADER, start);
            start = CatalogEncodingProfile.mark(profile);
            writeInvocations(out, descriptor.entries());
            out.writeVarInt(descriptor.children().size());
            for (var child : descriptor.children()) {
                out.writeResourceLocation(child.tableId());
                out.writeVarInt(child.calls().size());
                child.calls().forEach(ref -> LootInvocationCodec.REFERENCE.encode(out, ref));
                rules.writeConditions(out, descriptor.childConditions().getOrDefault(child.tableId(), List.of()), profile);
            }
            section(profile, Section.CHILDREN, start);
        });
    }

    static Descriptor readDescriptor(RegistryFriendlyByteBuf buf, LootInvocationRef ref) {
        var rules = new CatalogRuleCodec.Reader(buf, Symbols.readHeader(buf));
        var options = readOptions(buf, rules);
        boolean revalidate = buf.readBoolean();
        boolean personal = buf.readBoolean();
        var branches = readList(buf, in -> new ScenarioBranch(in.readUtf(), JournalTargetCodec.readKey(in), rules.readConditions(in),
                rules.readConditions(in), readLuckGate(in), in.readBoolean(), in.readUtf(), in.readUtf(),
                in.readUtf(), in.readBoolean(), in.readUtf()));
        var entries = readInvocations(buf);
        var conditions = new LinkedHashMap<ResourceLocation, List<LootConditionInfo>>();
        var children = readList(buf, in -> {
            var id = in.readResourceLocation();
            var calls = readList(in, LootInvocationCodec.REFERENCE::decode);
            conditions.put(id, rules.readConditions(in));
            return new ChildGroup(id, calls);
        });
        return new Descriptor(ref, options, revalidate, personal, branches, children, entries, conditions);
    }

    static void writeDelta(RegistryFriendlyByteBuf buf, ScenarioMeasurementDelta delta, LootInvocationAddress address) {
        var profile = CatalogEncodingProfile.start(buf);
        int start = CatalogEncodingProfile.mark(profile);
        buf.writeEnum(delta.evaluationStatus());
        buf.writeBoolean(delta.possibleUnlisted());
        buf.writeBoolean(delta.excludedEntries());
        section(profile, Section.HEADER, start);
        start = CatalogEncodingProfile.mark(profile);
        buf.writeVarInt(delta.items().size());
        delta.items().entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator.comparing(LootResultSignature::toStoredKey)))
                .forEach(entry -> {
                    JournalTargetCodec.write(buf, entry.getKey());
                    var reading = entry.getValue();
                    writeProbability(buf, reading.probability());
                    writePathHints(buf, reading.hints());
                    buf.writeBoolean(reading.direct());
                    buf.writeCollection(reading.childSources(), FriendlyByteBuf::writeResourceLocation);
                    buf.writeCollection(reading.inlineSources(), FriendlyByteBuf::writeUtf);
                    buf.writeBoolean(reading.discovery() != null);
                    if (reading.discovery() != null) {
                        JournalTextCodec.writeOptional(buf, reading.discovery().customName());
                        JournalTextCodec.writeOptional(buf, reading.discovery().tooltipHint());
                    }
                });
        section(profile, Section.ITEMS, start);
        start = CatalogEncodingProfile.mark(profile);
        buf.writeVarInt(delta.children().size());
        delta.children().keySet().stream().sorted().forEach(id -> {
            var child = delta.children().get(id);
            buf.writeResourceLocation(id);
            writeProbability(buf, child.probability());
            writePathHints(buf, child.hints());
            buf.writeVarInt(child.calls().size());
            child.calls().entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator.comparing(LootInvocationAddress::toString)))
                    .forEach(entry -> {
                        LootInvocationCodec.ADDRESS.encode(buf, entry.getKey());
                        writeProbability(buf, entry.getValue());
                    });
        });
        section(profile, Section.CHILDREN, start);
        start = CatalogEncodingProfile.mark(profile);
        buf.writeVarInt(delta.sourceGroups().size());
        delta.sourceGroups().keySet().stream().sorted().forEach(source -> {
            buf.writeUtf(source);
            writeProbability(buf, delta.sourceGroups().get(source));
        });
        buf.writeVarInt(delta.identities().size());
        delta.identities().keySet().stream().sorted().forEach(id -> {
            buf.writeResourceLocation(id);
            writeProbability(buf, delta.identities().get(id));
        });
        buf.writeVarInt(delta.causes().size());
        delta.causes().keySet().stream().sorted().forEach(key -> {
            JournalTargetCodec.writeKey(buf, key);
            var causes = delta.causes().get(key);
            buf.writeVarInt(causes.size());
            for (var cause : causes) {
                buf.writeEnum(cause.reason());
                buf.writeUtf(cause.stage());
                LootInvocationCodec.writePath(buf, cause.path());
                buf.writeUtf(JournalTextCodec.plain(cause.operation()));
            }
        });
        RemovalCodec.write(buf, delta.items().keySet().stream().map(LootResultSignature::toStoredKey).toList(), delta.removals());
        section(profile, Section.MEASUREMENTS, start);
        if (profile != null) profile.log("measurement", address);
    }

    static ScenarioMeasurementDelta readDelta(RegistryFriendlyByteBuf buf) {
        var status = buf.readEnum(EvaluationStatus.class);
        boolean possibleUnlisted = buf.readBoolean();
        boolean excludedEntries = buf.readBoolean();
        var items = new LinkedHashMap<LootResultSignature, ItemReading>();
        int count = readCount(buf);
        for (int i = 0; i < count; i++) {
            var signature = JournalTargetCodec.read(buf);
            var probability = readProbability(buf);
            var hints = readPathHints(buf);
            boolean direct = buf.readBoolean();
            var children = readList(buf, FriendlyByteBuf::readResourceLocation);
            var inline = readList(buf, FriendlyByteBuf::readUtf);
            var discovery = buf.readBoolean()
                    ? new Discovery(JournalTextCodec.readOptional(buf), JournalTextCodec.readOptional(buf)) : null;
            items.put(signature, new ItemReading(probability, hints, direct, children, inline, discovery));
        }
        var children = new LinkedHashMap<ResourceLocation, ChildReading>();
        count = readCount(buf);
        for (int i = 0; i < count; i++) {
            var id = buf.readResourceLocation();
            var probability = readProbability(buf);
            var hints = readPathHints(buf);
            var calls = new LinkedHashMap<LootInvocationAddress, Probability>();
            int callCount = readCount(buf);
            for (int j = 0; j < callCount; j++) calls.put(LootInvocationCodec.ADDRESS.decode(buf), readProbability(buf));
            children.put(id, new ChildReading(probability, hints, calls));
        }
        var groups = new LinkedHashMap<String, Probability>();
        count = readCount(buf);
        for (int i = 0; i < count; i++) groups.put(buf.readUtf(), readProbability(buf));
        var identities = new LinkedHashMap<ResourceLocation, Probability>();
        count = readCount(buf);
        for (int i = 0; i < count; i++) identities.put(buf.readResourceLocation(), readProbability(buf));
        return new ScenarioMeasurementDelta(status, possibleUnlisted, excludedEntries, items, children, groups, identities,
                readObservationCauses(buf), RemovalCodec.read(buf, items.keySet().stream().map(LootResultSignature::toStoredKey).toList()));
    }

    /** 线上摘要为定长 SHA-256，Java 接口使用十六进制内容键。 */
    public static void writeDigest(FriendlyByteBuf buf, String digest) {
        buf.writeBytes(HexFormat.of().parseHex(digest));
    }

    /** 定长读取避免将摘要误解释为带前缀的任意文本。 */
    public static String readDigest(FriendlyByteBuf buf) {
        byte[] digest = new byte[32];
        buf.readBytes(digest);
        return HexFormat.of().formatHex(digest);
    }

    private static void writeCoverage(RegistryFriendlyByteBuf buf, ProjectionCoverage coverage) {
        int mask = 0;
        for (var gap : coverage.gaps()) mask |= 1 << gap.ordinal();
        buf.writeVarInt(mask);
    }

    private static ProjectionCoverage readCoverage(RegistryFriendlyByteBuf buf) {
        int mask = buf.readVarInt();
        var gaps = EnumSet.noneOf(ProjectionCoverage.Gap.class);
        for (var gap : ProjectionCoverage.Gap.values()) {
            if ((mask & (1 << gap.ordinal())) != 0) gaps.add(gap);
        }
        return new ProjectionCoverage(gaps);
    }

    private static <T> List<T> readList(RegistryFriendlyByteBuf buf, Function<RegistryFriendlyByteBuf, T> read) {
        int count = readCount(buf);
        var result = new ArrayList<T>(count);
        for (int i = 0; i < count; i++) result.add(read.apply(buf));
        return List.copyOf(result);
    }

    static int readCount(RegistryFriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > buf.readableBytes() || count > 262_144) {
            throw new DecoderException("Archaeology catalog list exceeds the decoding budget");
        }
        return count;
    }

    private static void writeLabels(RegistryFriendlyByteBuf buf, List<Component> labels) {
        buf.writeVarInt(labels.size());
        for (var label : labels) JournalTextCodec.write(buf, label);
    }

    @FunctionalInterface
    private interface PooledEncoder {
        void write(RegistryFriendlyByteBuf buf, Symbols symbols, @Nullable CatalogEncodingProfile profile);
    }

    // 符号按实际出现顺序分配。先收集引用，写出字典后再拼接载荷体。
    private static void writeWithSymbols(RegistryFriendlyByteBuf buf, String layer, Object scope,
                                         boolean recordProfile, PooledEncoder encoder) {
        var body = Services.NETWORK.childBuffer(Unpooled.buffer(), buf);
        try {
            var profile = recordProfile ? CatalogEncodingProfile.start(body) : null;
            var symbols = new Symbols();
            encoder.write(body, symbols, profile);
            int start = profile == null ? 0 : buf.writerIndex();
            symbols.writeHeader(buf);
            if (profile != null) profile.bytes(Section.SYMBOLS, buf.writerIndex() - start);
            buf.writeBytes(body);
            if (profile != null) profile.log(layer, scope);
        } finally {
            body.release();
        }
    }

    private static Map<String, List<ObservationCause>> readObservationCauses(RegistryFriendlyByteBuf buf) {
        int count = readCount(buf);
        var observations = new LinkedHashMap<String, List<ObservationCause>>(count);
        for (int i = 0; i < count; i++) {
            String key = JournalTargetCodec.readKey(buf);
            int causeCount = readCount(buf);
            var causes = new ArrayList<ObservationCause>(causeCount);
            for (int j = 0; j < causeCount; j++) {
                causes.add(new ObservationCause(buf.readEnum(UnknownReason.class), buf.readUtf(),
                        LootInvocationCodec.readPath(buf), buf.readUtf()));
            }
            observations.put(key, causes);
        }
        return observations;
    }

    private static void writeInvocations(RegistryFriendlyByteBuf buf, Entries entries) {
        var defaultRef = entries.defaultRef();
        buf.writeBoolean(defaultRef != null);
        if (defaultRef != null) LootInvocationCodec.REFERENCE.encode(buf, defaultRef);
        LootInvocationCodec.REFERENCE.encode(buf, entries.previewRef());
        buf.writeVarInt(entries.entryRefs().size());
        entries.entryRefs().forEach(ref -> LootInvocationCodec.REFERENCE.encode(buf, ref));
    }

    private static Entries readInvocations(RegistryFriendlyByteBuf buf) {
        var defaultRef = buf.readBoolean() ? LootInvocationCodec.REFERENCE.decode(buf) : null;
        var previewRef = LootInvocationCodec.REFERENCE.decode(buf);
        int count = readCount(buf);
        var entries = new ArrayList<LootInvocationRef>(count);
        for (int i = 0; i < count; i++) entries.add(LootInvocationCodec.REFERENCE.decode(buf));
        return new Entries(defaultRef, previewRef, entries);
    }

    private static void writeOptions(RegistryFriendlyByteBuf buf, @Nullable SimulationOptions options,
                                     CatalogRuleCodec.Writer rules, @Nullable CatalogEncodingProfile profile) {
        buf.writeBoolean(options != null);
        if (options == null) return;
        buf.writeVarLong(options.generation());
        var mods = options.controls().mods();
        buf.writeVarInt(mods.size());
        mods.keySet().stream().sorted().forEach(namespace -> {
            buf.writeUtf(namespace);
            JournalTextCodec.write(buf, mods.get(namespace));
        });
        buf.writeVarInt(options.conditions().size());
        for (var option : options.conditions()) {
            buf.writeUtf(option.id());
            rules.writeConditionRef(buf, option.condition(), profile);
            buf.writeVarInt(option.owners().size());
            option.owners().stream().sorted().forEach(buf::writeUtf);
        }
        buf.writeVarInt(options.groups().size());
        for (var group : options.groups()) {
            buf.writeUtf(group.id());
            buf.writeEnum(group.axis());
            buf.writeBoolean(group.entity().isPresent());
            group.entity().ifPresent(buf::writeEnum);
            buf.writeBoolean(group.truncate());
            buf.writeInt(group.offset().getX());
            buf.writeInt(group.offset().getY());
            buf.writeInt(group.offset().getZ());
            buf.writeUtf(group.defaultOptionId());
            buf.writeVarInt(group.owners().size());
            group.owners().stream().sorted().forEach(buf::writeUtf);
            buf.writeBoolean(group.requiresPlayer());
            buf.writeVarInt(group.options().size());
            for (var option : group.options()) {
                buf.writeUtf(option.id());
                buf.writeResourceLocation(option.representative());
            }
        }
        buf.writeVarInt(options.tools().size());
        for (var tool : options.tools()) {
            buf.writeResourceLocation(tool.id());
            JournalTextCodec.writeOptional(buf, CatalogIndexData.customName(tool.id(), tool.displayName()));
            JournalTextCodec.writeOptional(buf, tool.predicateText());
        }
        buf.writeVarInt(options.enchantments().size());
        options.enchantments().entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(ResourceLocation::toString)))
                .forEach(entry -> {
                    buf.writeResourceLocation(entry.getKey());
                    buf.writeVarInt(entry.getValue());
                });
        buf.writeBoolean(options.budgetExhausted());
        buf.writeBoolean(options.toolSelectionAllowed());
        ScenarioWorldConstraints.STREAM_CODEC.encode(buf, options.worldConstraints());
    }

    private static @Nullable SimulationOptions readOptions(RegistryFriendlyByteBuf buf, CatalogRuleCodec.Reader rules) {
        if (!buf.readBoolean()) return null;
        long generation = buf.readVarLong();
        int count = SimulationInputCodec.count(buf, ScenarioControls.MAX_MODS);
        Map<String, Component> mods = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            mods.put(buf.readUtf(), JournalTextCodec.read(buf));
        }
        count = SimulationInputCodec.count(buf, SimulationScenarioPlanner.MAX_CONDITIONS);
        List<ConditionOption> conditions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = buf.readUtf();
            var condition = rules.readConditionRef(buf);
            int ownerCount = SimulationInputCodec.count(buf, ScenarioControls.MAX_MODS + 1);
            Set<String> owners = new LinkedHashSet<>();
            for (int owner = 0; owner < ownerCount; owner++) owners.add(buf.readUtf());
            conditions.add(new ConditionOption(id, condition, owners));
        }
        count = SimulationInputCodec.count(buf, ScenarioControls.MAX_GROUPS);
        List<ExclusiveScenarioGroup> groups = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = buf.readUtf();
            Axis axis = buf.readEnum(Axis.class);
            var entity = buf.readBoolean() ? Optional.of(buf.readEnum(EntityTarget.class)) : Optional.<EntityTarget>empty();
            boolean truncate = buf.readBoolean();
            var offset = new BlockPos(buf.readInt(), buf.readInt(), buf.readInt());
            String defaultId = buf.readUtf();
            int ownerCount = SimulationInputCodec.count(buf, ScenarioControls.MAX_MODS + 1);
            Set<String> owners = new LinkedHashSet<>();
            for (int owner = 0; owner < ownerCount; owner++) owners.add(buf.readUtf());
            boolean requiresPlayer = buf.readBoolean();
            int size = SimulationInputCodec.count(buf, ScenarioControls.MAX_GROUP_OPTIONS);
            List<ExclusiveScenarioGroup.Option> options = new ArrayList<>(size);
            for (int j = 0; j < size; j++) options.add(new ExclusiveScenarioGroup.Option(buf.readUtf(), buf.readResourceLocation()));
            groups.add(new ExclusiveScenarioGroup(id, axis, entity, truncate, offset, options, defaultId,
                    owners, requiresPlayer));
        }
        count = SimulationInputCodec.count(buf, 4096);
        List<ToolOption> tools = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ResourceLocation id = buf.readResourceLocation();
            Component name = CatalogIndexData.displayName(id, JournalTextCodec.readOptional(buf));
            Component predicate = JournalTextCodec.readOptional(buf);
            tools.add(new ToolOption(id, name, predicate));
        }
        count = SimulationInputCodec.count(buf, 256);
        Map<ResourceLocation, Integer> enchantments = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) enchantments.put(buf.readResourceLocation(), buf.readVarInt());
        return new SimulationOptions(generation, new ScenarioControls(conditions, mods, groups), tools, enchantments,
                buf.readBoolean(), buf.readBoolean(), ScenarioWorldConstraints.STREAM_CODEC.decode(buf));
    }

    // ==================== 概率与提示 ====================

    // 证据判别码按现有线路分配，扩充时追加新值。
    private static final int PROB_UNKNOWN = 0;
    private static final int PROB_EXACT = 1;
    private static final int PROB_SAMPLED = 2;
    private static final int PROB_NEEDS_CONDITION = 3;
    private static final int PROB_INTERVAL = 4;
    private static final int PROB_BASELINE = 5;
    private static final int PROB_EXCLUDED = 6;
    private static final int PROB_ESTIMATED = 7;
    private static final int PROB_OBSERVED = 8;
    private static final int PROB_JOINT = 9;

    private static void writeProbability(RegistryFriendlyByteBuf buf, Probability probability) {
        switch (probability) {
            case Probability.Unknown unknown -> {
                buf.writeByte(PROB_UNKNOWN);
                buf.writeEnum(unknown.reason());
            }
            case Probability.Exact exact -> {
                buf.writeByte(PROB_EXACT);
                buf.writeDouble(exact.fraction());
            }
            case Probability.Estimated(var lower, var upper) -> {
                buf.writeByte(PROB_ESTIMATED);
                buf.writeDouble(lower);
                buf.writeDouble(upper);
            }
            case Probability.Joint(var model, var layers, var observation) -> {
                buf.writeByte(PROB_JOINT);
                writeProbability(buf, model);
                buf.writeCollection(layers, LootMeasurementCodec::writeLayer);
                buf.writeNullable(observation, (out, counts) -> {
                    out.writeVarInt(counts.confirmed());
                    out.writeVarInt(counts.possible());
                    out.writeVarInt(counts.draws());
                });
            }
            case Probability.Observed(var confirmed, var possible, var draws) -> {
                buf.writeByte(PROB_OBSERVED);
                buf.writeVarInt(confirmed);
                buf.writeVarInt(possible);
                buf.writeVarInt(draws);
            }
            case Probability.Sampled sampled -> {
                buf.writeByte(PROB_SAMPLED);
                buf.writeVarInt(sampled.hits());
                buf.writeVarInt(sampled.draws());
                var confidence = sampled.confidence();
                buf.writeBoolean(confidence != null);
                if (confidence != null) buf.writeDouble(confidence.lower()).writeDouble(confidence.upper());
            }
            case Probability.Interval interval -> {
                buf.writeByte(PROB_INTERVAL);
                buf.writeDouble(interval.lower());
                buf.writeDouble(interval.upper());
                buf.writeEnum(interval.reason());
            }
            case Probability.Baseline baseline -> {
                buf.writeByte(PROB_BASELINE);
                buf.writeDouble(baseline.lower());
                buf.writeDouble(baseline.upper());
                buf.writeEnum(baseline.reason());
                UnknownReason referenceReason = baseline.referenceReason();
                buf.writeBoolean(referenceReason != null);
                if (referenceReason != null) {
                    buf.writeEnum(referenceReason);
                }
                buf.writeVarInt(baseline.excludedRules().size());
                baseline.excludedRules().forEach(buf::writeResourceLocation);
                var actualRange = baseline.actualRange();
                buf.writeBoolean(actualRange != null);
                if (actualRange != null) {
                    buf.writeDouble(actualRange.lower());
                    buf.writeDouble(actualRange.upper());
                    buf.writeEnum(actualRange.reason());
                }
                buf.writeBoolean(baseline.estimated());
            }
            case Probability.NeedsCondition needsCondition -> {
                buf.writeByte(PROB_NEEDS_CONDITION);
                writePathHints(buf, needsCondition.hints());
            }
            case Probability.Excluded ignored -> buf.writeByte(PROB_EXCLUDED);
        }
    }

    static Probability readProbability(RegistryFriendlyByteBuf buf) {
        int kind = buf.readByte();
        if (kind != PROB_JOINT) return readSimpleProbability(buf, kind);
        if (!(readSimpleProbability(buf, buf.readByte()) instanceof Probability.Evidence model)) {
            throw new DecoderException("Invalid experiment model");
        }
        int count = readCount(buf);
        var layers = new ArrayList<Probability.Layer>(count);
        for (int index = 0; index < count; index++) layers.add(LootMeasurementCodec.readLayer(buf));
        var observed = buf.readNullable(in -> new Probability.Observed(in.readVarInt(), in.readVarInt(), in.readVarInt()));
        return new Probability.Joint(model, layers, observed);
    }

    private static Probability readSimpleProbability(RegistryFriendlyByteBuf buf, int kind) {
        return switch (kind) {
            case PROB_UNKNOWN -> Probability.unknown(buf.readEnum(UnknownReason.class));
            case PROB_EXACT -> new Probability.Exact(buf.readDouble());
            case PROB_ESTIMATED -> new Probability.Estimated(buf.readDouble(), buf.readDouble());
            case PROB_OBSERVED -> new Probability.Observed(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
            case PROB_SAMPLED -> new Probability.Sampled(buf.readVarInt(), buf.readVarInt(),
                    buf.readNullable(in -> new Probability.Confidence(in.readDouble(), in.readDouble())));
            case PROB_NEEDS_CONDITION -> Probability.needsCondition(readPathHints(buf));
            case PROB_INTERVAL ->
                    new Probability.Interval(buf.readDouble(), buf.readDouble(), buf.readEnum(UnknownReason.class));
            case PROB_BASELINE -> {
                double lower = buf.readDouble();
                double upper = buf.readDouble();
                var reason = buf.readEnum(UnknownReason.class);
                var referenceReason = buf.readNullable(input -> input.readEnum(UnknownReason.class));
                int count = readCount(buf);
                List<ResourceLocation> excludedRules = new ArrayList<>(count);
                for (int i = 0; i < count; i++) excludedRules.add(buf.readResourceLocation());
                var actualRange = buf.readNullable(input ->
                        new Probability.Interval(input.readDouble(), input.readDouble(), input.readEnum(UnknownReason.class)));
                yield new Probability.Baseline(lower, upper, reason, referenceReason, excludedRules, actualRange,
                        buf.readBoolean());
            }
            case PROB_EXCLUDED -> new Probability.Excluded();
            default -> throw new IllegalArgumentException("Unknown probability kind: " + kind);
        };
    }

    private static void writePathHints(RegistryFriendlyByteBuf buf, List<PathHint> hints) {
        buf.writeVarInt(hints.size());
        for (PathHint hint : hints) {
            switch (hint) {
                case PathHint.ReferencesParameter parameter -> {
                    buf.writeByte(0);
                    buf.writeEnum(parameter.kind());
                    JournalTextCodec.writeOptional(buf, parameter.detail());
                }
                case PathHint.ReferencesScenario scenario -> {
                    buf.writeByte(1);
                    writeLabels(buf, scenario.labels());
                }
                case PathHint.UnresolvedConditions unresolved -> {
                    buf.writeByte(2);
                    writeLabels(buf, unresolved.labels());
                }
                case PathHint.LuckThreshold luck -> {
                    buf.writeByte(3);
                    buf.writeEnum(luck.kind());
                    buf.writeDouble(luck.value());
                }
            }
        }
    }

    private static List<PathHint> readPathHints(RegistryFriendlyByteBuf buf) {
        int count = readCount(buf);
        List<PathHint> hints = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            byte kind = buf.readByte();
            if (kind == 0) {
                ParameterKind parameterKind = buf.readEnum(ParameterKind.class);
                Component detail = JournalTextCodec.readOptional(buf);
                hints.add(new PathHint.ReferencesParameter(parameterKind, detail));
                continue;
            }
            if (kind == 1) {
                hints.add(new PathHint.ReferencesScenario(readList(buf, JournalTextCodec::read)));
            } else if (kind == 2) {
                hints.add(new PathHint.UnresolvedConditions(readList(buf, JournalTextCodec::read)));
            } else if (kind == 3) {
                hints.add(new PathHint.LuckThreshold(buf.readEnum(PathHint.LuckThreshold.Kind.class), buf.readDouble()));
            } else {
                throw new IllegalArgumentException("Unknown path hint kind: " + kind);
            }
        }
        return List.copyOf(hints);
    }

    // 逐路径幸运门槛与趋势：仅在非空时写入状态与枚举
    private static void writeLuckGate(RegistryFriendlyByteBuf buf, @Nullable LuckGate gate) {
        buf.writeBoolean(gate != null);
        if (gate == null) {
            return;
        }
        buf.writeBoolean(gate.impossible());
        buf.writeBoolean(gate.minLuck().isPresent());
        gate.minLuck().ifPresent(buf::writeDouble);
        buf.writeBoolean(gate.rangeLimited());
        buf.writeBoolean(gate.bonusRollsGate().isPresent());
        gate.bonusRollsGate().ifPresent(buf::writeDouble);
        buf.writeEnum(gate.trend());
    }

    @Nullable
    private static LuckGate readLuckGate(RegistryFriendlyByteBuf buf) {
        if (!buf.readBoolean()) {
            return null;
        }
        boolean impossible = buf.readBoolean();
        OptionalDouble minLuck = buf.readBoolean()
                ? OptionalDouble.of(buf.readDouble()) : OptionalDouble.empty();
        boolean rangeLimited = buf.readBoolean();
        OptionalDouble bonusRollsGate = buf.readBoolean()
                ? OptionalDouble.of(buf.readDouble()) : OptionalDouble.empty();
        LuckGate.Trend trend = buf.readEnum(LuckGate.Trend.class);
        return new LuckGate(impossible, minLuck, rangeLimited, bonusRollsGate, trend);
    }

    private static int originsMask(Set<LootOriginKind> origins) {
        int mask = 0;
        for (LootOriginKind kind : origins) {
            mask |= 1 << kind.ordinal();
        }
        return mask;
    }

    private static Set<LootOriginKind> originsFromMask(int mask) {
        Set<LootOriginKind> origins = EnumSet.noneOf(LootOriginKind.class);
        for (LootOriginKind kind : LootOriginKind.values()) {
            if ((mask & (1 << kind.ordinal())) != 0) {
                origins.add(kind);
            }
        }
        return origins;
    }

    static void writeStructure(RegistryFriendlyByteBuf buf, CatalogStructure structure) {
        buf.writeVarInt(structure.categories().size());
        for (CatalogCategoryDefinition category : structure.categories()) {
            buf.writeResourceLocation(category.id());
            buf.writeUtf(category.translationKey());
            buf.writeUtf(category.fallbackName());
            buf.writeUtf(category.descriptionKey());
            buf.writeUtf(category.descriptionFallback());
            buf.writeResourceLocation(category.iconItem());
            buf.writeVarInt(category.order());
        }
        buf.writeVarInt(structure.rootCategories().size());
        structure.rootCategories().entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(ResourceLocation::toString)))
                .forEach(entry -> {
                    buf.writeResourceLocation(entry.getKey());
                    buf.writeResourceLocation(entry.getValue());
                });
    }

    static CatalogStructure readStructure(RegistryFriendlyByteBuf buf) {
        int categoryCount = readCount(buf);
        List<CatalogCategoryDefinition> categories = new ArrayList<>(categoryCount);
        for (int i = 0; i < categoryCount; i++) {
            categories.add(new CatalogCategoryDefinition(buf.readResourceLocation(), buf.readUtf(),
                    buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readResourceLocation(), buf.readVarInt()));
        }
        int rootCount = readCount(buf);
        Map<ResourceLocation, ResourceLocation> roots = new LinkedHashMap<>();
        for (int i = 0; i < rootCount; i++) {
            roots.put(buf.readResourceLocation(), buf.readResourceLocation());
        }
        return new CatalogStructure(categories, roots);
    }
}
