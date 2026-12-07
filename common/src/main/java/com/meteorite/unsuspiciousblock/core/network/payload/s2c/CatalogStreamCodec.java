package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogEncodingProfile.Section;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogEncodingProfile.Value;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionDisplayRow;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionEffectKind;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionFidelity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler.UncertaintyLevel;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo.StaticCount;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto.ChildTableEntry;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto.ItemEntry;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootOriginKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Entries;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogCategoryDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ParameterKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioControls;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationScenarioPlanner;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ToolOption;
import com.meteorite.unsuspiciousblock.core.network.payload.SimulationInputCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import static com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogEncodingProfile.segment;
import static com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogEncodingProfile.value;

/**
 * 目录数据的线格式编解码——<b>全量目录同步</b>与<b>按需结果下发</b>共用这一份实现。
 * <p>
 * 抽出来的理由与项目里其它"唯一实现"边界相同：两条通道传的是同一个 {@link CatalogTableDto}，
 * 各写一份编解码的结果是"改了字段只更新了一处"，而症状会是客户端读到错位的字节流——
 * 那是最难从现象反推成因的一类错误。条件列表的顺序尤其敏感（目录获取路径在条件列表后依次传输
 * {@code functionUncertainty}、{@code luckAffected} 与幸运门槛），因此连字节顺序都由本类独裁。
 * <p>
 * 概率值编码为 1 字节状态 + 按需载荷：{@code Unknown} 带原因枚举、{@code NeedsCondition}
 * 带静态信息性提示、{@code Measured} 带单值或区间、{@code Unreachable} 无载荷。
 * <p>
 * 本轮新增两个字段，都是**追加在各自结构的末尾**，因此新旧读写必须成套发布（同版本客户端/服务端）：
 * 物品条目的 {@code origins} 来源位图（紧随兼容字段 {@code injected} 之后），以及获取路径末尾的
 * **有界静态函数树**（类型 + 本地化描述 + 保真度 + 效果类别 + 函数自身条件 + 子函数 + 有界元数据）。
 * 函数树只传结构化摘要：不传 {@code LootItemFunction} 对象、{@code LootContext}、{@code ItemStack}
 * 或完整原始 JSON（规划 §4.8）。
 */
final class CatalogStreamCodec {
    private CatalogStreamCodec() {
    }

    // Component 的对象键排序，数组保留文本/样式的语义顺序。
    private static String componentJson(Component component, RegistryFriendlyByteBuf buf) {
        return stableJson(JsonParser.parseString(
                Component.Serializer.toJson(component, buf.registryAccess()))).toString();
    }

    private static JsonElement stableJson(JsonElement element) {
        if (element.isJsonObject()) {
            JsonObject object = new JsonObject();
            element.getAsJsonObject().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> object.add(entry.getKey(), stableJson(entry.getValue())));
            return object;
        }
        if (element.isJsonArray()) {
            JsonArray array = new JsonArray();
            element.getAsJsonArray().forEach(value -> array.add(stableJson(value)));
            return array;
        }
        return element;
    }

    // ==================== 单表 ====================

    static void writeTable(RegistryFriendlyByteBuf buf, CatalogTableDto table) {
        writeTable(buf, table, null);
    }

    static void writeTable(RegistryFriendlyByteBuf buf, CatalogTableDto table, @Nullable CatalogEncodingProfile profile) {
        int start = buf.writerIndex();
        writeOptions(buf, table.options(), profile);
        buf.writeResourceLocation(table.id());
        buf.writeUtf(table.hash());
        buf.writeUtf(componentJson(table.displayName(), buf));
        buf.writeUtf(table.type());
        buf.writeEnum(table.evaluationStatus());
        buf.writeBoolean(table.possibleUnlisted());
        buf.writeBoolean(table.excludedEntries());
        buf.writeCollection(table.projectionCoverage().gaps().stream().sorted().toList(), FriendlyByteBuf::writeEnum);

        segment(profile, Section.HEADER, start);
        start = buf.writerIndex();
        buf.writeVarInt(table.childTables().size());
        table.childTables().forEach(buf::writeResourceLocation);
        segment(profile, Section.CHILDREN, start);

        start = buf.writerIndex();
        buf.writeVarInt(table.items().size());
        segment(profile, Section.ITEMS, start);
        for (ItemEntry item : table.items()) {
            start = buf.writerIndex();
            buf.writeResourceLocation(item.id());
            buf.writeUtf(componentJson(item.displayName(), buf));
            segment(profile, Section.ITEMS, start);
            start = buf.writerIndex();
            buf.writeBoolean(item.tooltipHint() != null);
            if (item.tooltipHint() != null) {
                buf.writeUtf(componentJson(item.tooltipHint(), buf));
            }
            segment(profile, Section.HINTS, start);
            start = buf.writerIndex();
            writeProbability(buf, item.probability(), profile);
            buf.writeUtf(item.signature().toStoredKey());
            buf.writeVarInt(item.acquisitionPaths().size());
            segment(profile, Section.ITEMS, start);
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                writePath(buf, path, profile);
            }
            start = buf.writerIndex();
            writeOrigins(buf, item.origins());
            segment(profile, Section.ITEMS, start);
            start = buf.writerIndex();
            writePathHints(buf, item.adjustmentHints(), profile);
            segment(profile, Section.HINTS, start);
        }

        start = buf.writerIndex();
        buf.writeVarInt(table.childProbabilities().size());
        for (ChildTableEntry child : table.childProbabilities()) {
            buf.writeResourceLocation(child.tableId());
            writeProbability(buf, child.probability(), profile);
            writeConditionList(buf, child.conditions(), profile);
            writePathHints(buf, child.adjustmentHints(), profile);
            buf.writeVarInt(child.calls().size());
            child.calls().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey(Comparator.comparing(LootInvocationAddress::toString)))
                    .forEach(entry -> {
                        LootInvocationCodec.ADDRESS.encode(buf, entry.getKey());
                        writeProbability(buf, entry.getValue(), profile);
                    });
        }
        buf.writeVarInt(table.sourceGroups().size());
        table.sourceGroups().keySet().stream().sorted().forEach(source -> {
            buf.writeUtf(source);
            writeProbability(buf, table.sourceGroups().get(source), profile);
        });
        buf.writeVarInt(table.modifierNotices().omitted());
        buf.writeVarInt(table.modifierNotices().notices().size());
        for (ModifierNotice notice : table.modifierNotices().notices()) {
            buf.writeResourceLocation(notice.id());
            buf.writeUtf(componentJson(notice.source(), buf));
            buf.writeEnum(notice.impact());
            buf.writeBoolean(notice.worldDependent());
            buf.writeUtf(notice.diagnostic(), ModifierNotice.MAX_DIAGNOSTIC_LENGTH);
            writeConditionList(buf, notice.conditions(), profile);
        }
        segment(profile, Section.CHILDREN, start);
        start = buf.writerIndex();
        writeBranches(buf, table.branches(), profile);
        writeInvocations(buf, table.invocations());
        buf.writeVarInt(table.causes().size());
        table.causes().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            buf.writeUtf(entry.getKey());
            buf.writeVarInt(entry.getValue().size());
            entry.getValue().forEach(cause -> {
                buf.writeEnum(cause.reason());
                buf.writeUtf(cause.stage());
                LootInvocationCodec.writePath(buf, cause.path());
                buf.writeUtf(cause.operation());
            });
        });
        buf.writeVarInt(table.identities().size());
        table.identities().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            buf.writeResourceLocation(entry.getKey());
            writeProbability(buf, entry.getValue(), profile);
        });
        segment(profile, Section.HEADER, start);
    }

    static void writeBranches(RegistryFriendlyByteBuf buf, List<ScenarioBranch> branches) {
        writeBranches(buf, branches, null);
    }

    private static void writeBranches(RegistryFriendlyByteBuf buf, List<ScenarioBranch> branches,
                                      @Nullable CatalogEncodingProfile profile) {
        buf.writeVarInt(branches.size());
        for (var branch : branches) {
            buf.writeUtf(branch.kind());
            buf.writeUtf(branch.target());
            writeConditionList(buf, branch.conditions(), profile);
            writeConditionList(buf, branch.requirements(), profile);
            writeLuckGate(buf, branch.luck());
            buf.writeBoolean(branch.uncertain());
            buf.writeUtf(branch.injectionSource());
            buf.writeUtf(branch.injectionMode());
            buf.writeUtf(branch.reference());
            buf.writeBoolean(branch.recommendable());
            buf.writeUtf(branch.sourceKey());
        }
    }

    static CatalogTableDto readTable(RegistryFriendlyByteBuf buf) {
        SimulationOptions options = readOptions(buf);
        ResourceLocation tableId = buf.readResourceLocation();
        String hash = buf.readUtf();
        Component displayName = Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess());
        String type = buf.readUtf();
        EvaluationStatus evaluationStatus = buf.readEnum(EvaluationStatus.class);
        boolean possibleUnlisted = buf.readBoolean();
        boolean excludedEntries = buf.readBoolean();
        var gaps = EnumSet.noneOf(ProjectionCoverage.Gap.class);
        int gapCount = readCount(buf);
        if (gapCount > ProjectionCoverage.Gap.values().length) {
            throw new DecoderException("Too many loot projection coverage gaps");
        }
        for (int i = 0; i < gapCount; i++) {
            gaps.add(buf.readEnum(ProjectionCoverage.Gap.class));
        }

        int childCount = readCount(buf);
        List<ResourceLocation> childTables = new ArrayList<>(childCount);
        for (int i = 0; i < childCount; i++) {
            childTables.add(buf.readResourceLocation());
        }

        int itemCount = readCount(buf);
        List<ItemEntry> items = new ArrayList<>(itemCount);
        for (int i = 0; i < itemCount; i++) {
            ResourceLocation itemId = buf.readResourceLocation();
            Component itemName = Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess());
            Component tooltipHint = buf.readBoolean()
                    ? Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess()) : null;
            Probability probability = readProbability(buf);
            LootResultSignature signature = LootResultSignature.fromStoredKey(buf.readUtf());
            if (signature == null) {
                signature = LootResultSignature.plain(itemId);
            }
            int pathCount = readCount(buf);
            List<LootAcquisitionPath> paths = new ArrayList<>(pathCount);
            for (int k = 0; k < pathCount; k++) {
                LootAcquisitionPath path = readPath(buf);
                paths.add(path);
                if (!gaps.contains(ProjectionCoverage.Gap.PATH_DESCRIPTION_TRUNCATED)
                        && path.functions().stream().anyMatch(CatalogStreamCodec::truncatedFunction)) {
                    gaps.add(ProjectionCoverage.Gap.PATH_DESCRIPTION_TRUNCATED);
                }
            }
            Set<LootOriginKind> origins = readOrigins(buf);
            items.add(new ItemEntry(itemId, itemName, tooltipHint, probability,
                    signature, paths, origins, readPathHints(buf)));
        }

        int childProbabilityCount = readCount(buf);
        List<ChildTableEntry> childProbabilities = new ArrayList<>(childProbabilityCount);
        for (int i = 0; i < childProbabilityCount; i++) {
            var childTable = buf.readResourceLocation();
            var probability = readProbability(buf);
            var conditions = readConditionList(buf);
            var hints = readPathHints(buf);
            int callCount = readCount(buf);
            var calls = new LinkedHashMap<LootInvocationAddress, Probability>();
            for (int j = 0; j < callCount; j++) {
                calls.put(LootInvocationCodec.ADDRESS.decode(buf), readProbability(buf));
            }
            childProbabilities.add(new ChildTableEntry(childTable, probability, conditions, hints, calls));
        }
        int groupCount = readCount(buf);
        Map<String, Probability> sourceGroups = new LinkedHashMap<>();
        for (int i = 0; i < groupCount; i++) {
            sourceGroups.put(buf.readUtf(), readProbability(buf));
        }
        int omitted = readCount(buf);
        int noticeCount = SimulationInputCodec.count(buf, ModifierNotice.MAX_NOTICES);
        List<ModifierNotice> notices = new ArrayList<>(noticeCount);
        for (int index = 0; index < noticeCount; index++) {
            var id = buf.readResourceLocation();
            var name = Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess());
            var impact = buf.readEnum(ModifierNotice.Impact.class);
            boolean world = buf.readBoolean();
            String diagnostic = buf.readUtf(ModifierNotice.MAX_DIAGNOSTIC_LENGTH);
            notices.add(new ModifierNotice(id, name, impact, world, readConditionList(buf), diagnostic));
        }
        List<ScenarioBranch> branches = readBranches(buf);
        var invocations = readInvocations(buf);
        var causes = readObservationCauses(buf);
        int identityCount = readCount(buf);
        var identities = new LinkedHashMap<ResourceLocation, Probability>(identityCount);
        for (int i = 0; i < identityCount; i++) {
            identities.put(buf.readResourceLocation(), readProbability(buf));
        }
        return new CatalogTableDto(tableId, hash, displayName, type, evaluationStatus,
                childTables, items, childProbabilities, options, branches, new ProjectionCoverage(gaps), possibleUnlisted, sourceGroups,
                new ModifierNotice.Summary(notices, omitted), invocations, causes, identities, excludedEntries);
    }

    private static Map<String, List<ObservationCause>> readObservationCauses(RegistryFriendlyByteBuf buf) {
        int count = readCount(buf);
        var observations = new LinkedHashMap<String, List<ObservationCause>>(count);
        for (int i = 0; i < count; i++) {
            String key = buf.readUtf();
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

    static void writeInvocations(RegistryFriendlyByteBuf buf, @Nullable Entries entries) {
        buf.writeBoolean(entries != null);
        if (entries == null) return;
        var defaultRef = entries.defaultRef();
        buf.writeBoolean(defaultRef != null);
        if (defaultRef != null) LootInvocationCodec.REFERENCE.encode(buf, defaultRef);
        LootInvocationCodec.REFERENCE.encode(buf, entries.previewRef());
        buf.writeVarInt(entries.entryRefs().size());
        entries.entryRefs().forEach(ref -> LootInvocationCodec.REFERENCE.encode(buf, ref));
    }

    static @Nullable Entries readInvocations(RegistryFriendlyByteBuf buf) {
        if (!buf.readBoolean()) return null;
        var defaultRef = buf.readBoolean() ? LootInvocationCodec.REFERENCE.decode(buf) : null;
        var previewRef = LootInvocationCodec.REFERENCE.decode(buf);
        int count = readCount(buf);
        var entries = new ArrayList<LootInvocationRef>(count);
        for (int i = 0; i < count; i++) entries.add(LootInvocationCodec.REFERENCE.decode(buf));
        return new Entries(defaultRef, previewRef, entries);
    }

    static List<ScenarioBranch> readBranches(RegistryFriendlyByteBuf buf) {
        int branchCount = readCount(buf);
        List<ScenarioBranch> branches = new ArrayList<>(branchCount);
        for (int index = 0; index < branchCount; index++) {
            branches.add(new ScenarioBranch(
                    buf.readUtf(), buf.readUtf(), readConditionList(buf), readConditionList(buf), readLuckGate(buf),
                    buf.readBoolean(), buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readBoolean(), buf.readUtf()));
        }
        return branches;
    }

    static void writeOptions(RegistryFriendlyByteBuf buf, @Nullable SimulationOptions options) {
        writeOptions(buf, options, null);
    }

    private static void writeOptions(RegistryFriendlyByteBuf buf, @Nullable SimulationOptions options,
                                     @Nullable CatalogEncodingProfile profile) {
        buf.writeBoolean(options != null);
        if (options == null) return;
        buf.writeVarLong(options.generation());
        var mods = options.controls().mods();
        buf.writeVarInt(mods.size());
        mods.forEach((namespace, name) -> {
            buf.writeUtf(namespace);
            buf.writeUtf(componentJson(name, buf));
        });
        buf.writeVarInt(options.conditions().size());
        for (var option : options.conditions()) {
            buf.writeUtf(option.id());
            writeCondition(buf, option.condition(), profile);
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
            buf.writeVarInt(group.options().size());
            for (var option : group.options()) {
                buf.writeUtf(option.id());
                buf.writeResourceLocation(option.representative());
            }
        }
        buf.writeVarInt(options.tools().size());
        for (var tool : options.tools()) {
            buf.writeResourceLocation(tool.id());
            buf.writeUtf(componentJson(tool.displayName(), buf));
            buf.writeBoolean(tool.predicateText() != null);
            if (tool.predicateText() != null)
                buf.writeUtf(componentJson(tool.predicateText(), buf));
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

    static @Nullable SimulationOptions readOptions(RegistryFriendlyByteBuf buf) {
        if (!buf.readBoolean()) return null;
        long generation = buf.readVarLong();
        int count = SimulationInputCodec.count(buf, ScenarioControls.MAX_MODS);
        Map<String, Component> mods = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            mods.put(buf.readUtf(), Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess()));
        }
        count = SimulationInputCodec.count(buf, SimulationScenarioPlanner.MAX_CONDITIONS);
        List<ConditionOption> conditions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = buf.readUtf();
            var condition = readCondition(buf);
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
            int size = SimulationInputCodec.count(buf, ScenarioControls.MAX_GROUP_OPTIONS);
            List<ExclusiveScenarioGroup.Option> options = new ArrayList<>(size);
            for (int j = 0; j < size; j++) options.add(new ExclusiveScenarioGroup.Option(buf.readUtf(), buf.readResourceLocation()));
            groups.add(new ExclusiveScenarioGroup(id, axis, entity, truncate, offset, options, defaultId));
        }
        count = SimulationInputCodec.count(buf, 4096);
        List<ToolOption> tools = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ResourceLocation id = buf.readResourceLocation();
            Component name = Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess());
            Component predicate = buf.readBoolean()
                    ? Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess()) : null;
            tools.add(new ToolOption(id, name, predicate));
        }
        count = SimulationInputCodec.count(buf, 256);
        Map<ResourceLocation, Integer> enchantments = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) enchantments.put(buf.readResourceLocation(), buf.readVarInt());
        return new SimulationOptions(generation, new ScenarioControls(conditions, mods, groups), tools, enchantments,
                buf.readBoolean(), buf.readBoolean(), ScenarioWorldConstraints.STREAM_CODEC.decode(buf));
    }

    private static void writePath(RegistryFriendlyByteBuf buf, LootAcquisitionPath path,
                                  @Nullable CatalogEncodingProfile profile) {
        int start = buf.writerIndex();
        buf.writeBoolean(path.sourceChildTable() != null);
        if (path.sourceChildTable() != null) {
            buf.writeResourceLocation(path.sourceChildTable());
        }
        buf.writeBoolean(path.sourceItemTag() != null);
        if (path.sourceItemTag() != null) {
            buf.writeResourceLocation(path.sourceItemTag());
        }
        segment(profile, Section.PATH, start);
        start = buf.writerIndex();
        writeConditionList(buf, path.entryConditions(), profile);
        writeConditionList(buf, path.inheritedConditions(), profile);
        segment(profile, Section.CONDITIONS, start);
        start = buf.writerIndex();
        buf.writeEnum(path.functionUncertainty());
        buf.writeBoolean(path.luckAffected());
        writeLuckGate(buf, path.luckGate());
        segment(profile, Section.PATH, start);
        start = buf.writerIndex();
        writeFunctionList(buf, path.functions(), profile);
        segment(profile, Section.FUNCTIONS, start);
        start = buf.writerIndex();
        writeNullableUtf(buf, path.inlineSource());
        buf.writeBoolean(path.countsForCompletion());
        writeNullableUtf(buf, path.modifierSource());
        var quantity = path.quantity();
        buf.writeBoolean(quantity != null);
        if (quantity != null) {
            buf.writeVarInt(quantity.min());
            buf.writeVarInt(quantity.max());
        }
        segment(profile, Section.PATH, start);
    }

    private static LootAcquisitionPath readPath(RegistryFriendlyByteBuf buf) {
        ResourceLocation sourceChildTable = buf.readBoolean() ? buf.readResourceLocation() : null;
        ResourceLocation sourceItemTag = buf.readBoolean() ? buf.readResourceLocation() : null;
        List<LootConditionInfo> entryConditions = readConditionList(buf);
        List<LootConditionInfo> inheritedConditions = readConditionList(buf);
        return new LootAcquisitionPath(sourceChildTable, sourceItemTag, entryConditions,
                inheritedConditions, buf.readEnum(UncertaintyLevel.class), buf.readBoolean(),
                readLuckGate(buf), List.of(), readFunctionList(buf), buf.readNullable(FriendlyByteBuf::readUtf),
                buf.readBoolean(), buf.readNullable(FriendlyByteBuf::readUtf),
                buf.readNullable(in -> new LootPathQuantity(in.readVarInt(), in.readVarInt())));
    }

    private static void writeNullableUtf(RegistryFriendlyByteBuf buf, @Nullable String value) {
        buf.writeBoolean(value != null);
        if (value != null) {
            buf.writeUtf(value);
        }
    }

    static int readCount(RegistryFriendlyByteBuf buf) {
        int count = buf.readVarInt();
        // 每个元素至少消费一个字节。限制一次预分配，同时允许目录整体跨片。
        if (count < 0 || count > buf.readableBytes() || count > 262_144) {
            throw new DecoderException("Archaeology catalog list exceeds the decoding budget");
        }
        return count;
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

    private static void writeProbability(RegistryFriendlyByteBuf buf, Probability probability,
                                         @Nullable CatalogEncodingProfile profile) {
        switch (probability) {
            case Probability.Unknown unknown -> {
                buf.writeByte(PROB_UNKNOWN);
                buf.writeEnum(unknown.reason());
            }
            case Probability.Exact exact -> {
                buf.writeByte(PROB_EXACT);
                buf.writeDouble(exact.fraction());
            }
            case Probability.Sampled sampled -> {
                buf.writeByte(PROB_SAMPLED);
                buf.writeVarInt(sampled.hits());
                buf.writeVarInt(sampled.draws());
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
            }
            case Probability.NeedsCondition needsCondition -> {
                buf.writeByte(PROB_NEEDS_CONDITION);
                writePathHints(buf, needsCondition.hints(), profile);
            }
            case Probability.Excluded ignored -> buf.writeByte(PROB_EXCLUDED);
        }
    }

    static Probability readProbability(RegistryFriendlyByteBuf buf) {
        int kind = buf.readByte();
        return switch (kind) {
            case PROB_UNKNOWN -> Probability.unknown(buf.readEnum(UnknownReason.class));
            case PROB_EXACT -> new Probability.Exact(buf.readDouble());
            case PROB_SAMPLED -> new Probability.Sampled(buf.readVarInt(), buf.readVarInt());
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
                yield new Probability.Baseline(lower, upper, reason, referenceReason, excludedRules, actualRange);
            }
            case PROB_EXCLUDED -> new Probability.Excluded();
            default -> throw new IllegalArgumentException("Unknown probability kind: " + kind);
        };
    }

    private static void writePathHints(RegistryFriendlyByteBuf buf, List<PathHint> hints,
                                       @Nullable CatalogEncodingProfile profile) {
        buf.writeVarInt(hints.size());
        for (PathHint hint : hints) {
            switch (hint) {
                case PathHint.ReferencesParameter parameter -> {
                    buf.writeByte(0);
                    buf.writeEnum(parameter.kind());
                    buf.writeBoolean(parameter.detail() != null);
                    if (parameter.detail() != null) {
                        buf.writeUtf(componentJson(parameter.detail(), buf));
                    }
                }
                case PathHint.ReferencesScenario scenario -> {
                    buf.writeByte(1);
                    writeConditionList(buf, scenario.conditions(), profile);
                }
                case PathHint.UnresolvedConditions unresolved -> {
                    buf.writeByte(2);
                    writeConditionList(buf, unresolved.conditions(), profile);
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
                Component detail = buf.readBoolean()
                        ? Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess()) : null;
                hints.add(new PathHint.ReferencesParameter(parameterKind, detail));
                continue;
            }
            if (kind == 1) {
                hints.add(new PathHint.ReferencesScenario(readConditionList(buf)));
            } else if (kind == 2) {
                hints.add(new PathHint.UnresolvedConditions(readConditionList(buf)));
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

    // ==================== 函数观测摘要 ====================

    // ==================== 来源集合 ====================

    // 来源集合按位图编码：枚举顺序变化会让旧客户端读错来源，因此只追加、不重排
    private static void writeOrigins(RegistryFriendlyByteBuf buf, Set<LootOriginKind> origins) {
        int mask = 0;
        for (LootOriginKind kind : origins) {
            mask |= 1 << kind.ordinal();
        }
        buf.writeVarInt(mask);
    }

    private static Set<LootOriginKind> readOrigins(RegistryFriendlyByteBuf buf) {
        int mask = buf.readVarInt();
        Set<LootOriginKind> origins = EnumSet.noneOf(LootOriginKind.class);
        for (LootOriginKind kind : LootOriginKind.values()) {
            if ((mask & (1 << kind.ordinal())) != 0) {
                origins.add(kind);
            }
        }
        return origins;
    }

    // ==================== 函数树 ====================

    // 单条路径最多 64 个函数节点、嵌套最多 16 层、元数据最多 32 项——与捕获预算同源，
    // 保证"有界结构化摘要"：编解码两侧都不接受无界输入
    private static final int MAX_FUNCTIONS_PER_PATH = 64;
    private static final int MAX_FUNCTION_DEPTH = 16;
    private static final int MAX_FUNCTION_METADATA = FunctionSemantics.MAX_METADATA;

    private static void writeFunctionList(RegistryFriendlyByteBuf buf, List<LootFunctionInfo> functions,
                                          @Nullable CatalogEncodingProfile profile) {
        int start = buf.writerIndex();
        int size = Math.min(functions.size(), MAX_FUNCTIONS_PER_PATH);
        buf.writeVarInt(size);
        for (int i = 0; i < size; i++) {
            LootFunctionInfo info = functions.get(i);
            if (i == size - 1 && functions.size() > size) {
                info = info.withMetadata(LootFunctionInfo.METADATA_TRUNCATED, "siblings");
            }
            writeFunction(buf, info, 0, profile);
        }
        value(profile, Value.FUNCTION_LIST, start);
    }

    private static boolean truncatedFunction(LootFunctionInfo info) {
        return info.metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED)
                || info.children().stream().anyMatch(CatalogStreamCodec::truncatedFunction);
    }

    private static List<LootFunctionInfo> readFunctionList(RegistryFriendlyByteBuf buf) {
        int count = SimulationInputCodec.count(buf, MAX_FUNCTIONS_PER_PATH);
        List<LootFunctionInfo> functions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            functions.add(readFunction(buf, 0));
        }
        return List.copyOf(functions);
    }

    // 递归写函数节点；到达深度上限时不再写子节点（读端按同样的上限解释）
    private static void writeFunction(RegistryFriendlyByteBuf buf, LootFunctionInfo info, int depth,
                                      @Nullable CatalogEncodingProfile profile) {
        int start = buf.writerIndex();
        buf.writeResourceLocation(info.functionType());
        buf.writeUtf(componentJson(info.description(), buf));
        buf.writeEnum(info.fidelity());
        buf.writeEnum(info.effect());
        writeConditionList(buf, info.conditions(), profile);
        // 子节点必须与读端同界：读端按 LootFunctionInfo.MAX_CHILDREN_PER_NODE 校验长度并拒绝越界。
        // 写端若不裁剪，一个合法的 65 个子函数的 sequence 就会让客户端整包解码失败。
        List<LootFunctionInfo> children = depth >= MAX_FUNCTION_DEPTH
                ? List.of()
                : info.children();
        Map<String, String> metadata = info.metadata();
        if (depth >= MAX_FUNCTION_DEPTH && !info.children().isEmpty()) {
            Map<String, String> marked = new LinkedHashMap<>(metadata);
            marked.put(LootFunctionInfo.METADATA_TRUNCATED, "depth");
            metadata = marked;
        }
        if (children.size() > LootFunctionInfo.MAX_CHILDREN_PER_NODE) {
            children = children.subList(0, LootFunctionInfo.MAX_CHILDREN_PER_NODE);
            Map<String, String> marked = new LinkedHashMap<>(metadata);
            marked.put(LootFunctionInfo.METADATA_TRUNCATED, "children");
            metadata = marked;
        }
        int childrenStart = buf.writerIndex();
        buf.writeVarInt(children.size());
        for (LootFunctionInfo child : children) {
            writeFunction(buf, child, depth + 1, profile);
        }
        value(profile, Value.FUNCTION_LIST, childrenStart);
        writeFunctionMetadata(buf, metadata);
        StaticCount count = info.staticCount();
        buf.writeBoolean(count != null);
        if (count != null) {
            buf.writeDouble(count.min());
            buf.writeDouble(count.max());
            buf.writeBoolean(count.add());
        }
        value(profile, Value.FUNCTION, start);
    }

    private static LootFunctionInfo readFunction(RegistryFriendlyByteBuf buf, int depth) {
        ResourceLocation functionType = buf.readResourceLocation();
        Component description = Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess());
        FunctionFidelity fidelity = buf.readEnum(FunctionFidelity.class);
        FunctionEffectKind effect = buf.readEnum(FunctionEffectKind.class);
        List<LootConditionInfo> conditions = readConditionList(buf);
        int childCount = SimulationInputCodec.count(buf, LootFunctionInfo.MAX_CHILDREN_PER_NODE);
        List<LootFunctionInfo> children = new ArrayList<>(depth >= MAX_FUNCTION_DEPTH ? 0 : childCount);
        for (int i = 0; i < childCount; i++) {
            LootFunctionInfo child = readFunction(buf, depth + 1);
            if (depth < MAX_FUNCTION_DEPTH) {
                children.add(child);
            }
        }
        Map<String, String> metadata = readFunctionMetadata(buf);
        StaticCount count = buf.readNullable(in -> new StaticCount(in.readDouble(), in.readDouble(), in.readBoolean()));
        return new LootFunctionInfo(functionType, description, fidelity, effect, conditions, children, metadata, count);
    }

    private static void writeFunctionMetadata(RegistryFriendlyByteBuf buf, Map<String, String> metadata) {
        List<Map.Entry<String, String>> entries = new ArrayList<>(FunctionSemantics.wireMetadata(metadata).entrySet());
        int size = Math.min(entries.size(), MAX_FUNCTION_METADATA);
        buf.writeVarInt(size);
        for (int i = 0; i < size; i++) {
            Map.Entry<String, String> entry = entries.get(i);
            buf.writeUtf(entry.getKey(), 64);
            buf.writeUtf(entry.getValue(), 512);
        }
    }

    private static Map<String, String> readFunctionMetadata(RegistryFriendlyByteBuf buf) {
        int count = SimulationInputCodec.count(buf, MAX_FUNCTION_METADATA);
        Map<String, String> metadata = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            metadata.put(buf.readUtf(64), buf.readUtf(512));
        }
        return metadata;
    }

    // ==================== 条件树 ====================

    private static void writeConditionList(RegistryFriendlyByteBuf buf, List<LootConditionInfo> conditions,
                                          @Nullable CatalogEncodingProfile profile) {
        int start = buf.writerIndex();
        buf.writeVarInt(conditions.size());
        for (LootConditionInfo condition : conditions) {
            writeCondition(buf, condition, profile);
        }
        value(profile, Value.CONDITION_LIST, start);
    }

    static List<LootConditionInfo> readConditionList(RegistryFriendlyByteBuf buf) {
        int count = readCount(buf);
        List<LootConditionInfo> conditions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            conditions.add(readCondition(buf));
        }
        return conditions;
    }

    private static void writeCondition(RegistryFriendlyByteBuf buf, LootConditionInfo info,
                                       @Nullable CatalogEncodingProfile profile) {
        int start = buf.writerIndex();
        buf.writeResourceLocation(info.conditionType());
        buf.writeUtf(componentJson(info.description(), buf));
        buf.writeBoolean(info.probability() != null);
        if (info.probability() != null) buf.writeFloat(info.probability());
        buf.writeUtf(info.identity().key());
        buf.writeBoolean(info.identity().semantic());
        buf.writeEnum(info.kind());
        writeConditionList(buf, info.logicChildren(), profile);
        writeDisplayRows(buf, info.displayRows());
        writeConditionMetadata(buf, info.metadata());
        writeSemantics(buf, info.semantics());
        value(profile, Value.CONDITION, start);
    }

    private static LootConditionInfo readCondition(RegistryFriendlyByteBuf buf) {
        ResourceLocation type = buf.readResourceLocation();
        Component description = Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess());
        Float probability = buf.readBoolean() ? buf.readFloat() : null;
        ConditionIdentity identity = new ConditionIdentity(buf.readUtf(), buf.readBoolean());
        ConditionTree.Kind kind = buf.readEnum(ConditionTree.Kind.class);
        List<LootConditionInfo> children = readConditionList(buf);
        List<ConditionDisplayRow> rows = readDisplayRows(buf);
        return new LootConditionInfo(type, description, probability, kind, children, rows,
                readConditionMetadata(buf), null, identity, readSemantics(buf));
    }

    private enum SemanticKind {UNKNOWN, CONTROLLED, CHANCE, ENCHANTED, TOOL, UNIFORM, SURVIVES_EXPLOSION, ATTACKER_CHANCE}

    private static void writeSemantics(RegistryFriendlyByteBuf buf, ConditionSemantics semantics) {
        switch (semantics) {
            case ConditionSemantics.Unknown unknown -> {
                buf.writeEnum(SemanticKind.UNKNOWN);
                buf.writeUtf(unknown.reason());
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
                buf.writeResourceLocation(chance.enchantment());
                buf.writeVarInt(chance.probabilities().size());
                chance.probabilities().forEach(buf::writeFloat);
            }
            case ConditionSemantics.ToolPredicate tool -> {
                buf.writeEnum(SemanticKind.TOOL);
                writeSemanticIds(buf, tool.items());
                buf.writeBoolean(tool.anyItem());
                buf.writeVarInt(tool.minCount());
                buf.writeVarInt(tool.maxCount());
                buf.writeVarInt(tool.components().size());
                for (var component : tool.components()) {
                    buf.writeEnum(component.component());
                    buf.writeVarInt(component.requirements().size());
                    for (var requirement : component.requirements()) {
                        writeSemanticIds(buf, requirement.ids());
                        buf.writeBoolean(requirement.anyEnchantment());
                        buf.writeVarInt(requirement.min());
                        buf.writeVarInt(requirement.max());
                    }
                }
                buf.writeVarInt(tool.unboundConstraints().size());
                tool.unboundConstraints().stream().sorted().forEach(buf::writeUtf);
            }
        }
    }

    private static ConditionSemantics readSemantics(RegistryFriendlyByteBuf buf) {
        return switch (buf.readEnum(SemanticKind.class)) {
            case UNKNOWN -> new ConditionSemantics.Unknown(buf.readUtf());
            case CONTROLLED ->
                    new ConditionSemantics.Controlled(buf.readEnum(ConditionSemantics.Controlled.Control.class));
            case CHANCE -> new ConditionSemantics.Chance(buf.readFloat());
            case UNIFORM -> new ConditionSemantics.UniformChance(buf.readFloat(), buf.readFloat());
            case SURVIVES_EXPLOSION -> new ConditionSemantics.SurvivesExplosion();
            case ATTACKER_CHANCE -> new ConditionSemantics.AttackerChance(buf.readFloat());
            case ENCHANTED -> {
                ResourceLocation id = buf.readResourceLocation();
                int count = SimulationInputCodec.count(buf, 4096);
                List<Float> probabilities = new ArrayList<>(count);
                for (int i = 0; i < count; i++) probabilities.add(buf.readFloat());
                yield new ConditionSemantics.EnchantedChance(id, probabilities);
            }
            case TOOL -> {
                Set<ResourceLocation> items = readSemanticIds(buf);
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
                                readSemanticIds(buf), buf.readBoolean(), buf.readVarInt(), buf.readVarInt()));
                    }
                    components.add(new ConditionSemantics.EnchantmentPredicate(component, requirements));
                }
                int residualCount = SimulationInputCodec.count(buf, buf.readableBytes());
                Set<String> unboundConstraints = new LinkedHashSet<>();
                for (int i = 0; i < residualCount; i++) unboundConstraints.add(buf.readUtf());
                yield new ConditionSemantics.ToolPredicate(items, any, min, max, components, unboundConstraints);
            }
        };
    }

    private static void writeSemanticIds(RegistryFriendlyByteBuf buf, Set<ResourceLocation> ids) {
        buf.writeVarInt(ids.size());
        ids.stream().sorted(Comparator.comparing(ResourceLocation::toString))
                .forEach(buf::writeResourceLocation);
    }

    private static Set<ResourceLocation> readSemanticIds(RegistryFriendlyByteBuf buf) {
        int count = SimulationInputCodec.count(buf, 4096);
        Set<ResourceLocation> ids = new LinkedHashSet<>();
        for (int i = 0; i < count; i++) ids.add(buf.readResourceLocation());
        return ids;
    }

    private static void writeDisplayRows(RegistryFriendlyByteBuf buf, List<ConditionDisplayRow> rows) {
        buf.writeVarInt(rows.size());
        for (ConditionDisplayRow row : rows) {
            buf.writeResourceLocation(row.conditionType());
            buf.writeUtf(componentJson(row.description(), buf));
            buf.writeBoolean(row.probability() != null);
            if (row.probability() != null) buf.writeFloat(row.probability());
            writeDisplayRows(buf, row.displayChildren());
            writeConditionMetadata(buf, row.metadata());
        }
    }

    private static List<ConditionDisplayRow> readDisplayRows(RegistryFriendlyByteBuf buf) {
        int count = readCount(buf);
        List<ConditionDisplayRow> rows = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            ResourceLocation type = buf.readResourceLocation();
            Component description = Component.Serializer.fromJson(buf.readUtf(), buf.registryAccess());
            Float probability = buf.readBoolean() ? buf.readFloat() : null;
            rows.add(new ConditionDisplayRow(type, description, probability, readDisplayRows(buf),
                    readConditionMetadata(buf)));
        }
        return List.copyOf(rows);
    }

    private static void writeConditionMetadata(RegistryFriendlyByteBuf buf, Map<String, String> metadata) {
        buf.writeVarInt(metadata.size());
        metadata.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            buf.writeUtf(entry.getKey());
            buf.writeUtf(entry.getValue());
        });
    }

    private static Map<String, String> readConditionMetadata(RegistryFriendlyByteBuf buf) {
        int count = readCount(buf);
        Map<String, String> metadata = new LinkedHashMap<>();
        for (int index = 0; index < count; index++) metadata.put(buf.readUtf(), buf.readUtf());
        return metadata;
    }

    // ==================== 分类结构 ====================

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
