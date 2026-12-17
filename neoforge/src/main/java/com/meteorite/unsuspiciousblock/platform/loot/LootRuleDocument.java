package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.EquipmentRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.platform.loot.LootDeclaredEffects.EffectDeclaration;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 战利品修改器声明的强类型边界 AST。
 * <p>
 * 外部数据包 JSON 在加载边界一次性解析并校验为本文件中的不可变记录，
 * 避免原始 JSON 穿透到规则编译与条件绑定逻辑中。
 */
sealed interface LootRuleDocument permits LootRuleDocument.StandaloneDocument, LootRuleDocument.OverlayDocument {
    /** 声明来源的数据包文件定位。 */
    ResourceLocation sourceFile();

    /** 声明使用的 Schema 版本号。 */
    int schemaVersion();

    /** 声明绑定的目标 GLM ID。 */
    ResourceLocation targetModifier();

    /** 可选的目标 GLM Codec 类型校验值。 */
    @Nullable ResourceLocation targetModifierType();

    /** 可选的 SemVer 兼容范围约束。 */
    @Nullable String modVersionRange();

    /** 可选的精确版本约束。 */
    @Nullable String exactModVersion();

    /**
     * 解析与绑定阶段的定位上下文，确保每条校验失败都能定位到文件、修改器与具体段落。
     */
    record ParseContext(ResourceLocation sourceFile,
                        @Nullable ResourceLocation targetModifier,
                        @Nullable String section) {
        public ParseContext {
            Objects.requireNonNull(sourceFile, "sourceFile");
        }

        ParseContext withModifier(ResourceLocation modifierId) {
            return new ParseContext(sourceFile, modifierId, section);
        }

        ParseContext withSection(String sectionName) {
            return new ParseContext(sourceFile, targetModifier, sectionName);
        }

        IllegalArgumentException fail(String message) {
            return new IllegalArgumentException(format(message));
        }

        IllegalArgumentException fail(String message, Throwable cause) {
            return new IllegalArgumentException(format(message), cause);
        }

        String format(String message) {
            StringBuilder builder = new StringBuilder("[file=").append(sourceFile);
            if (targetModifier != null) {
                builder.append(", modifier=").append(targetModifier);
            }
            if (section != null && !section.isBlank()) {
                builder.append(", section=").append(section);
            }
            return builder.append("] ").append(message).toString();
        }
    }

    /** 独立闭环声明：无需前置 SPI 或类型模板即可完整产出修改器领域语义。 */
    record StandaloneDocument(ResourceLocation sourceFile,
                              int schemaVersion,
                              ResourceLocation targetModifier,
                              @Nullable ResourceLocation targetModifierType,
                              @Nullable String modVersionRange,
                              @Nullable String exactModVersion,
                              TableSelector tables,
                              List<ContextRequirement> sharedRequirements,
                              BranchOrdering branchOrdering,
                              double noOpMass,
                              List<BranchSpec> branches,
                              List<CandidateGroupSpec> candidates) implements LootRuleDocument {
        public StandaloneDocument {
            Objects.requireNonNull(sourceFile, "sourceFile");
            Objects.requireNonNull(targetModifier, "targetModifier");
            Objects.requireNonNull(tables, "tables");
            Objects.requireNonNull(branchOrdering, "branchOrdering");
            sharedRequirements = List.copyOf(sharedRequirements);
            branches = List.copyOf(branches);
            candidates = List.copyOf(candidates);
        }
    }

    /** 叠加声明：在基础规则之上补充外层条件绑定、说明注解与开放候选。 */
    record OverlayDocument(ResourceLocation sourceFile,
                           int schemaVersion,
                           ResourceLocation targetModifier,
                           @Nullable ResourceLocation targetModifierType,
                           @Nullable String modVersionRange,
                           @Nullable String exactModVersion,
                           List<OuterConditionBindingSpec> conditionBindings,
                           AnnotationSpec annotations,
                           List<CandidateGroupSpec> candidates) implements LootRuleDocument {
        public OverlayDocument {
            Objects.requireNonNull(sourceFile, "sourceFile");
            Objects.requireNonNull(targetModifier, "targetModifier");
            Objects.requireNonNull(annotations, "annotations");
            conditionBindings = List.copyOf(conditionBindings);
            candidates = List.copyOf(candidates);
        }
    }

    /** 分支组合顺序模型。 */
    enum BranchOrdering {
        /** 各分支依次独立求值。 */
        SEQUENTIAL,
        /** 各分支严格互斥，剩余概率质量由 {@code noOpMass} 显式声明。 */
        EXCLUSIVE
    }

    /** 战利品表作用域选择器。 */
    sealed interface TableSelector permits UnrestrictedTables, PrefixTable, ExplicitTables, CodecTableList {}

    /** 不限定战利品表范围。 */
    record UnrestrictedTables() implements TableSelector {
        static final UnrestrictedTables INSTANCE = new UnrestrictedTables();
    }

    /** 按表路径前缀匹配。 */
    record PrefixTable(TableScope.Prefix prefix) implements TableSelector {
        public PrefixTable {
            Objects.requireNonNull(prefix, "prefix");
        }
    }

    /** 显式列举的精确战利品表 ID 集合。 */
    record ExplicitTables(Set<ResourceLocation> tableIds) implements TableSelector {
        public ExplicitTables {
            tableIds = Set.copyOf(tableIds);
        }
    }

    /** 从生效修改器 Codec JSON 读取的战利品表 ID 列表。 */
    record CodecTableList(CodecPath codecPath) implements TableSelector {
        public CodecTableList {
            Objects.requireNonNull(codecPath, "codecPath");
        }
    }

    /** 结构部件位置条件选择器。 */
    sealed interface StructureSelector permits ExplicitStructures, CodecStructureList {}

    /** 已按本代注册表与标签解析的结构部件条件。 */
    record ExplicitStructures(LootItemCondition predicate) implements StructureSelector {}

    /** 仅缺少目标路径时采用声明中的结构条件。 */
    record CodecStructureList(CodecPath codecPath, @Nullable LootItemCondition fallbackWhenAbsent) implements StructureSelector {}

    /** 单条独立执行分支的解析结果。 */
    record BranchSpec(String id,
                      TableSelector tables,
                      List<ContextRequirement> requirements,
                      List<LootItemCondition> predicates,
                      @Nullable StructureSelector locationStructures,
                      AnnotationSpec annotations,
                      TriggerDeclaration trigger,
                      EffectDeclaration effect,
                      boolean countsForCompletion) {
        public BranchSpec {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(tables, "tables");
            Objects.requireNonNull(annotations, "annotations");
            Objects.requireNonNull(trigger, "trigger");
            Objects.requireNonNull(effect, "effect");
            requirements = List.copyOf(requirements);
            predicates = List.copyOf(predicates);
        }
    }

    /** 规则分支或叠加层附带的场景假设与世界事实说明。 */
    record AnnotationSpec(@Nullable AssumptionSpec assumption, List<WorldConditionNoteSpec> worldConditions) {
        static final AnnotationSpec EMPTY = new AnnotationSpec(null, List.of());

        public AnnotationSpec {
            worldConditions = List.copyOf(worldConditions);
        }

        boolean isEmpty() {
            return assumption == null && worldConditions.isEmpty();
        }
    }

    /** 场景假设与可选的装备必要前提。 */
    record AssumptionSpec(String translationKey,
                          boolean completesTrigger,
                          @Nullable EquipmentRequirement necessaryEquipment) {
        public AssumptionSpec {
            Objects.requireNonNull(translationKey, "translationKey");
        }
    }

    /** 世界事实说明条目，可选签发为场景假设或格式化 Codec 门槛。 */
    record WorldConditionNoteSpec(String translationKey,
                                  boolean controlledAssumption,
                                  @Nullable CodecPath thresholdFromCodec) {
        public WorldConditionNoteSpec {
            Objects.requireNonNull(translationKey, "translationKey");
        }
    }

    /** 触发概率模型声明。 */
    sealed interface TriggerDeclaration permits ExactTrigger, UpperBoundTrigger, WorldFactTrigger {}

    /** 精确触发概率。 */
    record ExactTrigger(double probability) implements TriggerDeclaration {}

    /** 概率上界声明（支持字面量或从 Codec 读取浮点门槛）。 */
    record UpperBoundTrigger(@Nullable Double literalUpperBound,
                             @Nullable CodecPath upperBoundFromCodec,
                             boolean completesTrigger) implements TriggerDeclaration {}

    /** 世界事实触发声明。 */
    record WorldFactTrigger(@Nullable Double literalUpperBound,
                            @Nullable CodecPath upperBoundFromCodec,
                            boolean completesTrigger) implements TriggerDeclaration {}

    /** 叠加模式的外层未解析条件绑定声明。 */
    record OuterConditionBindingSpec(@Nullable String id,
                                     ResourceLocation conditionType,
                                     @Nullable LootItemCondition expectedCondition,
                                     @Nullable Integer matchIndex,
                                     PredicateSource predicateSource) {
        public OuterConditionBindingSpec {
            Objects.requireNonNull(conditionType, "conditionType");
            Objects.requireNonNull(predicateSource, "predicateSource");
        }
    }

    /** 外层条件替换谓词的来源。 */
    sealed interface PredicateSource permits LiteralPredicate, CodecPredicate {}

    /** 直接内联在声明 JSON 中的谓词对象。 */
    record LiteralPredicate(LootItemCondition predicate) implements PredicateSource {
        public LiteralPredicate {
            Objects.requireNonNull(predicate, "predicate");
        }
    }

    /** 从生效修改器 Codec JSON 中读取的谓词字段路径。 */
    record CodecPredicate(CodecPath codecPath) implements PredicateSource {
        public CodecPredicate {
            Objects.requireNonNull(codecPath, "codecPath");
        }
    }

    /** 开放候选物品组声明。 */
    record CandidateGroupSpec(String id,
                              TableSelector tables,
                              List<LootItemCondition> predicates,
                              List<ResourceLocation> items,
                              AnnotationSpec annotations,
                              boolean countsForCompletion) {
        public CandidateGroupSpec {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(tables, "tables");
            Objects.requireNonNull(annotations, "annotations");
            predicates = List.copyOf(predicates);
            items = List.copyOf(items);
        }
    }
}
