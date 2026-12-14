package com.meteorite.unsuspiciousblock.client.ui.support;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

import java.util.Locale;

/**
 * 考古笔记搜索查询解析器。
 * <p>
 * 支持的前缀：
 * <ul>
 *   <li>无前缀 — 按地点与已发现物品联合搜索</li>
 *   <li>{@code @} — 按命名空间/模组来源搜索战利品表</li>
 *   <li>{@code %} — 按战利品表类型搜索（如 {@code %archaeology} 匹配 {@code minecraft:archaeology}）</li>
 *   <li>{@code $} — 按物品名称搜索（{@code $#} 开头则按物品标签搜索）</li>
 * </ul>
 */
public final class JournalSearchQuery {

    /** 无前缀输入的锁定范围，显式前缀优先。 */
    public enum Range {
        COMBINED(Mode.COMBINED), TABLE(Mode.TABLE_NAME), ITEM(Mode.ITEM_NAME);

        private final Mode mode;

        Range(Mode mode) {
            this.mode = mode;
        }

        /** 按工具栏的可见顺序循环。 */
        public Range next() {
            return switch (this) {
                case COMBINED -> TABLE;
                case TABLE -> ITEM;
                case ITEM -> COMBINED;
            };
        }
    }

    /** 解析前缀后的实际查询模式。 */
    public enum Mode {
        COMBINED(""),
        TABLE_NAME(""),
        NAMESPACE("@"),      // @ 前缀：按命名空间搜索战利品表
        TYPE("%"),           // % 前缀：按战利品表类型搜索
        ITEM_NAME("$");      // $ 前缀：按物品搜索（# 开头则为标签搜索）

        private final String prefix;

        Mode(String prefix) {
            this.prefix = prefix;
        }

        public String prefix() {
            return this.prefix;
        }
    }

    private final Range range;
    private final Mode mode;
    private final String rawQuery;
    private final String normalizedQuery;

    private JournalSearchQuery(Range range, Mode mode, String rawQuery, String normalizedQuery) {
        this.range = range;
        this.mode = mode;
        this.rawQuery = rawQuery;
        this.normalizedQuery = normalizedQuery;
    }

    public static final JournalSearchQuery EMPTY = parse("", Range.COMBINED);

    /** 搜索框保留原文与锁定范围，切换历史和窗口时按同一查询恢复。 */
    public static JournalSearchQuery parse(String input, Range range) {
        String term = input.strip();
        Mode mode = range.mode;
        for (Mode candidate : Mode.values()) {
            if (!candidate.prefix().isEmpty() && term.startsWith(candidate.prefix())) {
                mode = candidate;
                term = term.substring(candidate.prefix().length()).strip();
                break;
            }
        }
        return new JournalSearchQuery(range, mode, input, term.toLowerCase(Locale.ROOT));
    }

    public Range range() {
        return range;
    }

    /** 空查询和仅地点查询均不产生物品聚焦。 */
    public boolean searchesItems() {
        return !isEmpty() && (mode == Mode.COMBINED || mode == Mode.ITEM_NAME);
    }

    // 使用完整物品注册名构造物品搜索，供 JEI/背包悬停快捷查询复用。
    public static JournalSearchQuery forItemId(ResourceLocation itemId) {
        return parse(Mode.ITEM_NAME.prefix() + itemId, Range.COMBINED);
    }

    /** 显式前缀暂时覆盖范围，清空或移除前缀后恢复玩家的选择。 */
    public boolean hasPrefix() {
        return !mode.prefix().isEmpty() && rawQuery.stripLeading().startsWith(mode.prefix());
    }

    /** 保留大小写和查询内容，仅去掉范围前缀。 */
    public String withoutPrefix() {
        if (!hasPrefix()) return rawQuery;
        String term = rawQuery.stripLeading().substring(mode.prefix().length()).stripLeading();
        return mode == Mode.ITEM_NAME && term.startsWith("#") ? term.substring(1) : term;
    }

    /** 标签查询同样支持物品范围中直接输入井号。 */
    public boolean searchesTags() {
        return mode == Mode.ITEM_NAME && normalizedQuery.startsWith("#");
    }

    public Mode mode() {
        return this.mode;
    }

    public String rawQuery() {
        return this.rawQuery;
    }

    public boolean isEmpty() {
        return this.normalizedQuery.isEmpty();
    }

    // 锁定条目只允许通过完整战利品表 ID 精确命中，避免搜索泄露名称或物品。
    public boolean matchesLockedTableId(ResourceLocation id) {
        return (mode == Mode.TABLE_NAME || mode == Mode.COMBINED) && id.toString().equals(this.normalizedQuery);
    }

    // 表级匹配读取已归一化的显示名。
    public boolean matchesTableLowercase(ResourceLocation id, String lowercaseDisplayName, String type) {
        if (this.isEmpty()) return true;
        return switch (this.mode) {
            case TABLE_NAME, COMBINED -> matchesLockedTableId(id) || lowercaseDisplayName.contains(this.normalizedQuery)
                    || id.getPath().toLowerCase(Locale.ROOT).contains(this.normalizedQuery);
            case NAMESPACE -> id.getNamespace().toLowerCase(Locale.ROOT).contains(this.normalizedQuery);
            case TYPE -> type.toLowerCase(Locale.ROOT).contains(this.normalizedQuery);
            case ITEM_NAME -> false;
        };
    }

    // 判断物品条目是否匹配此查询（用于高亮等）
    public boolean matchesItem(ResourceLocation id, String displayName) {
        return matchesItemLowercase(LowercaseItem.of(id, displayName));
    }

    // 物品级匹配：名称与 id 文本已小写化（调用方可按目录 revision 预建，避免逐次 getString()+toLowerCase）
    public boolean matchesItemLowercase(LowercaseItem item) {
        if (!searchesItems()) {
            return false;
        }
        if (searchesTags()) {
            return matchesByTag(item.id(), normalizedQuery.substring(1));
        }
        return item.lowercaseId().equals(normalizedQuery)
                || item.lowercaseDisplayName().contains(normalizedQuery)
                || item.lowercasePath().contains(normalizedQuery);
    }

    /**
     * 物品的小写匹配文本（id 全名、命名空间、路径与显示名各一份）。
     * <p>
     * 由调用方按目录 revision 预建：物品显示名的 {@code getString()} 是一次翻译查询，
     * 每次匹配都重做一遍会随目录规模放大；缓存失效点由调用方声明。
     */
    public record LowercaseItem(ResourceLocation id, String lowercaseId, String lowercaseNamespace,
                                String lowercasePath, String lowercaseDisplayName) {

        // 从物品 id 与显示名生成小写匹配文本
        public static LowercaseItem of(ResourceLocation id, String displayName) {
            return new LowercaseItem(id,
                    id.toString().toLowerCase(Locale.ROOT),
                    id.getNamespace().toLowerCase(Locale.ROOT),
                    id.getPath().toLowerCase(Locale.ROOT),
                    displayName.toLowerCase(Locale.ROOT));
        }
    }

    // 通过标签匹配物品（tagQuery 不包含 # 前缀）
    private boolean matchesByTag(ResourceLocation itemId, String tagQuery) {
        if (tagQuery.isEmpty()) return true;
        Holder<Item> holder = BuiltInRegistries.ITEM.getHolder(itemId).orElse(null);
        if (holder == null) return false;

        // 尝试将查询解析为完整 ResourceLocation（ns:path）
        if (tagQuery.contains(":")) {
            ResourceLocation tagId = ResourceLocation.tryParse(tagQuery);
            if (tagId != null) {
                return holder.is(TagKey.create(Registries.ITEM, tagId));
            }
        }

        // 部分匹配：遍历已注册标签，匹配路径包含查询的标签
        for (TagKey<Item> tag : holder.tags().toList()) {
            String tagPath = tag.location().getPath().toLowerCase(Locale.ROOT);
            String tagFull = tag.location().toString().toLowerCase(Locale.ROOT);
            if (tagPath.contains(tagQuery) || tagFull.contains(tagQuery)) {
                return true;
            }
        }
        return false;
    }

}
