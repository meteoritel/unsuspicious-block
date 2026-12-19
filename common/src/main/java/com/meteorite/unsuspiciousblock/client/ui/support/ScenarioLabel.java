package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec.Chip;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Option;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.jetbrains.annotations.Nullable;

/**
 * 场景与原子条件勾选的展示文案工具：提供简洁勾选文本、超长列表折叠、当前勾选摘要与规范暗底 Tooltip。
 */
public final class ScenarioLabel {
    private static final String CONDITION_PREFIX = "screen.unsuspiciousblock.archaeology_journal.condition.";
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final String LIST_SEPARATOR_KEY = KEY_PREFIX + "function.param.list_separator";
    private static final int COMPACT_LIST_PREVIEW_LIMIT = 2;
    private static final long TICKS_PER_DAY = 24_000;
    private static final long SECONDS_PER_DAY = 86_400;
    private static final long DAWN_TICKS = 6_000;

    private ScenarioLabel() {
    }

    /**
     * 勾选框与列表行的紧凑文本：优先展示具象子描述，并对超长列表参数自动折叠为代表项与总数。
     */
    public static Component shortConditionLabel(ConditionPresentation condition) {
        if (condition.displayChildren().isEmpty()) {
            return conditionText(condition);
        }
        if (condition instanceof LootConditionInfo info && info.kind() != ConditionTree.Kind.LEAF) {
            return expression(condition);
        }
        List<? extends ConditionPresentation> children = condition.displayChildren();
        if (children.size() == 1) {
            return conditionText(children.getFirst());
        }
        MutableComponent joined = Component.empty();
        for (int index = 0; index < children.size(); index++) {
            if (index > 0) {
                joined.append(symbol(" · "));
            }
            joined.append(conditionText(children.get(index)));
        }
        return joined;
    }

    /** 网格顶栏优先展示有改动的地点与前提，再回落到代表地点。 */
    public static Component selectionSummary(SimulationOptions options, SimulationInput input) {
        List<Component> selected = new ArrayList<>();
        if (input.environment() == Environment.NATURAL) {
            selected.add(ScenarioControlsView.environmentLabel(Environment.NATURAL));
        }
        var groups = ScenarioControlsView.activeGroups(options, input).stream()
                .sorted(Comparator.comparing(group -> group.axis() != Axis.BIOME)).toList();
        for (var group : groups) {
            var option = selectedOption(group, input);
            if (option != null && !option.id().equals(group.defaultOptionId())) {
                selected.add(groupOptionLabel(options, group, option, true));
            }
        }
        for (ConditionOption option : options.conditions()) {
            if (ScenarioControlsView.isModified(option, input)) {
                selected.add(activeConditionLabel(option, input));
            }
        }
        if (selected.isEmpty()) {
            for (var group : groups) {
                var option = selectedOption(group, input);
                if (option != null) {
                    selected.add(groupOptionLabel(options, group, option, true));
                    break;
                }
            }
        }
        if (selected.isEmpty()) {
            selected.add(input.environment() == Environment.ALL && options.naturalEnvironment()
                    ? ScenarioControlsView.environmentLabel(Environment.ALL) : ScenarioSession.text("default_setup"));
        }
        return joined(selected);
    }

    /** 按地点、天气、时段、前提与模组范围列出此场景的生效选择。 */
    public static UiRichTooltipSpec selectionTooltipSpec(SimulationOptions options, SimulationInput input) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        if (input.environment() == Environment.NATURAL) {
            spec.iconLine(UiAtlas.TT_LOCATION,
                    ScenarioControlsView.environmentLabel(Environment.NATURAL).withStyle(TooltipBuilder.BODY), 0, false);
            int indent = UiAtlas.ICON_SIZE + 3;
            for (Component place : naturalLocationLines(options, true)) {
                spec.line(place.copy().withStyle(TooltipBuilder.LABEL), indent, false);
            }
        }
        for (var group : ScenarioControlsView.activeGroups(options, input)) {
            var option = selectedOption(group, input);
            if (option == null) continue;
            spec.line(ScenarioSession.text("groups.selection", groupTitle(group),
                    groupOptionLabel(options, group, option).copy().withStyle(TooltipBuilder.POSITIVE))
                    .copy().withStyle(TooltipBuilder.LABEL));
            ScenarioControlsView.groupTooltipDetails(options, group, option).forEach(spec::line);
        }
        for (ConditionOption option : options.conditions()) {
            if (option.inverted() || !option.active(input.disabledMods())) continue;
            if (Boolean.TRUE.equals(option.outcome(input.enabledConditions(), input.environment()))
                    || ScenarioControlsView.isModified(option, input)) {
                spec.iconLine(iconForOption(option),
                        activeConditionLabel(option, input).copy().withStyle(TooltipBuilder.BODY), 0, false);
            }
        }
        if (!options.controls().mods().isEmpty()) {
            spec.divider();
            if (input.disabledMods().isEmpty()) {
                spec.iconLine(UiAtlas.TT_MOD,
                        ScenarioSession.text("scope.all_included_value").copy().withStyle(TooltipBuilder.POSITIVE), 0, false);
            } else {
                options.controls().mods().forEach((modId, modName) -> {
                    if (input.disabledMods().contains(modId)) {
                        Component excluded = ScenarioSession.text("scope.excluded", modName);
                        spec.iconLine(UiAtlas.TT_MOD, excluded.copy().withStyle(TooltipBuilder.LABEL), 0, false);
                    }
                });
            }
        }
        ScenarioParams params = input.params();
        boolean showTool = options.toolSelectionAllowed() || !params.toolId().equals(ResourceLocation.withDefaultNamespace("air"));
        boolean showLuck = Float.compare(params.luck(), ScenarioParams.DEFAULT_LUCK) != 0;
        List<Chip> gear = new ArrayList<>();
        if (showTool) {
            gear.add(new Chip(UiAtlas.TT_TOOL, toolDisplayName(options, params).copy().withStyle(TooltipBuilder.BODY), true));
        }
        if (showLuck) {
            gear.add(new Chip(UiAtlas.TT_LUCK_UP,
                    ScenarioSession.text("params.luck_short", ProbabilityFormat.formatLuck(params.luck()))
                            .copy().withStyle(TooltipBuilder.ACCENT), true));
        }
        if (!gear.isEmpty() || !params.toolEnchantments().isEmpty()) {
            spec.divider();
            if (!gear.isEmpty()) spec.statStrip(gear, 0);
            params.toolEnchantments().forEach((id, level) -> {
                Component enchantment = ScenarioSession.text("params.enchant_level",
                        ScenarioParamsOverlay.enchantmentName(id), level);
                spec.iconLine(UiAtlas.TT_ENCHANT, enchantment.copy().withStyle(TooltipBuilder.ACCENT), 0, false);
            });
        }
        spec.line(ScenarioSession.text("conditions.tooltip_open").copy().withStyle(TooltipBuilder.HINT));
        return spec.build();
    }

    /** 单选区标题，带有实际作用对象和偏移时补充简短方位。 */
    public static Component groupTitle(ExclusiveScenarioGroup group) {
        List<Component> parts = new ArrayList<>();
        parts.add(Component.translatable(groupKey(group.axis())));
        group.entity().filter(target -> target != EntityTarget.THIS).ifPresent(target -> parts.add(
                Component.translatable(CONDITION_PREFIX + "entity_target." + target.getSerializedName())));
        if (!group.offset().equals(BlockPos.ZERO)) {
            parts.add(LootReadableFormat.offsetDescription(group.offset()));
        }
        return joined(parts);
    }

    /** 使用本地化分区成员、天气或时刻命名互斥选项，多成员分区使用紧凑名称。 */
    public static Component groupOptionLabel(SimulationOptions options, ExclusiveScenarioGroup group, Option option) {
        return groupOptionLabel(options, group, option, false);
    }

    private static Component groupOptionLabel(SimulationOptions options, ExclusiveScenarioGroup group, Option option,
                                              boolean shortComplement) {
        ResourceLocation value = option.representative();
        return switch (group.axis()) {
            case DIMENSION, BIOME -> {
                List<Component> members = partitionMemberLabels(options, group, option);
                if (members.isEmpty()) {
                    yield locationName(group.axis(), value);
                }
                if (members.size() > COMPACT_LIST_PREVIEW_LIMIT
                        && options.worldConstraints().isDefaultComplement(option.id())) {
                    String key = group.axis() == Axis.BIOME ? "groups.other_biomes" : "groups.other_dimensions";
                    yield shortComplement ? ScenarioSession.text(key + "_short")
                            : ScenarioSession.text(key, locationName(group.axis(), value));
                }
                yield formatNameList(members, true);
            }
            case WEATHER -> switch (value.getPath()) {
                case "rain" -> Component.translatable(CONDITION_PREFIX + "weather_check_raining");
                case "thunder" -> Component.translatable(CONDITION_PREFIX + "weather_check_thundering");
                default -> ScenarioSession.text("groups.clear_weather");
            };
            case TIME -> clockLabel(Long.parseLong(value.getPath()));
        };
    }

    static List<Component> partitionMemberLabels(SimulationOptions options, ExclusiveScenarioGroup group, Option option) {
        return options.worldConstraints().partitionMembers(option.id()).stream()
                .sorted(partitionMemberOrder(group.axis()))
                .map(id -> locationName(group.axis(), id))
                .toList();
    }

    static Component joinPartitionMemberLabels(List<Component> members) {
        return formatNameList(members, false);
    }

    private static Component locationName(Axis axis, ResourceLocation id) {
        String path = id.toLanguageKey(axis.name().toLowerCase(Locale.ROOT)).replace('/', '.');
        return Component.translatableWithFallback(path, LootReadableFormat.humanizePath(id.getPath()));
    }

    private static Comparator<ResourceLocation> partitionMemberOrder(Axis axis) {
        Comparator<ResourceLocation> order = Comparator.comparing(
                id -> !ResourceLocation.DEFAULT_NAMESPACE.equals(id.getNamespace()));
        if (axis == Axis.BIOME) {
            var level = Minecraft.getInstance().level;
            if (level != null) {
                var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
                order = order.thenComparing(id -> !biomes.getHolder(ResourceKey.create(Registries.BIOME, id))
                        .map(biome -> biome.is(BiomeTags.IS_OVERWORLD)).orElse(false));
            }
        }
        return order.thenComparing(Comparator.naturalOrder());
    }

    private static String groupKey(Axis axis) {
        return KEY_PREFIX + "simulation.groups." + axis.name().toLowerCase(Locale.ROOT);
    }

    private static Component clockLabel(long ticks) {
        long seconds = (ticks + DAWN_TICKS) % TICKS_PER_DAY * SECONDS_PER_DAY / TICKS_PER_DAY;
        long day = ticks / TICKS_PER_DAY;
        String clock = seconds % 60 == 0
                ? String.format(Locale.ROOT, "%02d:%02d", seconds / 3600, seconds / 60 % 60)
                : String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        return day == 0 ? Component.literal(clock) : ScenarioSession.text("groups.clock_day", day + 1, clock);
    }

    private static @Nullable Option selectedOption(ExclusiveScenarioGroup group, SimulationInput input) {
        return ScenarioControlsView.selectedGroupOptionId(group, input).flatMap(id -> group.options().stream()
                .filter(option -> option.id().equals(id)).findFirst()).orElse(null);
    }

    private static Component activeConditionLabel(ConditionOption option, SimulationInput input) {
        Component name = shortOptionLabel(option);
        return Boolean.FALSE.equals(option.outcome(input.enabledConditions(), input.environment()))
                ? Component.translatable(CONDITION_PREFIX + "op.not").append(name) : name;
    }

    private static Component joined(List<Component> parts) {
        MutableComponent line = Component.empty();
        for (Component part : parts) {
            if (!line.getSiblings().isEmpty()) line.append(" · ");
            line.append(part);
        }
        return line;
    }

    private static UiIcon iconForOption(ConditionOption option) {
        ConditionPresentation target = option.condition().displayChildren().size() == 1
                ? option.condition().displayChildren().getFirst() : option.condition();
        return AcquisitionPathSimplifier.classifyCondition(target).icon();
    }

    /** 返回用于场景摘要的条件短名，保留显式否定的含义。 */
    public static Component shortOptionLabel(ConditionOption option) {
        ConditionPresentation target = option.condition().displayChildren().size() == 1
                ? option.condition().displayChildren().getFirst() : option.condition();
        Component label = plainShortLabel(option.condition());
        if (target.description().getContents() instanceof TranslatableContents contents
                && contents.getArgs().length == 1
                && contents.getKey().startsWith(CONDITION_PREFIX)) {
            String sub = contents.getKey().substring(CONDITION_PREFIX.length());
            if ("location_check_dimension".equals(sub)
                    || "location_check_biomes".equals(sub)
                    || "location_check_structures".equals(sub)) {
                Component arg = contents.getArgs()[0] instanceof Component c
                        ? c.copy() : Component.literal(String.valueOf(contents.getArgs()[0]));
                label = compactListArgument(arg);
            }
        }
        return option.inverted() ? Component.translatable(CONDITION_PREFIX + "op.not").append(label) : label;
    }

    /** 穿透单子项的否定包装，供调用方定位可编辑的原子条件。 */
    public static LootConditionInfo unwrapNegation(LootConditionInfo condition) {
        while (condition.kind() == ConditionTree.Kind.NOT && condition.logicChildren().size() == 1) {
            condition = condition.logicChildren().getFirst();
        }
        return condition;
    }

    /**
     * 单个环境条件选项复选框的暗底 Tooltip（区分二态和三态前提，并对长列表自动折行）。
     */
    public static List<Component> conditionTooltipLines(ConditionOption option, @Nullable Boolean outcome,
                                                        boolean explicit) {
        return conditionTooltipLines(option.condition(), option.inverted(), outcome, explicit);
    }

    /** 返回三态条件的鼠标右键复位提示。 */
    public static Component rightClickResetHint() {
        return ScenarioSession.text("scope.right_click_reset").copy().withStyle(TooltipBuilder.HINT);
    }

    private static List<Component> conditionTooltipLines(ConditionPresentation condition, boolean inverted,
                                                         @Nullable Boolean outcome, boolean explicit) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        Component baseShort = plainShortLabel(condition);
        Component shortLabel = inverted
                ? Component.translatable(CONDITION_PREFIX + "op.not").append(baseShort)
                : baseShort;
        var titleStyle = Boolean.TRUE.equals(outcome) ? TooltipBuilder.POSITIVE
                : explicit && Boolean.FALSE.equals(outcome) ? TooltipBuilder.NEGATIVE : TooltipBuilder.BODY;
        spec.line(shortLabel.copy().withStyle(titleStyle));
        if (explicit) {
            var stateStyle = outcome == null ? TooltipBuilder.LABEL
                    : outcome ? TooltipBuilder.POSITIVE : TooltipBuilder.NEGATIVE;
            spec.line(ScenarioSession.text("scope.current_state",
                    ScenarioControlsView.state(outcome).copy().withStyle(stateStyle)).copy().withStyle(TooltipBuilder.LABEL));
        }
        if (inverted) {
            spec.line(ScenarioSession.text("conditions.inverted_hint").copy().withStyle(TooltipBuilder.LABEL));
        }

        String titleText = baseShort.getString();
        Component fullDesc = displayDescription(condition);
        if (condition.displayChildren().isEmpty() && !fullDesc.getString().equals(titleText)) {
            appendWrapped(spec, fullDesc, TooltipBuilder.LABEL);
        } else if (condition.displayChildren().size() > 1) {
            for (ConditionPresentation child : ProbabilityFormat.flattenGenericWrappers(condition.displayChildren())) {
                Component bullet = Component.literal("• ").withStyle(TooltipBuilder.HINT)
                        .append(displayDescription(child).copy().withStyle(TooltipBuilder.LABEL));
                appendWrapped(spec, bullet, null);
            }
        } else if (condition.displayChildren().size() == 1) {
            ConditionPresentation onlyChild = condition.displayChildren().getFirst();
            Component childDesc = displayDescription(onlyChild);
            if (!childDesc.getString().equals(titleText)) {
                appendWrapped(spec, childDesc, TooltipBuilder.LABEL);
            }
        }

        if (Minecraft.getInstance().options.advancedItemTooltips) {
            spec.line(Component.literal(condition.conditionType().toString()).copy().withStyle(TooltipBuilder.HINT));
        }

        if (!explicit) {
            String clickHint = Boolean.TRUE.equals(outcome) ? "conditions.click_uncheck" : "conditions.click_check";
            spec.line(ScenarioSession.text(clickHint).copy().withStyle(TooltipBuilder.HINT));
        }
        return spec.build().lines();
    }

    private static void appendWrapped(UiRichTooltipSpec.Builder spec, Component text,
                                      @Nullable ChatFormatting style) {
        Component styled = style == null ? text : text.copy().withStyle(style);
        for (Component line : ClientTooltipBridge.splitLines(styled, TooltipBuilder.DEFAULT_MAX_LINE_WIDTH)) {
            spec.line(line);
        }
    }

    /** 地点条件的两个选项对应位于部件内和外（羊皮纸浅底用，含超长列表折叠）。 */
    public static Component optionLabel(ConditionOption option) {
        Component label = shortConditionLabel(option.condition());
        return option.inverted() ? operator("op.not").append(label) : label;
    }

    public static Component symbol(String value) {
        return Component.literal(value).withStyle(style -> style.withColor(UnsuspiciousUiTheme.PARCHMENT.textScheme().accent()));
    }

    public static Component expression(ConditionPresentation condition) {
        ConditionTree.Kind kind = condition instanceof LootConditionInfo node ? node.kind() : ConditionTree.Kind.LEAF;
        if (kind == ConditionTree.Kind.NOT && condition.displayChildren().size() == 1) {
            ConditionPresentation child = condition.displayChildren().getFirst();
            boolean childAlreadyGrouped = child instanceof LootConditionInfo info
                    && (info.kind() == ConditionTree.Kind.ANY || info.kind() == ConditionTree.Kind.ALL)
                    && child.displayChildren().size() > 1;
            boolean wrapChild = child instanceof LootConditionInfo info
                    && info.kind() != ConditionTree.Kind.LEAF
                    && !childAlreadyGrouped;
            MutableComponent result = operator("op.not");
            if (wrapChild) {
                return result.append(symbol("(")).append(expression(child)).append(symbol(")"));
            }
            return result.append(expression(child));
        }
        if (kind == ConditionTree.Kind.ANY || kind == ConditionTree.Kind.ALL) {
            MutableComponent result = Component.empty();
            boolean multi = condition.displayChildren().size() > 1;
            if (multi) {
                result.append(symbol("("));
            }
            for (int index = 0; index < condition.displayChildren().size(); index++) {
                if (index > 0) {
                    result.append(operator(kind == ConditionTree.Kind.ANY ? "op.or" : "op.and"));
                }
                result.append(expression(condition.displayChildren().get(index)));
            }
            return multi ? result.append(symbol(")")) : result;
        }
        var label = conditionText(condition).copy();
        if (!condition.displayChildren().isEmpty()) {
            label.append(symbol("("));
            for (int index = 0; index < condition.displayChildren().size(); index++) {
                if (index > 0) {
                    label.append(symbol(" · "));
                }
                label.append(expression(condition.displayChildren().get(index)));
            }
            label.append(symbol(")"));
        }
        return label;
    }

    private static MutableComponent operator(String key) {
        return Component.translatable(CONDITION_PREFIX + key)
                .withStyle(style -> style.withColor(UnsuspiciousUiTheme.PARCHMENT.textScheme().accent()));
    }

    public static Component conditionText(ConditionPresentation condition) {
        var label = displayDescription(condition).copy().withStyle(style -> style.withColor(UnsuspiciousUiTheme.PARCHMENT.textScheme().body()));
        if (label.getContents() instanceof TranslatableContents contents) {
            Object[] values = contents.getArgs().clone();
            for (int index = 0; index < values.length; index++) {
                Component value = values[index] instanceof Component component ? component.copy()
                        : Component.literal(String.valueOf(values[index]));
                value = compactListArgument(value);
                values[index] = value.copy().withStyle(style -> style.withColor(UnsuspiciousUiTheme.PARCHMENT.textScheme().positive()));
            }
            String shortKey = contents.getKey().startsWith(CONDITION_PREFIX)
                    ? "screen.unsuspiciousblock.archaeology_journal.simulation.short."
                    + contents.getKey().substring(CONDITION_PREFIX.length())
                    : "";
            label = Component.translatableWithFallback(Language.getInstance().has(shortKey)
                    ? shortKey : contents.getKey(), contents.getFallback(), values).setStyle(label.getStyle());
        }
        return label;
    }

    private static Component compactListArgument(Component argument) {
        List<Component> items = extractJoinedList(argument);
        if (items.size() <= COMPACT_LIST_PREVIEW_LIMIT) {
            return argument;
        }
        Component separator = Component.translatable(LIST_SEPARATOR_KEY);
        MutableComponent preview = Component.empty().append(items.get(0).copy())
                .append(separator)
                .append(items.get(1).copy());
        return ScenarioSession.text("conditions.list_compact", preview, items.size());
    }

    /** 返回超过紧凑预览上限的群系、维度或结构列表，供卡片展开原始条目。 */
    public static List<Component> expandableLocationItems(ConditionPresentation condition) {
        if (AcquisitionPathSimplifier.classifyCondition(condition).mergeableList()
                && condition.description().getContents() instanceof TranslatableContents contents
                && contents.getArgs().length == 1 && contents.getArgs()[0] instanceof Component items) {
            return extractJoinedList(items);
        }
        return List.of();
    }

    private static List<Component> extractJoinedList(Component component) {
        List<Component> parts = new ArrayList<>();
        boolean emptyRoot = component.getContents() instanceof PlainTextContents plain && plain.text().isEmpty();
        if (!emptyRoot) {
            MutableComponent head = MutableComponent.create(component.getContents()).setStyle(component.getStyle());
            parts.add(head);
        }
        parts.addAll(component.getSiblings());
        if (parts.size() < 2 * COMPACT_LIST_PREVIEW_LIMIT + 1 || parts.size() % 2 == 0) {
            return List.of();
        }
        List<Component> items = new ArrayList<>((parts.size() + 1) / 2);
        for (int index = 0; index < parts.size(); index++) {
            Component part = parts.get(index);
            if (index % 2 == 1) {
                if (!(part.getContents() instanceof TranslatableContents sep)
                        || !LIST_SEPARATOR_KEY.equals(sep.getKey())) {
                    return List.of();
                }
            } else {
                items.add(part);
            }
        }
        return items;
    }

    public static Component displayDescription(ConditionPresentation node) {
        return node.description().copy();
    }

    /**
     * 从暗底上下文安全提取纯文本条件短名称（保留语义但剥离羊皮纸文字着色）。
     */
    public static Component plainShortLabel(ConditionPresentation condition) {
        return Component.literal(shortConditionLabel(condition).getString());
    }

    /**
     * 格式化表的自然生成地点（维度与生物群系）；未签发或无可读位置信息时返回 {@code null}。
     */
    public static @Nullable Component naturalLocationLabel(SimulationOptions options, boolean compact) {
        List<Component> lines = naturalLocationLines(options, compact);
        if (lines.isEmpty()) return null;
        return lines.size() == 1 ? lines.getFirst()
                : Component.empty().append(lines.getFirst()).append(Component.literal(" · ")).append(lines.get(1));
    }

    /** 按维度与群系分行返回表的自然生成地点，供 Tooltip 逐行展示；未签发或无可读位置信息时返回空列表。 */
    public static List<Component> naturalLocationLines(SimulationOptions options, boolean compact) {
        if (!options.naturalEnvironment()) {
            return List.of();
        }
        List<ResourceLocation> dimensions = options.worldConstraints().naturalDimensions();
        List<ResourceLocation> biomes = options.worldConstraints().naturalBiomes();
        List<Component> dimNames = dimensions.stream()
                .map(id -> (Component) Component.literal(JournalFormatHelper.formatDimensionName(id)))
                .toList();
        List<Component> biomeNames = biomes.stream()
                .map(id -> (Component) Component.literal(JournalFormatHelper.formatBiomeName(id)))
                .toList();
        List<Component> lines = new ArrayList<>(2);
        Component dimPart = formatLocationNames(dimNames, compact);
        if (dimPart != null) {
            lines.add(dimPart);
        }
        Component biomePart = formatLocationNames(biomeNames, compact);
        if (biomePart != null) {
            lines.add(biomePart);
        }
        return List.copyOf(lines);
    }

    private static @Nullable Component formatLocationNames(List<Component> names, boolean compact) {
        if (names.isEmpty()) {
            return null;
        }
        return formatNameList(names, compact);
    }

    private static Component formatNameList(List<Component> names, boolean compact) {
        Component separator = Component.translatable(LIST_SEPARATOR_KEY);
        if (compact && names.size() > COMPACT_LIST_PREVIEW_LIMIT) {
            MutableComponent preview = Component.empty().append(names.get(0).copy())
                    .append(separator)
                    .append(names.get(1).copy());
            return ScenarioSession.text("conditions.list_compact", preview, names.size());
        }
        MutableComponent joined = Component.empty().append(names.getFirst().copy());
        for (int index = 1; index < names.size(); index++) {
            joined.append(separator).append(names.get(index).copy());
        }
        return joined;
    }

    private static Component toolDisplayName(SimulationOptions options, ScenarioParams params) {
        for (var tool : options.tools()) {
            if (tool.id().equals(params.toolId())) {
                return tool.displayName();
            }
        }
        return new ItemStack(BuiltInRegistries.ITEM.get(params.toolId())).getHoverName();
    }
}
