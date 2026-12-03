package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel.TooltipData;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.ConditionKind;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.DisplayCondition;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.DisplayPath;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.SimplifiedPaths;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalItemDetailAppender;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.ScenarioAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import com.meteorite.unsuspiciousblock.platform.Services;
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
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int PAD = 8;
    private static final int SECTION_GAP = 8;
    private static final int CARD_GAP = 8;
    private static final int CARD_PAD = 7;
    private static final int ACCENT_STRIPE_W = 3;
    private static final int TAG_BG = 0x26A87E42;
    private static final int TAG_BORDER = 0x558B6914;
    private static final int STRIPE_MET = 0xFF4F8E42;
    private static final int STRIPE_UNMET = 0xFFB8523B;
    private static final int STRIPE_NEUTRAL = 0xFFA67C42;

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
    private final List<PathCard> pathCards = new ArrayList<>();
    private final List<ActionButton> actionButtons = new ArrayList<>();

    private record ActionButton(String id, UiRect rect, Component label, @Nullable UiIcon icon,
                                boolean primary, UiAction action) {
    }

    private record StatPill(UiRect rect, @Nullable UiIcon icon, Component text, int color) {
    }

    private record HeaderCard(UiRect rect, ItemStack stack, Component title,
                              List<FormattedCharSequence> variants,
                              List<StatPill> pills,
                              List<FormattedCharSequence> notes) {
    }

    private record ConditionRow(int x, int y, int height, UiIcon statusIcon,
                                List<FormattedCharSequence> lines, int textColor,
                                List<TagChip> tags) {
    }

    private record TagChip(UiRect rect, String text) {
    }

    private record TextBlock(int x, int y, @Nullable UiIcon icon,
                             List<FormattedCharSequence> lines, int color) {
    }

    private record CommonCard(UiRect rect, Component heading,
                              List<ConditionRow> conditions,
                              List<TextBlock> extras,
                              @Nullable List<FormattedCharSequence> advancedIds) {
    }

    private record PathCard(UiRect rect, int index, int stripeColor, Component statusLabel, int statusColor,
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
        boolean adv = JournalTooltipSpec.showAdvancedIds();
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
        cachedAdvanced = JournalTooltipSpec.showAdvancedIds();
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
        SimplifiedPaths simplified = AcquisitionPathSimplifier.simplify(cachedData.acquisitionPaths(), false);

        // 1. 顶部物品档案头 + 操作按钮
        headerCard = layoutHeaderCard(font, cachedData, originX, cursorY, boardW);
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
        List<DisplayPath> paths = simplified.paths();
        if (!paths.isEmpty()) {
            int columns = paths.size() > 1 && boardW >= 420 ? 2 : 1;
            int colW = (boardW - CARD_GAP * (columns - 1)) / columns;
            int[] colBottoms = new int[columns];
            Arrays.fill(colBottoms, cursorY);
            for (DisplayPath path : paths) {
                int targetCol = shortestColumn(colBottoms);
                int cardX = originX + targetCol * (colW + CARD_GAP);
                int cardY = colBottoms[targetCol];
                PathCard card = layoutPathCard(font, path, eval, cardX, cardY, colW);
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

    private HeaderCard layoutHeaderCard(Font font, ItemGridPanel.TooltipData data, int x, int y, int width) {
        int innerX = x + CARD_PAD;
        int innerY = y + CARD_PAD;
        int slotSize = 28;

        // 右上角动作按钮组
        int btnCursorX = x + width - CARD_PAD;
        if (onRecommend != null && (!data.adjustmentHints().isEmpty() || data.probability() instanceof Probability.Excluded)) {
            Component label = ScenarioSession.text("recommend.title");
            int btnW = font.width(label) + 22;
            btnCursorX -= btnW;
            UiRect btnRect = new UiRect(btnCursorX, innerY, btnW, 16);
            actionButtons.add(new ActionButton("item_recommend", btnRect, label,
                    UiAtlas.icon(UiAtlas.Icon.RECOMMEND), true, onRecommend));
            registerHotspot("item_recommend", btnRect,
                    JournalTooltipSpec.of(List.of(ScenarioSession.text("recommend.branch_tooltip")
                            .copy().withStyle(TooltipBuilder.LABEL))),
                    onRecommend);
            btnCursorX -= 4;
        }
        if (onLocateInGrid != null) {
            Component label = Component.translatable(KEY_PREFIX + "lightbox.locate_grid");
            int btnW = font.width(label) + 12;
            btnCursorX -= btnW;
            UiRect btnRect = new UiRect(btnCursorX, innerY, btnW, 16);
            actionButtons.add(new ActionButton("item_locate", btnRect, label, null, false, onLocateInGrid));
            registerHotspot("item_locate", btnRect, null, onLocateInGrid);
            btnCursorX -= 4;
        }
        if (onBackToConditions != null) {
            Component label = Component.translatable(KEY_PREFIX + "lightbox.back_conditions");
            int btnW = font.width(label) + 20;
            btnCursorX -= btnW;
            UiRect btnRect = new UiRect(btnCursorX, innerY, btnW, 16);
            actionButtons.add(new ActionButton("item_back_cond", btnRect, label,
                    UiAtlas.icon(UiAtlas.Icon.BACK), false, onBackToConditions));
            registerHotspot("item_back_cond", btnRect, null, onBackToConditions);
            btnCursorX -= 4;
        }

        int textX = innerX + slotSize + 8;
        int titleMaxW = Math.max(60, btnCursorX - textX);
        Component rawTitle = data.displayName() != null ? data.displayName() : data.stack().getHoverName();
        Component title = Component.literal(ScenarioLabel.clipWithEllipsis(font, rawTitle.getString(), titleMaxW));

        int curY = innerY + font.lineHeight + 3;
        List<Component> rawVariants = new ArrayList<>();
        JournalItemDetailAppender.append(rawVariants, data.stack());
        List<FormattedCharSequence> variantLines = new ArrayList<>();
        int fullTextW = Math.max(80, width - CARD_PAD * 2 - slotSize - 8);
        for (Component v : rawVariants) {
            variantLines.addAll(font.split(Component.literal(v.getString()), fullTextW));
        }
        curY += variantLines.size() * (font.lineHeight + 1);
        if (!variantLines.isEmpty()) {
            curY += 2;
        }

        // 顶部统计指标药丸（羊皮纸配色）
        List<StatPill> pills = new ArrayList<>();
        int pillX = textX;
        int pillY = Math.max(curY, innerY + 14);
        int maxPillRight = x + width - CARD_PAD;
        int pillH = 14;

        List<StatEntry> statEntries = collectHeaderStats(data);
        for (StatEntry stat : statEntries) {
            int iconW = stat.icon() == null ? 0 : stat.icon().width() + 3;
            int pillW = 8 + iconW + font.width(stat.text());
            if (pillX > textX && pillX + pillW > maxPillRight) {
                pillX = textX;
                pillY += pillH + 3;
            }
            pills.add(new StatPill(new UiRect(pillX, pillY, pillW, pillH), stat.icon(), stat.text(), stat.color()));
            pillX += pillW + 4;
        }
        int afterPillsY = pills.isEmpty() ? curY : pillY + pillH + 4;
        int bottomY = Math.max(innerY + slotSize + 2, afterPillsY);

        // 概率/来源附注
        List<FormattedCharSequence> notes = new ArrayList<>();
        JournalTooltipSpec.Builder probNotes = JournalTooltipSpec.builder();
        if (data.probability() != null) {
            JournalProbability.appendDetails(probNotes, data.probability());
        }
        for (Component noteLine : probNotes.build().lines()) {
            notes.addAll(font.split(Component.literal(noteLine.getString()), width - CARD_PAD * 2));
        }
        if (!notes.isEmpty()) {
            bottomY += 2 + notes.size() * (font.lineHeight + 1);
        }

        UiRect rect = new UiRect(x, y, width, bottomY - y + CARD_PAD);
        return new HeaderCard(rect, data.stack(), title, variantLines, pills, notes);
    }

    private record StatEntry(@Nullable UiIcon icon, Component text, int color) {
    }

    private static List<StatEntry> collectHeaderStats(ItemGridPanel.TooltipData data) {
        List<StatEntry> entries = new ArrayList<>();
        if (data.probability() != null) {
            entries.add(new StatEntry(UiAtlas.CHANCE_DICE,
                    JournalProbability.card(data.probability()),
                    JournalProbability.color(data.probability())));
        }
        if (data.count() >= 0) {
            entries.add(new StatEntry(null,
                    Component.translatable(KEY_PREFIX + "acquired_value", data.count()),
                    data.count() > 0 ? JournalTextColors.COMPLETED : UiTextScheme.PARCHMENT.label()));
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
                case MIXED, NONE -> UiTextScheme.PARCHMENT.accent();
            };
            entries.add(new StatEntry(UiAtlas.LUCK_ICON, luckLabel, luckColor));
        }
        Set<String> sources = new LinkedHashSet<>();
        for (LootAcquisitionPath path : data.acquisitionPaths()) {
            if (path.inlineSource() != null) {
                sources.add(Services.PLATFORM.getModDisplayName(path.inlineSource()));
            }
        }
        for (String mod : sources) {
            entries.add(new StatEntry(UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE),
                    Component.literal(mod), JournalTextColors.COLLECTION));
        }
        return entries;
    }

    private CommonCard layoutCommonCard(Font font, SimplifiedPaths simplified, EvaluationContext eval,
                                        int x, int y, int width) {
        int innerX = x + CARD_PAD;
        int innerW = width - CARD_PAD * 2;
        int curY = y + CARD_PAD;
        Component heading = Component.translatable(KEY_PREFIX + "common_conditions_header");
        curY += font.lineHeight + 5;

        List<ConditionRow> rows = new ArrayList<>();
        for (DisplayCondition cond : simplified.commonConditions()) {
            ConditionRow row = layoutConditionRow(font, cond, eval, innerX, curY, innerW);
            rows.add(row);
            curY += row.height() + 3;
        }
        List<TextBlock> extras = new ArrayList<>();
        curY = layoutExtras(font, simplified.commonLuck(), simplified.commonSources(),
                simplified.commonFunctions(), innerX, curY, innerW, extras);

        List<FormattedCharSequence> adv = null;
        if (cachedAdvanced && !simplified.commonAdvancedIds().isEmpty()) {
            String joined = String.join(", ", simplified.commonAdvancedIds().stream()
                    .map(ResourceLocation::toString).toList());
            adv = font.split(Component.literal(joined), innerW);
            curY += adv.size() * (font.lineHeight + 1) + 2;
        }
        UiRect rect = new UiRect(x, y, width, Math.max(24, curY - y + CARD_PAD - 2));
        return new CommonCard(rect, heading, rows, extras, adv);
    }

    private PathCard layoutPathCard(Font font, DisplayPath path, EvaluationContext eval,
                                    int x, int y, int width) {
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
            case UNKNOWN -> UiTextScheme.PARCHMENT.label();
        };
        UiIcon statusIcon = truthIcon(pathTruth);
        Component statusLabel = ScenarioSession.text(switch (pathTruth) {
            case TRUE -> "branch.met";
            case FALSE -> "branch.unmet";
            case UNKNOWN -> "branch.uncertain";
        });

        curY += font.lineHeight + 6;
        List<ConditionRow> rows = new ArrayList<>();
        if (path.conditions().isEmpty() && path.luckLines().isEmpty()
                && path.sources().isEmpty() && path.functions().isEmpty()) {
            List<FormattedCharSequence> lines = font.split(
                    Component.translatable(KEY_PREFIX + "acquisition_path_unconditional"), innerW - 14);
            rows.add(new ConditionRow(innerX, curY, Math.max(font.lineHeight, 10),
                    UiAtlas.icon(UiAtlas.Icon.ENABLED), lines, JournalTextColors.COMPLETED, List.of()));
            curY += Math.max(font.lineHeight, 10) + 3;
        } else {
            for (DisplayCondition cond : path.conditions()) {
                ConditionRow row = layoutConditionRow(font, cond, eval, innerX, curY, innerW);
                rows.add(row);
                curY += row.height() + 3;
            }
        }

        List<TextBlock> extras = new ArrayList<>();
        curY = layoutExtras(font, path.luckLines(), path.sources(), path.functions(),
                innerX, curY, innerW, extras);

        List<FormattedCharSequence> adv = null;
        if (cachedAdvanced && !path.advancedIds().isEmpty()) {
            String joined = String.join(", ", path.advancedIds().stream()
                    .map(ResourceLocation::toString).toList());
            adv = font.split(Component.literal(joined), innerW);
            curY += adv.size() * (font.lineHeight + 1) + 2;
        }

        UiRect rect = new UiRect(x, y, width, Math.max(32, curY - y + CARD_PAD - 2));
        return new PathCard(rect, path.index(), stripeColor, statusLabel, statusColor, statusIcon,
                rows, extras, adv);
    }

    private ConditionRow layoutConditionRow(Font font, DisplayCondition cond, EvaluationContext eval,
                                            int x, int y, int width) {
        ConditionTree.Truth truth = evaluateCondition(cond, eval);
        UiIcon icon = truthIcon(truth);
        int textColor = switch (truth) {
            case TRUE -> JournalTextColors.COMPLETED;
            case FALSE -> JournalTextColors.SEVERE;
            case UNKNOWN -> UiTextScheme.PARCHMENT.body();
        };

        int textX = x + 13;
        int textW = Math.max(30, width - 13);

        // 多生物群系 / 多维度 / 多结构在灯箱中完整展开为清爽的流式小标签，不截断、不省略
        if (cond.listItems().size() >= 2 && cond.kind().mergeableList()) {
            Component kindHeading = kindHeadingLabel(cond.kind(), cond.listItems().size());
            List<FormattedCharSequence> headLines = font.split(kindHeading, textW);
            int curY = y + Math.max(10, headLines.size() * (font.lineHeight + 1)) + 3;
            List<TagChip> tags = new ArrayList<>(cond.listItems().size());
            int tagX = textX;
            int tagH = font.lineHeight + 4;
            int maxRight = x + width;
            for (Component item : cond.listItems()) {
                String text = item.getString();
                int tagW = Math.min(textW, font.width(text) + 8);
                if (tagX > textX && tagX + tagW > maxRight) {
                    tagX = textX;
                    curY += tagH + 2;
                }
                tags.add(new TagChip(new UiRect(tagX, curY, tagW, tagH),
                        ScenarioLabel.clipWithEllipsis(font, text, tagW - 6)));
                tagX += tagW + 3;
            }
            int totalH = (curY + tagH) - y;
            return new ConditionRow(x, y, totalH, icon, headLines, textColor, tags);
        }

        Component label = cond.kind().mergeableList() && cond.listItems().size() == 1
                ? Component.translatable(kindSingleKey(cond.kind()), cond.listItems().getFirst().getString())
                : Component.literal(cond.fullText().getString());
        List<FormattedCharSequence> lines = font.split(label, textW);
        int h = Math.max(10, lines.size() * (font.lineHeight + 1));
        return new ConditionRow(x, y, h, icon, lines, textColor, List.of());
    }

    private int layoutExtras(Font font, List<Component> luckLines, List<Component> sources,
                             List<LootFunctionInfo> functions, int x, int startY, int width,
                             List<TextBlock> out) {
        int curY = startY;
        int textW = Math.max(30, width - 13);
        for (Component luck : luckLines) {
            List<FormattedCharSequence> lines = font.split(Component.literal(luck.getString()), textW);
            out.add(new TextBlock(x, curY, UiAtlas.LUCK_ICON, lines, UiTextScheme.PARCHMENT.accent()));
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
        List<LootFunctionInfo> visible = AcquisitionPathSimplifier.visibleFunctions(chain, false);
        int curY = startY;
        int indentX = x + depth * 8;
        int availW = Math.max(30, width - depth * 8 - 13);
        for (LootFunctionInfo fn : visible) {
            List<FormattedCharSequence> lines = font.split(Component.literal(fn.description().getString()), availW);
            out.add(new TextBlock(indentX, curY, UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW),
                    lines, UiTextScheme.PARCHMENT.body()));
            curY += Math.max(10, lines.size() * (font.lineHeight + 1)) + 2;
            if (fn.hasConditions()) {
                for (DisplayCondition cond : AcquisitionPathSimplifier.describeConditions(fn.conditions())) {
                    List<FormattedCharSequence> cLines = font.split(
                            Component.literal(cond.fullText().getString()), Math.max(24, availW - 8));
                    out.add(new TextBlock(indentX + 8, curY, UiAtlas.icon(UiAtlas.Icon.HELP),
                            cLines, UiTextScheme.PARCHMENT.label()));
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
        ScenarioAtlas.CARD.render(graphics, card.rect());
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
        graphics.drawString(font, card.title(), textX, curY, JournalTextColors.NAME, false);
        curY += font.lineHeight + 3;
        for (FormattedCharSequence line : card.variants()) {
            graphics.drawString(font, line, textX, curY, UiTextScheme.PARCHMENT.label(), false);
            curY += font.lineHeight + 1;
        }

        for (StatPill pill : card.pills()) {
            JournalPalette.drawStatPill(graphics, pill.rect().x(), pill.rect().y(),
                    pill.rect().width(), pill.rect().height(), true);
            int cx = pill.rect().x() + 4;
            if (pill.icon() != null) {
                pill.icon().render(graphics, cx, pill.rect().y() + (pill.rect().height() - pill.icon().height()) / 2);
                cx += pill.icon().width() + 3;
            }
            graphics.drawString(font, pill.text(), cx, pill.rect().y() + (pill.rect().height() - font.lineHeight) / 2,
                    pill.color(), false);
        }

        if (!card.notes().isEmpty()) {
            int noteY = card.rect().bottom() - CARD_PAD - card.notes().size() * (font.lineHeight + 1);
            for (FormattedCharSequence line : card.notes()) {
                graphics.drawString(font, line, card.rect().x() + CARD_PAD, noteY, UiTextScheme.PARCHMENT.label(), false);
                noteY += font.lineHeight + 1;
            }
        }

        for (ActionButton btn : actionButtons) {
            boolean hovered = btn.id().equals(hoveredId);
            boolean pressed = btn.id().equals(pressedId);
            UiNineSlice slice = btn.primary()
                    ? (hovered ? UiAtlas.SECTION_PILL_AVAILABLE : UiAtlas.STAT_PILL)
                    : (hovered ? UiAtlas.STAT_PILL : UiAtlas.STAT_PILL_SUBTLE);
            slice.render(graphics, btn.rect());
            if (pressed) {
                graphics.fill(btn.rect().x() + 1, btn.rect().y() + 1, btn.rect().right() - 1, btn.rect().bottom() - 1,
                        JournalPalette.CARD_HOVER);
            }
            int cx = btn.rect().x() + 5;
            if (btn.icon() != null) {
                btn.icon().render(graphics, cx, btn.rect().y() + (btn.rect().height() - btn.icon().height()) / 2);
                cx += btn.icon().width() + 3;
            }
            int color = btn.primary() ? JournalTextColors.COMPLETED : UiTextScheme.PARCHMENT.title();
            graphics.drawString(font, btn.label(), cx, btn.rect().y() + (btn.rect().height() - font.lineHeight) / 2,
                    color, false);
        }
    }

    private void renderCommonCard(GuiGraphics graphics, Font font, CommonCard card) {
        UiAtlas.STAT_PILL_SUBTLE.render(graphics, card.rect());
        int innerX = card.rect().x() + CARD_PAD;
        int headY = card.rect().y() + CARD_PAD;
        graphics.drawString(font, card.heading(), innerX, headY, UiTextScheme.PARCHMENT.title(), false);
        graphics.fill(innerX, headY + font.lineHeight + 2, card.rect().right() - CARD_PAD,
                headY + font.lineHeight + 3, JournalPalette.SEPARATOR);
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
        graphics.fill(card.rect().x() + 1, card.rect().y() + 2,
                card.rect().x() + 1 + ACCENT_STRIPE_W, card.rect().bottom() - 2, card.stripeColor());

        int innerX = card.rect().x() + ACCENT_STRIPE_W + CARD_PAD;
        int headY = card.rect().y() + CARD_PAD;
        Component title = Component.translatable(KEY_PREFIX + "acquisition_path", card.index());
        graphics.drawString(font, title, innerX, headY, UiTextScheme.PARCHMENT.title(), false);

        int statusW = font.width(card.statusLabel());
        int statusX = card.rect().right() - CARD_PAD - statusW;
        card.statusIcon().render(graphics, statusX - 13, headY + (font.lineHeight - 10) / 2);
        graphics.drawString(font, card.statusLabel(), statusX, headY, card.statusColor(), false);
        graphics.fill(innerX, headY + font.lineHeight + 2, card.rect().right() - CARD_PAD,
                headY + font.lineHeight + 3, JournalPalette.SEPARATOR);

        for (ConditionRow row : card.conditions()) {
            renderConditionRow(graphics, font, row);
        }
        for (TextBlock block : card.extras()) {
            renderTextBlock(graphics, font, block);
        }
        renderAdvancedIds(graphics, font, card.advancedIds(), innerX, card.rect().bottom() - CARD_PAD);
    }

    private static void renderConditionRow(GuiGraphics graphics, Font font, ConditionRow row) {
        row.statusIcon().render(graphics, row.x(), row.y());
        int ty = row.y();
        for (FormattedCharSequence line : row.lines()) {
            graphics.drawString(font, line, row.x() + 13, ty, row.textColor(), false);
            ty += font.lineHeight + 1;
        }
        for (TagChip tag : row.tags()) {
            UiRect r = tag.rect();
            graphics.fill(r.x(), r.y(), r.right(), r.bottom(), TAG_BG);
            graphics.fill(r.x(), r.y(), r.right(), r.y() + 1, TAG_BORDER);
            graphics.fill(r.x(), r.bottom() - 1, r.right(), r.bottom(), TAG_BORDER);
            graphics.fill(r.x(), r.y(), r.x() + 1, r.bottom(), TAG_BORDER);
            graphics.fill(r.right() - 1, r.y(), r.right(), r.bottom(), TAG_BORDER);
            graphics.drawString(font, tag.text(), r.x() + 4, r.y() + 2, UiTextScheme.PARCHMENT.body(), false);
        }
    }

    private static void renderTextBlock(GuiGraphics graphics, Font font, TextBlock block) {
        if (block.icon() != null) {
            block.icon().render(graphics, block.x(), block.y());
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
            graphics.drawString(font, line, x, y, UiTextScheme.PARCHMENT.hint(), false);
            y += font.lineHeight + 1;
        }
    }

    private record EvaluationContext(@Nullable SimulationInput input, @Nullable Selection world) {
    }

    private static EvaluationContext buildEvaluationContext(@Nullable ScenarioTableSnapshot snapshot) {
        if (snapshot == null || snapshot.structure().options() == null) {
            return new EvaluationContext(null, null);
        }
        SimulationOptions options = snapshot.structure().options();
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
                ConditionTree.Truth truth = ScenarioConditionEvaluator.evaluate(info, eval.input(), eval.world());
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
            ConditionTree.Truth t = ScenarioConditionEvaluator.evaluate(cond, input, world);
            if (t == ConditionTree.Truth.FALSE) return ConditionTree.Truth.FALSE;
            if (t == ConditionTree.Truth.UNKNOWN) anyUnknown = true;
        }
        for (LootConditionInfo cond : raw.entryConditions()) {
            ConditionTree.Truth t = ScenarioConditionEvaluator.evaluate(cond, input, world);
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
