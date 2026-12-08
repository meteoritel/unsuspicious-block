package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
        return read(encoded, true);
    }

    /** 缺失字段返回空列表，存在但形状错误仍报告契约不匹配。 */
    public List<JsonElement> readOptional(JsonElement encoded) {
        return read(encoded, false);
    }

    private List<JsonElement> read(JsonElement encoded, boolean required) {
        List<JsonElement> values = List.of(encoded);
        for (String step : expression.substring(2).split("\\.")) {
            boolean expand = step.endsWith("[]");
            String key = expand ? step.substring(0, step.length() - 2) : step;
            List<JsonElement> next = new ArrayList<>();
            for (JsonElement value : values) {
                if (!value.isJsonObject()) throw new IllegalArgumentException("Codec path requires an object: " + expression);
                JsonElement field = value.getAsJsonObject().get(key);
                if (field == null) {
                    if (required) throw new MissingField(expression);
                    continue;
                }
                if (expand) {
                    if (!field.isJsonArray()) throw new IllegalArgumentException("Codec path requires an array: " + expression);
                    var children = field.getAsJsonArray();
                    if (children.size() > MAX_VALUES - next.size()) throw new IllegalArgumentException("Codec array exceeds the size limit");
                    children.forEach(next::add);
                } else {
                    if (next.size() == MAX_VALUES) throw new IllegalArgumentException("Codec path exceeds the size limit");
                    next.add(field);
                }
            }
            values = next;
        }
        return values;
    }

    /** 读取唯一可选值，多个匹配值表示字段契约不匹配。 */
    @SuppressWarnings("unused") // Codec 声明的公共谓词接口。
    public Optional<JsonElement> singleOptional(JsonElement encoded) {
        var values = readOptional(encoded);
        if (values.size() > 1) throw new IllegalArgumentException("Codec path must resolve to at most one value: " + expression);
        return values.stream().findFirst();
    }

    /** 数组展开后至少存在一个可读值时成立。 */
    @SuppressWarnings("unused") // Codec 声明的公共谓词接口。
    public boolean exists(JsonElement encoded) {
        return !readOptional(encoded).isEmpty();
    }

    /** 任一匹配值与声明相等时成立，数字按十进制值比较。 */
    public boolean equals(JsonElement encoded, JsonElement expected) {
        return readOptional(encoded).stream().anyMatch(value -> equivalent(value, expected));
    }

    /** 任一匹配值属于声明集合时成立。 */
    public boolean in(JsonElement encoded, List<JsonElement> expected) {
        return readOptional(encoded).stream().anyMatch(value -> expected.stream().anyMatch(entry -> equivalent(value, entry)));
    }

    /** 任一数值大于边界时成立，其他 JSON 类型不参与数值比较。 */
    @SuppressWarnings("unused") // Codec 声明的公共谓词接口。
    public boolean gt(JsonElement encoded, BigDecimal bound) {
        return numbers(encoded).anyMatch(value -> value.compareTo(bound) > 0);
    }

    /** 任一数值大于或等于边界时成立。 */
    @SuppressWarnings("unused") // Codec 声明的公共谓词接口。
    public boolean gte(JsonElement encoded, BigDecimal bound) {
        return numbers(encoded).anyMatch(value -> value.compareTo(bound) >= 0);
    }

    /** 任一数值小于边界时成立。 */
    @SuppressWarnings("unused") // Codec 声明的公共谓词接口。
    public boolean lt(JsonElement encoded, BigDecimal bound) {
        return numbers(encoded).anyMatch(value -> value.compareTo(bound) < 0);
    }

    /** 任一数值小于或等于边界时成立。 */
    @SuppressWarnings("unused") // Codec 声明的公共谓词接口。
    public boolean lte(JsonElement encoded, BigDecimal bound) {
        return numbers(encoded).anyMatch(value -> value.compareTo(bound) <= 0);
    }

    private Stream<BigDecimal> numbers(JsonElement encoded) {
        return readOptional(encoded).stream().filter(CodecPath::numeric).map(JsonElement::getAsBigDecimal);
    }

    private static boolean equivalent(JsonElement value, JsonElement expected) {
        return numeric(value) && numeric(expected) ? value.getAsBigDecimal().compareTo(expected.getAsBigDecimal()) == 0
                : value.equals(expected);
    }

    private static boolean numeric(JsonElement value) {
        return value instanceof JsonPrimitive primitive && primitive.isNumber();
    }

    /** 必填字段缺失时由声明装载边界报告。 */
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
