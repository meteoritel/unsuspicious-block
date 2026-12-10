package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 考古战利品表名称注册表——提供名称映射、本地化 key 规则与 fallback 解析
 */
public final class LootTableNames {
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.table.";
    // 待汇总的缺失 key 条目（tableId -> 首次检测到的 key 与 fallback 名）。
    // 收集阶段零 I/O，由 logMissingTranslationSummary 统一分类汇总输出
    private static final Map<ResourceLocation, MissingEntry> PENDING_MISSING = new LinkedHashMap<>();

    private LootTableNames() {
    }

    // 获取该战利品表当前会使用的本地化 key
    public static String translationKey(ResourceLocation tableId) {
        return createTranslationKey(tableId);
    }

    // 获取该战利品表当前会使用的 fallback 展示名
    public static String fallbackName(ResourceLocation tableId) {
        return humanizeTablePath(tableId);
    }

    // 解析最终展示名：优先走规则 key，本地化缺失时退回 fallback 名称
    public static Component resolveDisplayName(ResourceLocation tableId) {
        String translationKey = translationKey(tableId);
        String fallbackName = fallbackName(tableId);
        collectMissingTranslation(tableId, translationKey, fallbackName);
        return Component.translatableWithFallback(translationKey, fallbackName);
    }

    // 收集缺失 key（同一 tableId 去重），分类与输出推迟到 logMissingTranslationSummary
    private static void collectMissingTranslation(ResourceLocation tableId, String translationKey, String fallbackName) {
        PENDING_MISSING.putIfAbsent(tableId, new MissingEntry(translationKey, fallbackName));
    }

    /**
     * 汇总输出所有已检测到的缺失 key，按语言 json 格式给出条目，便于直接粘贴到语言文件补全：
     * <ul>
     *   <li>当前语言与 en_us 均缺失 -- 界面使用 fallback 名称</li>
     *   <li>当前语言缺失但 en_us 已有翻译 -- 界面显示英文，可按 en_us 值翻译</li>
     * </ul>
     * 目录加载结束时调用；输出后清空收集。
     * 无客户端语言环境（专用服务端）时统一按 fallback 类别输出。
     */
    public static void logMissingTranslationSummary() {
        if (PENDING_MISSING.isEmpty()) {
            return;
        }

        MissingTranslationKeyExporter.LanguageSnapshot snapshot =
                MissingTranslationKeyExporter.captureLanguageSnapshot();
        boolean serverContext = snapshot.currentLanguageCode() == null;

        List<String> fallbackLines = new ArrayList<>();
        List<String> englishOnlyLines = new ArrayList<>();
        for (MissingEntry entry : PENDING_MISSING.values()) {
            String translationKey = entry.translationKey();
            // 当前语言是否覆盖该 key：客户端综合资源文件与服务端补充配置快照；服务端退化为合并语言视图
            boolean currentLanguageHas = serverContext
                    ? Language.getInstance().has(translationKey)
                    : snapshot.currentResource().containsKey(translationKey)
                    || snapshot.currentOverrides().containsKey(translationKey);
            if (currentLanguageHas) {
                continue;
            }

            String enUsValue = snapshot.enUsResource().get(translationKey);
            if (!serverContext && enUsValue != null) {
                englishOnlyLines.add(jsonEntry(translationKey, enUsValue));
            } else {
                fallbackLines.add(jsonEntry(translationKey, entry.fallbackName()));
            }
        }
        PENDING_MISSING.clear();

        if (fallbackLines.isEmpty() && englishOnlyLines.isEmpty()) {
            return;
        }
        String languageLabel = serverContext ? "server(merged view)" : snapshot.currentLanguageCode();
        StringBuilder message = new StringBuilder()
                .append("[loot-table-names] Missing loot table names for ").append(languageLabel)
                .append(": ").append(fallbackLines.size() + englishOnlyLines.size()).append(" entries");
        if (!fallbackLines.isEmpty()) {
            message.append("\n-- Missing from the current language and en_us; using fallback names (")
                    .append(fallbackLines.size()).append(" entries, ready to copy to the language JSON):");
            fallbackLines.forEach(line -> message.append('\n').append(line));
        }
        if (!englishOnlyLines.isEmpty()) {
            message.append("\n-- Missing from the current language; using en_us names (")
                    .append(englishOnlyLines.size()).append(" entries to translate):");
            englishOnlyLines.forEach(line -> message.append('\n').append(line));
        }
        Constants.LOG.warn("{}{}", Constants.LOG_TAG, message);
    }

    // 生成可直接粘贴进语言 json 的 "key": "value", 行，value 做 JSON 转义
    private static String jsonEntry(String translationKey, String value) {
        return "  \"" + translationKey + "\": \"" + jsonEscape(value) + "\",";
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // 服务端停止时释放待汇总条目。
    public static void clear() {
        PENDING_MISSING.clear();
    }

    public static String createTranslationKey(ResourceLocation tableId) {
        // 保留完整 path（含 archaeology 前缀），避免不同前缀下的同名表产生 key 冲突
        return KEY_PREFIX + tableId.getNamespace() + "." + normalizePathForKey(tableId.getPath());
    }

    // 限制动态语言覆盖范围，避免自定义名称文件修改其他 GUI 文本
    public static boolean isGeneratedTranslationKey(String translationKey) {
        return translationKey != null && translationKey.startsWith(KEY_PREFIX);
    }

    private static String normalizePathForKey(String path) {
        String normalized = path
                .replace('/', '_')
                .replace('-', '_')
                .replace('.', '_')
                .toLowerCase(Locale.ROOT)
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        return normalized.isEmpty() ? "unknown" : normalized;
    }

    private static String humanizeTablePath(ResourceLocation tableId) {
        String normalized = tableId.getPath()
                .replaceAll("[/_.-]+", " ")
                .trim();
        if (normalized.isEmpty()) {
            return tableId.getPath();
        }

        StringBuilder builder = new StringBuilder();
        for (String part : normalized.split("\\s+")) {
            if (part.isEmpty()) {
                continue;
            }
            if (!builder.isEmpty()) {
                builder.append(' ');
            }
            builder.append(titleCase(part));
        }
        return builder.toString();
    }

    private static String titleCase(String part) {
        if (part.length() == 1) {
            return part.toUpperCase(Locale.ROOT);
        }
        return Character.toUpperCase(part.charAt(0)) + part.substring(1).toLowerCase(Locale.ROOT);
    }

    /**
     * 单个待汇总的缺失 key 条目
     */
    private record MissingEntry(String translationKey, String fallbackName) {
    }
}
