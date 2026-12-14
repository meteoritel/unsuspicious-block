package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.render.UiPixelShapes;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.TooltipData;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.ConditionKind;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.DisplayCondition;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.DisplayPath;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.SimplifiedPaths;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalItemDetailAppender;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalTooltipBuilder;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.ScenarioAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 物品完整获取详情宽屏灯箱。
 *
 * <p>承接超长 Shift Tooltip 的深度查阅需求：顶部汇总物品档案、概率指标与推荐/返回动作，
 * 中部横向展示多途径公共条件，下方按多列卡片墙完整展开所有获取途径、全部生物群系标签与生成效果链，
 * 并实时标注当前场景下各条件的满足状态。</p>
 */
final class ItemDetailLightboxContent extends LightboxBoardContent {
    private static final UiTextScheme TEXT_COLORS = UnsuspiciousUiTheme.PARCHMENT.textScheme();
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int PAD = 8;
    private static final int SECTION_GAP = 8;
    private static final int CARD_GAP = 8;
    private static final int CARD_PAD = 8;
    private static final int ROW_GAP = 4;
    private static final int CHILD_INDENT = 10;
    private static final int ACCENT_STRIPE_W = 2;
    private static final int STRIPE_MET = 0xFF4F8E42;
    private static final int STRIPE_UNMET = 0xFFB8523B;
    private static final int STRIPE_NEUTRAL = 0xFFA67C42;
    // 多群系 / 多结构 / 多维度标签的展示上限，超出部分折叠为汇总标签
    private static final int LIGHTBOX_CHIP_LIMIT = 4;

    private final ResourceLocation tableId;
    private final Supplier<@Nullable TooltipData> dataSupplier;
    @Nullable
    private final UiAction onRecommend;
    @Nullable
    private final UiAction onBackToConditions;
    @Nullable
    private final UiAction onLocateInGrid;

    private @Nullable TooltipData cachedData;
    private @Nullable ScenarioTableSnapshot cachedSnapshot;
    private @Nullable Language cachedLanguage;
    private @Nullable Font cachedFont;
    private boolean cachedAdvanced;
    private int cachedViewportWidth = -1;

    private @Nullable HeaderCard headerCard;
    private @Nullable CommonCard commonCard;
    private final Set<String> expandedConditions = new LinkedHashSet<>();
    private final List<PathCard> pathCards = new ArrayList<>();
    private final List<ActionButton> actionButtons = new ArrayList<>();

    private record ActionButton(String id, UiRect rect, Component label, @Nullable UiIcon icon,
                                boolean primary) {
    }

    private record StatPill(UiRect rect, @Nullable UiIcon icon, List<FormattedCharSequence> lines, int color) {
    }

    private record HeaderCard(UiRect rect, ItemStack stack, List<FormattedCharSequence> title,
                              List<FormattedCharSequence> variants,
                              List<StatPill> pills,
                              @Nullable UiRect noteBoxRect,
                              UiIcon noteIcon,
                              List<FormattedCharSequence> notes) {
    }

    private record ConditionRow(int x, int y, int height, int guideX, boolean hasGuide, boolean lastChild,
                                UiIcon statusIcon, List<FormattedCharSequence> lines, int textColor,
                                List<TagChip> tags) {
    }

    private record TagChip(UiRect rect, String text, boolean action) {
    }

    private record TextBlock(int x, int y, @Nullable UiIcon icon,
                             List<FormattedCharSequence> lines, int color) {
    }

    private record CommonCard(UiRect rect, Component heading, int dividerY,
                              List<ConditionRow> conditions,
                              List<TextBlock> extras,
                              @Nullable List<FormattedCharSequence> advancedIds) {
    }

    private record PathCard(UiRect rect, int index, int stripeColor, int dividerY,
                            UiRect statusBadgeRect, int badgeBg, int badgeBorder,
                            Component statusLabel, int statusColor,
                            UiIcon statusIcon, List<ConditionRow> conditions,
                            List<TextBlock> extras,
                            @Nullable List<FormattedCharSequence> advancedIds) {
    }

    ItemDetailLightboxContent(ResourceLocation tableId,
                              Supplier<@Nullable TooltipData> dataSupplier,
                              @Nullable UiAction onRecommend,
                              @Nullable UiAction onBackToConditions,
                              @Nullable UiAction onLocateInGrid) {
        super(Component.translatable(KEY_PREFIX + "lightbox.item_detail.accessible"));
        this.tableId = Objects.requireNonNull(tableId);
        this.dataSupplier = Objects.requireNonNull(dataSupplier);
        this.onRecommend = onRecommend;
        this.onBackToConditions = onBackToConditions;
        this.onLocateInGrid = onLocateInGrid;
    }

    @Override
    protected boolean needsRebuild(Font font, UiRect viewport) {
        ItemGridPanel.TooltipData data = dataSupplier.get();
        ScenarioTableSnapshot snapshot = JournalClientConnection.scenario().snapshot(tableId);
        Language lang = Language.getInstance();
        boolean adv = Minecraft.getInstance().options.advancedItemTooltips;
        return cachedFont != font
                || cachedViewportWidth != viewport.width()
                || cachedLanguage != lang
                || cachedAdvanced != adv
                || !Objects.equals(cachedData, data)
                || cachedSnapshot != snapshot;
    }

    @Override
    protected void rebuildBoard(Font font, UiRect viewport) {
        cachedFont = font;
        cachedViewportWidth = viewport.width();
        cachedLanguage = Language.getInstance();
        cachedAdvanced = Minecraft.getInstance().options.advancedItemTooltips;
        cachedData = dataSupplier.get();
        cachedSnapshot = JournalClientConnection.scenario().snapshot(tableId);

        headerCard = null;
        commonCard = null;
        pathCards.clear();
        actionButtons.clear();

        if (cachedData == null || !cachedData.discovered()) {
            finishLayout(Math.max(240, viewport.width() - PAD * 2), 80);
            return;
        }

        int boardW = Math.clamp(viewport.width() - PAD * 2, 320, 640);
        int originX = Math.max(PAD, (viewport.width() - boardW) / 2);
        int cursorY = PAD;

        EvaluationContext eval = buildEvaluationContext(cachedSnapshot);
        SimplifiedPaths simplified = AcquisitionPathSimplifier.simplify(cachedData.acquisitionPaths(), true);

        // 1. 顶部物品档案头 + 操作按钮
        List<DisplayPath> paths = simplified.paths();
        boolean singlePath = paths.size() == 1;
        Component quantity = singlePath ? JournalTooltipBuilder.describePathQuantity(paths.getFirst().rawPaths()) : null;
        headerCard = layoutHeaderCard(font, cachedData, quantity, originX, cursorY, boardW);
        cursorY = headerCard.rect().bottom() + SECTION_GAP;

        // 2. 共同条件卡片（多路径提取出公共因子时横向全宽展示）
        boolean hasCommon = !simplified.commonConditions().isEmpty()
                || !simplified.commonSources().isEmpty()
                || !simplified.commonLuck().isEmpty()
                || !simplified.commonFunctions().isEmpty();
        if (hasCommon) {
            commonCard = layoutCommonCard(font, simplified, eval, originX, cursorY, boardW);
            cursorY = commonCard.rect().bottom() + SECTION_GAP;
        }

        // 3. 获取途径多列卡片墙（完整展开全部群系与效果，绝不截断）
        boolean headerOnly = singlePath && paths.getFirst().isEmpty()
                && (!cachedAdvanced || paths.getFirst().advancedIds().isEmpty());
        if (!paths.isEmpty() && !headerOnly) {
            int columns = paths.size() > 1 && boardW >= 420 ? 2 : 1;
            int colW = (boardW - CARD_GAP * (columns - 1)) / columns;
            int[] colBottoms = new int[columns];
            Arrays.fill(colBottoms, cursorY);
            for (DisplayPath path : paths) {
                int targetCol = shortestColumn(colBottoms);
                int cardX = originX + targetCol * (colW + CARD_GAP);
                int cardY = colBottoms[targetCol];
                PathCard card = layoutPathCard(font, path, eval, cardX, cardY, colW, !singlePath);
                pathCards.add(card);
                colBottoms[targetCol] = card.rect().bottom() + CARD_GAP;
            }
            int maxBottom = cursorY;
            for (int bottom : colBottoms) {
                maxBottom = Math.max(maxBottom, bottom);
            }
            cursorY = maxBottom;
        }

        finishLayout(originX + boardW + PAD, cursorY + PAD);
    }

    private HeaderCard layoutHeaderCard(Font font, ItemGridPanel.TooltipData data, @Nullable Component quantity,
                                        int x, int y, int width) {
        int innerX = x + CARD_PAD;
        int innerY = y + CARD_PAD;
        int slotSize = 28;

        int textX = innerX + slotSize + 8;
        int fullTextW = x + width - CARD_PAD - textX;
        Component rawTitle = data.displayName() != null ? data.displayName() : data.stack().getHoverName();
        var title = font.split(rawTitle, fullTextW);
        int curY = innerY + title.size() * (font.lineHeight + 1) + 2;
        List<Component> rawVariants = new ArrayList<>();
        JournalItemDetailAppender.append(rawVariants, data.stack());
        List<FormattedCharSequence> variantLines = new ArrayList<>();
        for (Component v : rawVariants) {
            variantLines.addAll(font.split(Component.literal(v.getString()), fullTextW));
        }
        curY += variantLines.size() * (font.lineHeight + 1);
        if (!variantLines.isEmpty()) {
            curY += 2;
        }

        // 顶部统计指标药丸（亮象牙徽章浮于暖金头卡之上）
        List<StatPill> pills = new ArrayList<>();
        int pillX = textX;
        int pillY = Math.max(curY, innerY + 13);
        int maxPillRight = x + width - CARD_PAD;
        int rowHeight = 0;
        var readings = JournalProbability.itemReadings(data.signature(), data.probability(), data.identityProbability());
        var probNotes = UiRichTooltipSpec.builder();
        List<StatEntry> stats = new ArrayList<>();
        for (var reading : readings) {
            stats.add(new StatEntry(UiAtlas.CHANCE_DICE, reading.label(), JournalProbability.color(reading.evidence())));
            reading.appendNotes(probNotes);
        }
        if (quantity != null) stats.add(new StatEntry(UiAtlas.TT_STACK, quantity, TEXT_COLORS.body()));
        stats.addAll(collectHeaderStats(data));
        for (StatEntry stat : stats) {
            int iconW = stat.icon() == null ? 0 : stat.icon().width() + 3;
            int inset = 10 + iconW;
            var plain = Component.literal(stat.text().getString());
            int pillW = Math.min(fullTextW, inset + font.width(plain));
            if (pillX > textX && pillX + pillW > maxPillRight) {
                pillX = textX;
                pillY += rowHeight + 4;
                rowHeight = 0;
            }
            var lines = font.split(plain, Math.max(1, pillW - inset));
            int pillH = Math.max(15, lines.size() * (font.lineHeight + 1) + 4);
            pills.add(new StatPill(new UiRect(pillX, pillY, pillW, pillH), stat.icon(), lines, stat.color()));
            rowHeight = Math.max(rowHeight, pillH);
            pillX += pillW + 5;
        }
        int bottomY = Math.max(innerY + slotSize, pillY + rowHeight);

        List<FormattedCharSequence> notes = new ArrayList<>();
        int noteBoxW = width - CARD_PAD * 2;
        int noteTextW = Math.max(60, noteBoxW - 24);
        for (Component noteLine : probNotes.build().lines()) {
            notes.addAll(font.split(Component.literal(noteLine.getString()), noteTextW));
        }
        UiRect noteBoxRect = null;
        if (!notes.isEmpty()) {
            int noteY = bottomY + 6;
            int noteH = Math.max(16, notes.size() * (font.lineHeight + 2) + 6);
            noteBoxRect = new UiRect(innerX, noteY, noteBoxW, noteH);
            bottomY = noteBoxRect.bottom();
        }

        bottomY = layoutActions(font, data, rawTitle, innerX, bottomY, width - CARD_PAD * 2);
        UiIcon noteIcon = JournalProbability.noteIcon(readings.isEmpty() ? null : readings.getFirst().evidence());
        UiRect rect = new UiRect(x, y, width, bottomY - y + CARD_PAD);
        return new HeaderCard(rect, data.stack(), title, variantLines, pills, noteBoxRect, noteIcon, notes);
    }

    private record HeaderAction(String id, Component label, @Nullable UiIcon icon, UiAction action) {}

    private int layoutActions(Font font, TooltipData data, Component title, int x, int bottom, int width) {
        List<HeaderAction> actions = new ArrayList<>();
        if (onRecommend != null && data.removal() == null && !data.adjustmentHints().isEmpty()) {
            actions.add(new HeaderAction("item_recommend", ScenarioSession.text("recommend.title"),
                    UiAtlas.icon(UiAtlas.Icon.RECOMMEND), onRecommend));
        }
        if (onLocateInGrid != null) {
            actions.add(new HeaderAction("item_locate", Component.translatable(KEY_PREFIX + "lightbox.locate_grid"),
                    null, onLocateInGrid));
        }
        if (onBackToConditions != null) {
            actions.add(new HeaderAction("item_back_cond", Component.translatable(KEY_PREFIX + "lightbox.back_conditions"),
                    UiAtlas.icon(UiAtlas.Icon.BACK), onBackToConditions));
        }
        int cursor = x;
        int top = bottom + 6;
        for (var action : actions) {
            boolean primary = action.action() == onRecommend;
            int reserve = action.icon() == null ? 12 : 22;
            int buttonWidth = Math.min(width, font.width(action.label()) + reserve);
            if (cursor != x && cursor + buttonWidth > x + width) {
                cursor = x;
                top += 20;
            }
            var bounds = new UiRect(cursor, top, buttonWidth, 16);
            var label = TextScroll.trimToWidth(font, action.label().getString(), buttonWidth - reserve, TextScroll.DEFAULT_ELLIPSIS);
            actionButtons.add(new ActionButton(action.id(), bounds, Component.literal(label), action.icon(), primary));
            var tip = primary ? JournalTooltipBuilder.buildRecommendRich(title) : UiRichTooltipSpec.of(List.of(action.label()));
            registerHotspot(action.id(), bounds, tip, action.action());
            cursor = bounds.right() + 4;
            bottom = bounds.bottom();
        }
        return bottom;
    }

    private record StatEntry(@Nullable UiIcon icon, Component text, int color) {
    }

    private static List<StatEntry> collectHeaderStats(ItemGridPanel.TooltipData data) {
        List<StatEntry> entries = new ArrayList<>();
        if (data.count() >= 0) {
            entries.add(new StatEntry(null,
                    Component.translatable(KEY_PREFIX + "acquired_value", data.count()),
                    data.count() > 0 ? JournalTextColors.COMPLETED : TEXT_COLORS.label()));
        }
        if (!data.declaredChances().isEmpty()) {
            entries.add(new StatEntry(null,
                    Component.translatable(KEY_PREFIX + "probability_trigger",
                            ProbabilityFormat.formatDeclaredChances(data.declaredChances())),
                    JournalTextColors.PROB_PROBABILISTIC));
        }
        LuckGate.Trend trend = LuckGate.Trend.NONE;
        boolean luckAffected = false;
        for (LootAcquisitionPath path : data.acquisitionPaths()) {
            luckAffected |= path.luckAffected();
            if (path.luckGate() != null) {
                trend = trend.combine(path.luckGate().trend());
            }
        }
        if (luckAffected || trend != LuckGate.Trend.NONE) {
            Component luckLabel = switch (trend) {
                case INCREASES -> Component.translatable(KEY_PREFIX + "luck_trend.increases");
                case DECREASES -> Component.translatable(KEY_PREFIX + "luck_trend.decreases");
                case MIXED -> Component.translatable(KEY_PREFIX + "luck_trend.mixed");
                case NONE -> Component.translatable(KEY_PREFIX + "probability_luck_dependent");
            };
            int luckColor = switch (trend) {
                case INCREASES -> JournalTextColors.COMPLETED;
                case DECREASES -> JournalTextColors.SEVERE;
                case MIXED, NONE -> TEXT_COLORS.accent();
            };
            entries.add(new StatEntry(UiAtlas.LUCK_ICON, luckLabel, luckColor));
        }
        if (data.removal() != null) {
            var owner = LootReadableFormat.modDisplayName(data.removal().ownerModId());
            entries.add(new StatEntry(UiAtlas.TT_MOD,
                    Component.translatable("screen.unsuspiciousblock.archaeology_journal.removed_by", owner),
                    JournalTextColors.COLLECTION));
        }
        if (data.signature() != null && data.signature().similarInjectionSource() != null) {
            entries.add(new StatEntry(UiAtlas.TT_MOD,
                    LootReadableFormat.modDisplayName(data.signature().similarInjectionSource()), JournalTextColors.COLLECTION));
        }
        return entries;
    }

    private CommonCard layoutCommonCard(Font font, SimplifiedPaths simplified, EvaluationContext eval,
                                        int x, int y, int width) {
        int innerX = x + CARD_PAD;
        int innerW = width - CARD_PAD * 2;
        int curY = y + CARD_PAD;
        Component heading = Component.translatable(KEY_PREFIX + "common_conditions_header");
        int dividerY = curY + font.lineHeight + 3;
        curY = dividerY + 5;

        List<ConditionRow> rows = new ArrayList<>();
        for (DisplayCondition cond : simplified.commonConditions()) {
            curY = appendConditionRows(font, "common/" + cond.key(), cond, eval, innerX, curY, innerW, 0, 0, false, rows);
        }
        List<TextBlock> extras = new ArrayList<>();
        curY = layoutExtras(font, simplified.commonLuck(), simplified.commonSources(),
                simplified.commonFunctions(), innerX, curY, innerW, extras);

        List<FormattedCharSequence> adv = null;
        if (cachedAdvanced && !simplified.commonAdvancedIds().isEmpty()) {
            String joined = String.join(", ", simplified.commonAdvancedIds().stream()
                    .map(ResourceLocation::toString).toList());
            adv = font.split(Component.literal(joined), innerW);
            curY += adv.size() * (font.lineHeight + 1) + 3;
        }
        UiRect rect = new UiRect(x, y, width, Math.max(28, curY - y + CARD_PAD - 2));
        return new CommonCard(rect, heading, dividerY, rows, extras, adv);
    }

    private PathCard layoutPathCard(Font font, DisplayPath path, EvaluationContext eval,
                                    int x, int y, int width, boolean showQuantity) {
        int innerX = x + ACCENT_STRIPE_W + CARD_PAD;
        int innerW = width - ACCENT_STRIPE_W - CARD_PAD * 2;
        int curY = y + CARD_PAD;

        ConditionTree.Truth pathTruth = evaluatePath(path, eval);
        int stripeColor = switch (pathTruth) {
            case TRUE -> STRIPE_MET;
            case FALSE -> STRIPE_UNMET;
            case UNKNOWN -> STRIPE_NEUTRAL;
        };
        int statusColor = switch (pathTruth) {
            case TRUE -> JournalTextColors.COMPLETED;
            case FALSE -> JournalTextColors.SEVERE;
            case UNKNOWN -> TEXT_COLORS.label();
        };
        int badgeBg = switch (pathTruth) {
            case TRUE -> JournalPalette.BADGE_MET_BG;
            case FALSE -> JournalPalette.BADGE_UNMET_BG;
            case UNKNOWN -> JournalPalette.BADGE_NEUTRAL_BG;
        };
        int badgeBorder = switch (pathTruth) {
            case TRUE -> JournalPalette.BADGE_MET_BORDER;
            case FALSE -> JournalPalette.BADGE_UNMET_BORDER;
            case UNKNOWN -> JournalPalette.BADGE_NEUTRAL_BORDER;
        };
        UiIcon statusIcon = truthIcon(pathTruth);
        Component statusLabel = ScenarioSession.text(switch (pathTruth) {
            case TRUE -> "branch.met";
            case FALSE -> "branch.unmet";
            case UNKNOWN -> "branch.uncertain";
        });

        int badgeH = Math.max(13, font.lineHeight + 4);
        int badgeW = Math.min(innerW, 4 + 10 + 3 + font.width(statusLabel) + 5);
        UiRect statusBadgeRect = new UiRect(x + width - CARD_PAD - badgeW, curY - 1, badgeW, badgeH);
        int dividerY = statusBadgeRect.bottom() + 3;
        curY = dividerY + 5;

        List<ConditionRow> rows = new ArrayList<>();
        if (path.conditions().isEmpty() && path.luckLines().isEmpty()
                && path.sources().isEmpty() && path.functions().isEmpty()) {
            List<FormattedCharSequence> lines = font.split(
                    Component.translatable(KEY_PREFIX + "acquisition_path_unconditional"), innerW - 14);
            int h = Math.max(font.lineHeight, 10);
            rows.add(new ConditionRow(innerX, curY, h, 0, false, false,
                    UiAtlas.icon(UiAtlas.Icon.ENABLED), lines, JournalTextColors.COMPLETED, List.of()));
            curY += h + ROW_GAP;
        } else {
            List<DisplayCondition> conditions = new ArrayList<>(path.conditions());
            conditions.sort(Comparator.comparingInt(cond -> ScenarioBranchCondition.truthOrder(evaluateCondition(cond, eval))));
            for (DisplayCondition cond : conditions) {
                curY = appendConditionRows(font, "path/" + path.index() + "/" + cond.key(), cond, eval, innerX, curY, innerW, 0, 0, false, rows);
            }
        }

        List<TextBlock> extras = new ArrayList<>();
        Component quantity = showQuantity ? JournalTooltipBuilder.describePathQuantity(path.rawPaths()) : null;
        if (quantity != null) {
            var lines = font.split(quantity, Math.max(30, innerW - 13));
            extras.add(new TextBlock(innerX, curY, UiAtlas.TT_STACK, lines, TEXT_COLORS.body()));
            curY += Math.max(10, lines.size() * (font.lineHeight + 1)) + 2;
        }
        curY = layoutExtras(font, path.luckLines(), path.sources(), path.functions(),
                innerX, curY, innerW, extras);

        List<FormattedCharSequence> adv = null;
        if (cachedAdvanced && !path.advancedIds().isEmpty()) {
            String joined = String.join(", ", path.advancedIds().stream()
                    .map(ResourceLocation::toString).toList());
            adv = font.split(Component.literal(joined), innerW);
            curY += adv.size() * (font.lineHeight + 1) + 3;
        }

        UiRect rect = new UiRect(x, y, width, Math.max(36, curY - y + CARD_PAD - 2));
        return new PathCard(rect, path.index(), stripeColor, dividerY, statusBadgeRect, badgeBg, badgeBorder,
                statusLabel, statusColor, statusIcon, rows, extras, adv);
    }

    @Override
    protected boolean readOnlyStop(String id) {
        return id.startsWith("full_tag/");
    }

    private int appendConditionRows(Font font, String key, DisplayCondition cond, EvaluationContext eval,
                                    int x, int y, int width, int depth, int guideX, boolean lastChild,
                                    List<ConditionRow> out) {
        UiIcon icon;
        int textColor;
        if (depth == 0) {
            ConditionTree.Truth truth = evaluateCondition(cond, eval);
            icon = truthIcon(truth);
            textColor = switch (truth) {
                case TRUE -> JournalTextColors.COMPLETED;
                case FALSE -> JournalTextColors.SEVERE;
                case UNKNOWN -> TEXT_COLORS.body();
            };
        } else {
            icon = UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW);
            textColor = TEXT_COLORS.label();
        }

        int textX = x + 13;
        int textW = Math.max(30, width - 13);
        ConditionRow row;

        // 多生物群系 / 多维度 / 多结构在灯箱中完整展开为清爽的圆角流式标签，不截断、不省略
        if (cond.listItems().size() >= 2 && cond.kind().mergeableList()) {
            Component kindHeading = kindHeadingLabel(cond.kind(), cond.listItems().size());
            List<FormattedCharSequence> headLines = font.split(kindHeading, textW);
            int tagY = y + Math.max(10, headLines.size() * (font.lineHeight + 1)) + 3;
            List<TagChip> tags = new ArrayList<>(cond.listItems().size());
            int tagX = textX;
            int tagH = font.lineHeight + 4;
            int maxRight = x + width;
            boolean expanded = expandedConditions.contains(key);
            int shown = expanded ? cond.listItems().size() : Math.min(cond.listItems().size(), LIGHTBOX_CHIP_LIMIT);
            for (Component item : cond.listItems().subList(0, shown)) {
                String text = item.getString();
                int tagW = Math.min(textW, font.width(text) + 10);
                if (tagX > textX && tagX + tagW > maxRight) {
                    tagX = textX;
                    tagY += tagH + 3;
                }
                var rect = new UiRect(tagX, tagY, tagW, tagH);
                var shortText = TextScroll.trimToWidth(font, text, tagW - 8, TextScroll.DEFAULT_ELLIPSIS);
                if (!shortText.equals(text)) {
                    registerHotspot("full_tag/" + key + "/" + tags.size(), rect, UiRichTooltipSpec.of(List.of(item)), null);
                }
                tags.add(new TagChip(rect, shortText, false));
                tagX += tagW + 4;
            }
            if (cond.listItems().size() > LIGHTBOX_CHIP_LIMIT) {
                Component toggle = expanded ? Component.translatable(KEY_PREFIX + "lightbox.collapse")
                        : Component.translatable(KEY_PREFIX + "lightbox.more", cond.listItems().size() - shown);
                String more = toggle.getString();
                int tagW = Math.min(textW, font.width(more) + 10);
                if (tagX > textX && tagX + tagW > maxRight) {
                    tagX = textX;
                    tagY += tagH + 3;
                }
                UiRect moreRect = new UiRect(tagX, tagY, tagW, tagH);
                tags.add(new TagChip(moreRect, more, true));
                registerHotspot("chips_more/" + key, moreRect, UiRichTooltipSpec.of(List.of(toggle)), () -> {
                    if (!expandedConditions.remove(key)) expandedConditions.add(key);
                    invalidateBoard();
                });
            }
            int totalH = (tagY + tagH) - y;
            row = new ConditionRow(x, y, totalH, guideX, depth > 0, lastChild, icon, headLines, textColor, tags);
        } else {
            Component label = cond.kind().mergeableList() && cond.listItems().size() == 1
                    ? Component.translatable(kindSingleKey(cond.kind()), cond.listItems().getFirst().getString())
                    : Component.literal(cond.fullText().getString());
            List<FormattedCharSequence> lines = font.split(label, textW);
            int h = Math.max(10, lines.size() * (font.lineHeight + 1));
            row = new ConditionRow(x, y, h, guideX, depth > 0, lastChild, icon, lines, textColor, List.of());
        }

        out.add(row);
        int curY = y + row.height() + ROW_GAP;
        if (!cond.children().isEmpty() && depth < 4) {
            int childX = x + CHILD_INDENT;
            int childW = Math.max(40, width - CHILD_INDENT);
            int childGuideX = x + 4;
            for (int i = 0; i < cond.children().size(); i++) {
                var child = cond.children().get(i);
                curY = appendConditionRows(font, key + "/" + child.key(), child, eval, childX, curY, childW,
                        depth + 1, childGuideX, i == cond.children().size() - 1, out);
            }
        }
        return curY;
    }

    private int layoutExtras(Font font, List<Component> luckLines, List<Component> sources,
                             List<LootFunctionInfo> functions, int x, int startY, int width,
                             List<TextBlock> out) {
        int curY = startY;
        int textW = Math.max(30, width - 13);
        for (Component luck : luckLines) {
            List<FormattedCharSequence> lines = font.split(Component.literal(luck.getString()), textW);
            out.add(new TextBlock(x, curY, UiAtlas.LUCK_ICON, lines, TEXT_COLORS.accent()));
            curY += Math.max(10, lines.size() * (font.lineHeight + 1)) + 2;
        }
        for (Component source : sources) {
            List<FormattedCharSequence> lines = font.split(Component.literal(source.getString()), textW);
            out.add(new TextBlock(x, curY, UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE), lines, JournalTextColors.COLLECTION));
            curY += Math.max(10, lines.size() * (font.lineHeight + 1)) + 2;
        }
        if (!functions.isEmpty()) {
            curY = appendFunctions(font, functions, x, curY, width, 0, out);
        }
        return curY;
    }

    private int appendFunctions(Font font, List<LootFunctionInfo> chain, int x, int startY,
                                int width, int depth, List<TextBlock> out) {
        List<LootFunctionInfo> visible = AcquisitionPathSimplifier.visibleFunctions(chain);
        int curY = startY;
        int indentX = x + depth * 8;
        int availW = Math.max(30, width - depth * 8 - 13);
        for (LootFunctionInfo fn : visible) {
            List<FormattedCharSequence> lines = font.split(Component.literal(fn.description().getString()), availW);
            out.add(new TextBlock(indentX, curY, UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW),
                    lines, TEXT_COLORS.body()));
            curY += Math.max(10, lines.size() * (font.lineHeight + 1)) + 2;
            if (fn.hasConditions()) {
                for (DisplayCondition cond : AcquisitionPathSimplifier.describeConditions(fn.conditions())) {
                    List<FormattedCharSequence> cLines = font.split(
                            Component.literal(cond.fullText().getString()), Math.max(24, availW - 8));
                    out.add(new TextBlock(indentX + 8, curY, UiAtlas.icon(UiAtlas.Icon.HELP),
                            cLines, TEXT_COLORS.label()));
                    curY += Math.max(10, cLines.size() * (font.lineHeight + 1)) + 2;
                }
            }
            if (!fn.children().isEmpty() && depth < 5) {
                curY = appendFunctions(font, fn.children(), x, curY, width, depth + 1, out);
            }
        }
        return curY;
    }

    @Override
    protected void renderBoard(GuiGraphics graphics, Font font, double localMouseX, double localMouseY,
                               boolean pointerInside, @Nullable String hoveredId, @Nullable String pressedId) {
        if (headerCard == null) {
            return;
        }
        renderHeaderCard(graphics, font, headerCard, hoveredId, pressedId);
        if (commonCard != null) {
            renderCommonCard(graphics, font, commonCard);
        }
        for (PathCard card : pathCards) {
            renderPathCard(graphics, font, card);
        }
    }

    private void renderHeaderCard(GuiGraphics graphics, Font font, HeaderCard card,
                                  @Nullable String hoveredId, @Nullable String pressedId) {
        ScenarioAtlas.CARD_HERO.render(graphics, card.rect());
        int slotX = card.rect().x() + CARD_PAD;
        int slotY = card.rect().y() + CARD_PAD;
        JournalPalette.drawSlot(graphics, slotX, slotY, 28, false);
        UiRenderLayers.item(graphics, new UiRect(slotX + 2, slotY + 2, 24, 24), local -> {
            local.pose().pushPose();
            try {
                local.pose().translate(slotX + 2, slotY + 2, 0);
                local.pose().scale(1.5f, 1.5f, 1.0f);
                local.renderItem(card.stack(), 0, 0);
                local.renderItemDecorations(font, card.stack(), 0, 0, "");
            } finally {
                local.pose().popPose();
            }
        });

        int textX = slotX + 28 + 8;
        int curY = slotY;
        for (var line : card.title()) {
            graphics.drawString(font, line, textX, curY, JournalTextColors.NAME, false);
            curY += font.lineHeight + 1;
        }
        curY += 2;
        for (FormattedCharSequence line : card.variants()) {
            graphics.drawString(font, line, textX, curY, TEXT_COLORS.label(), false);
            curY += font.lineHeight + 1;
        }

        for (StatPill pill : card.pills()) {
            ScenarioAtlas.CARD.render(graphics, pill.rect());
            int cx = pill.rect().x() + 5;
            if (pill.icon() != null) {
                pill.icon().render(graphics, cx, pill.rect().y() + (pill.rect().height() - pill.icon().height()) / 2);
                cx += pill.icon().width() + 3;
            }
            int lineY = pill.rect().y() + 3;
            for (var line : pill.lines()) {
                graphics.drawString(font, line, cx, lineY, pill.color(), false);
                lineY += font.lineHeight + 1;
            }
        }

        if (card.noteBoxRect() != null && !card.notes().isEmpty()) {
            UiRect nb = card.noteBoxRect();
            UiPixelShapes.drawTagChip(graphics, nb, JournalPalette.NOTE_BANNER_BG, JournalPalette.NOTE_BANNER_BORDER);
            card.noteIcon().render(graphics, nb.x() + 5, nb.y() + 4);
            int noteY = nb.y() + 4;
            for (FormattedCharSequence line : card.notes()) {
                graphics.drawString(font, line, nb.x() + 18, noteY, TEXT_COLORS.label(), false);
                noteY += font.lineHeight + 2;
            }
        }

        for (ActionButton btn : actionButtons) {
            boolean hovered = btn.id().equals(hoveredId);
            boolean pressed = btn.id().equals(pressedId);
            UiNineSlice slice = btn.primary()
                    ? (hovered ? UiAtlas.SECTION_PILL_AVAILABLE : UiAtlas.STAT_PILL)
                    : (hovered ? ScenarioAtlas.CARD_HOVER : ScenarioAtlas.CARD);
            slice.render(graphics, btn.rect());
            if (pressed) {
                graphics.fill(btn.rect().x() + 2, btn.rect().y() + 2, btn.rect().right() - 2, btn.rect().bottom() - 2,
                        JournalPalette.CARD_HOVER);
            }
            int cx = btn.rect().x() + 5;
            if (btn.icon() != null) {
                btn.icon().render(graphics, cx, btn.rect().y() + (btn.rect().height() - btn.icon().height()) / 2);
                cx += btn.icon().width() + 3;
            }
            int color = btn.primary() ? JournalTextColors.COMPLETED : TEXT_COLORS.title();
            graphics.drawString(font, btn.label(), cx,
                    btn.rect().y() + (btn.rect().height() - font.lineHeight + 1) / 2,
                    color, false);
        }
    }

    private void renderCommonCard(GuiGraphics graphics, Font font, CommonCard card) {
        UiAtlas.STAT_PILL_SUBTLE.render(graphics, card.rect());
        int innerX = card.rect().x() + CARD_PAD;
        int headY = card.rect().y() + CARD_PAD;
        graphics.drawString(font, card.heading(), innerX, headY, TEXT_COLORS.title(), false);
        graphics.fill(innerX, card.dividerY(), card.rect().right() - CARD_PAD,
                card.dividerY() + 1, JournalPalette.SEPARATOR);
        for (ConditionRow row : card.conditions()) {
            renderConditionRow(graphics, font, row);
        }
        for (TextBlock block : card.extras()) {
            renderTextBlock(graphics, font, block);
        }
        renderAdvancedIds(graphics, font, card.advancedIds(), innerX, card.rect().bottom() - CARD_PAD);
    }

    private void renderPathCard(GuiGraphics graphics, Font font, PathCard card) {
        ScenarioAtlas.CARD.render(graphics, card.rect());
        UiRect cardBounds = card.rect();
        UiRect stripeArea = new UiRect(cardBounds.x() + 1, cardBounds.y() + 3,
                Math.max(0, cardBounds.width() - 1), Math.max(0, cardBounds.height() - 6));
        UiPixelShapes.drawAccentStripe(graphics, stripeArea, ACCENT_STRIPE_W, card.stripeColor());

        int innerX = card.rect().x() + ACCENT_STRIPE_W + CARD_PAD;
        int titleY = card.statusBadgeRect().y() + (card.statusBadgeRect().height() - font.lineHeight + 1) / 2;
        Component title = Component.translatable(KEY_PREFIX + "acquisition_path", card.index());
        graphics.drawString(font, title, innerX, titleY, TEXT_COLORS.title(), false);

        UiRect badge = card.statusBadgeRect();
        UiPixelShapes.drawTagChip(graphics, badge, card.badgeBg(), card.badgeBorder());
        card.statusIcon().render(graphics, badge.x() + 4, badge.y() + (badge.height() - 10) / 2);
        graphics.drawString(font, card.statusLabel(), badge.x() + 17,
                badge.y() + (badge.height() - font.lineHeight + 1) / 2, card.statusColor(), false);

        graphics.fill(innerX, card.dividerY(), card.rect().right() - CARD_PAD,
                card.dividerY() + 1, JournalPalette.SEPARATOR);

        for (ConditionRow row : card.conditions()) {
            renderConditionRow(graphics, font, row);
        }
        for (TextBlock block : card.extras()) {
            renderTextBlock(graphics, font, block);
        }
        renderAdvancedIds(graphics, font, card.advancedIds(), innerX, card.rect().bottom() - CARD_PAD);
    }

    private static void renderConditionRow(GuiGraphics graphics, Font font, ConditionRow row) {
        if (row.hasGuide()) {
            int midY = row.y() + font.lineHeight / 2;
            int endY = row.lastChild() ? midY + 1 : row.y() + row.height() + ROW_GAP;
            graphics.fill(row.guideX(), row.y() - ROW_GAP, row.guideX() + 1, endY, JournalPalette.TREE_GUIDE);
            graphics.fill(row.guideX(), midY, row.x() - 2, midY + 1, JournalPalette.TREE_GUIDE);
        }
        row.statusIcon().render(graphics, row.x(), row.y() + (font.lineHeight - 10) / 2);
        int ty = row.y();
        for (FormattedCharSequence line : row.lines()) {
            graphics.drawString(font, line, row.x() + 13, ty, row.textColor(), false);
            ty += font.lineHeight + 1;
        }
        for (TagChip tag : row.tags()) {
            UiRect r = tag.rect();
            UiPixelShapes.drawTagChip(graphics, r, tag.action() ? JournalPalette.NOTE_BANNER_BG : JournalPalette.CHIP_BG,
                    tag.action() ? JournalPalette.BORDER_WARM : JournalPalette.CHIP_BORDER);
            graphics.drawString(font, tag.text(), r.x() + 5,
                    r.y() + (r.height() - font.lineHeight + 1) / 2,
                    TEXT_COLORS.body(), false);
        }
    }

    private static void renderTextBlock(GuiGraphics graphics, Font font, TextBlock block) {
        if (block.icon() != null) {
            block.icon().render(graphics, block.x(), block.y() + (font.lineHeight - 10) / 2);
        }
        int ty = block.y();
        int tx = block.x() + (block.icon() != null ? 13 : 0);
        for (FormattedCharSequence line : block.lines()) {
            graphics.drawString(font, line, tx, ty, block.color(), false);
            ty += font.lineHeight + 1;
        }
    }

    private static void renderAdvancedIds(GuiGraphics graphics, Font font,
                                          @Nullable List<FormattedCharSequence> lines, int x, int bottomY) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        int y = bottomY - lines.size() * (font.lineHeight + 1);
        for (FormattedCharSequence line : lines) {
            graphics.drawString(font, line, x, y, TEXT_COLORS.hint(), false);
            y += font.lineHeight + 1;
        }
    }

    private record EvaluationContext(@Nullable SimulationInput input, @Nullable Selection world) {
    }

    private static EvaluationContext buildEvaluationContext(@Nullable ScenarioTableSnapshot snapshot) {
        if (snapshot == null || snapshot.descriptor().options() == null) {
            return new EvaluationContext(null, null);
        }
        SimulationOptions options = snapshot.descriptor().options();
        var choice = snapshot.choice();
        var effective = options.controls().resolve(choice.conditions(), choice.disabledMods(), choice.params());
        if (effective.isEmpty()) {
            return new EvaluationContext(null, null);
        }
        SimulationInput input = new SimulationInput(
                effective.get().enabledConditions(), effective.get().disabledMods(),
                choice.params(), choice.environment());
        return new EvaluationContext(input, options.worldSelection(input));
    }

    private static ConditionTree.Truth evaluateCondition(DisplayCondition cond, EvaluationContext eval) {
        if (eval.input() == null || eval.world() == null || cond.sources().isEmpty()) {
            return ConditionTree.Truth.UNKNOWN;
        }
        boolean anyTrue = false;
        boolean anyUnknown = false;
        for (ConditionPresentation source : cond.sources()) {
            if (source instanceof LootConditionInfo info) {
                ConditionTree.Truth truth = ScenarioConditionEvaluator.evaluate(info, eval.input(), eval.world(), JournalClientConnection.scenario().conditionRegistries());
                if (truth == ConditionTree.Truth.TRUE) {
                    anyTrue = true;
                } else if (truth == ConditionTree.Truth.UNKNOWN) {
                    anyUnknown = true;
                }
            } else {
                anyUnknown = true;
            }
        }
        if (anyTrue) return ConditionTree.Truth.TRUE;
        return anyUnknown ? ConditionTree.Truth.UNKNOWN : ConditionTree.Truth.FALSE;
    }

    private static ConditionTree.Truth evaluatePath(DisplayPath path, EvaluationContext eval) {
        if (eval.input() == null || eval.world() == null || path.rawPaths().isEmpty()) {
            return ConditionTree.Truth.UNKNOWN;
        }
        boolean anyTrue = false;
        boolean anyUnknown = false;
        for (LootAcquisitionPath raw : path.rawPaths()) {
            ConditionTree.Truth single = evaluateRawPath(raw, eval.input(), eval.world());
            if (single == ConditionTree.Truth.TRUE) {
                anyTrue = true;
            } else if (single == ConditionTree.Truth.UNKNOWN) {
                anyUnknown = true;
            }
        }
        if (anyTrue) return ConditionTree.Truth.TRUE;
        return anyUnknown ? ConditionTree.Truth.UNKNOWN : ConditionTree.Truth.FALSE;
    }

    private static ConditionTree.Truth evaluateRawPath(LootAcquisitionPath raw, SimulationInput input, Selection world) {
        boolean anyUnknown = false;
        for (LootConditionInfo cond : raw.inheritedConditions()) {
            ConditionTree.Truth t = ScenarioConditionEvaluator.evaluate(cond, input, world, JournalClientConnection.scenario().conditionRegistries());
            if (t == ConditionTree.Truth.FALSE) return ConditionTree.Truth.FALSE;
            if (t == ConditionTree.Truth.UNKNOWN) anyUnknown = true;
        }
        for (LootConditionInfo cond : raw.entryConditions()) {
            ConditionTree.Truth t = ScenarioConditionEvaluator.evaluate(cond, input, world, JournalClientConnection.scenario().conditionRegistries());
            if (t == ConditionTree.Truth.FALSE) return ConditionTree.Truth.FALSE;
            if (t == ConditionTree.Truth.UNKNOWN) anyUnknown = true;
        }
        return anyUnknown ? ConditionTree.Truth.UNKNOWN : ConditionTree.Truth.TRUE;
    }

    private static UiIcon truthIcon(ConditionTree.Truth truth) {
        return switch (truth) {
            case TRUE -> UiAtlas.icon(UiAtlas.Icon.ENABLED);
            case FALSE -> UiAtlas.STATUS_BLOCKED;
            case UNKNOWN -> UiAtlas.icon(UiAtlas.Icon.HELP);
        };
    }

    private static Component kindHeadingLabel(ConditionKind kind, int count) {
        return switch (kind) {
            case DIMENSION -> Component.translatable(KEY_PREFIX + "lightbox.list_dimensions", count);
            case BIOME -> Component.translatable(KEY_PREFIX + "lightbox.list_biomes", count);
            case STRUCTURE -> Component.translatable(KEY_PREFIX + "lightbox.list_structures", count);
            default -> Component.literal(Integer.toString(count));
        };
    }

    private static String kindSingleKey(ConditionKind kind) {
        return switch (kind) {
            case DIMENSION -> KEY_PREFIX + "condition.location_check_dimension";
            case BIOME -> KEY_PREFIX + "condition.location_check_biomes";
            case STRUCTURE -> KEY_PREFIX + "condition.location_check_structures";
            default -> KEY_PREFIX + "condition.unknown";
        };
    }

    private static int shortestColumn(int[] bottoms) {
        int best = 0;
        for (int i = 1; i < bottoms.length; i++) {
            if (bottoms[i] < bottoms[best]) {
                best = i;
            }
        }
        return best;
    }
}
