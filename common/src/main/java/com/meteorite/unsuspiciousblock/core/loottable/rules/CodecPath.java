package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 只读 Codec 字段路径，支持对象键和显式数组展开。 */
public record CodecPath(String expression) {
    private static final Pattern PATH = Pattern.compile("\\$(\\.[a-zA-Z0-9_-]+(\\[])?){1,8}");
    private static final int MAX_VALUES = 256;

    public CodecPath {
        if (expression.length() > 160 || !PATH.matcher(expression).matches()) {
            throw new IllegalArgumentException("Invalid codec path: " + expression);
        }
    }

    /** 从生效对象读取字段值，保持数组顺序。 */
    public List<JsonElement> read(JsonElement encoded) {
        List<JsonElement> values = List.of(encoded);
        for (String step : expression.substring(2).split("\\.")) {
            boolean expand = step.endsWith("[]");
            String key = expand ? step.substring(0, step.length() - 2) : step;
            List<JsonElement> next = new ArrayList<>();
            for (JsonElement value : values) {
                if (!value.isJsonObject()) throw new IllegalArgumentException("Codec path requires an object: " + expression);
                JsonElement field = value.getAsJsonObject().get(key);
                if (field == null) throw new MissingField(expression);
                if (expand) {
                    var children = field.getAsJsonArray();
                    if (children.size() > MAX_VALUES - next.size()) throw new IllegalArgumentException("Codec array exceeds the size limit");
                    children.forEach(next::add);
                } else next.add(field);
            }
            values = next;
        }
        return values;
    }

    /** 配置显式允许缺省时，由绑定方处理缺失字段。 */
    public static final class MissingField extends IllegalArgumentException {
        private MissingField(String expression) {
            super("Missing codec field: " + expression);
        }
    }

    /** 读取唯一字段，数组应在调用方按业务类型解析。 */
    public JsonElement single(JsonElement encoded) {
        var values = read(encoded);
        if (values.size() != 1) throw new IllegalArgumentException("Codec path must resolve to a single value: " + expression);
        return values.getFirst();
    }
}
