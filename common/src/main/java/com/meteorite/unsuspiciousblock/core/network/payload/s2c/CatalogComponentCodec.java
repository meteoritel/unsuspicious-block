package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.RegistryOps;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Map;

/** 目录文本使用简短字面及翻译编码，富文本用原版组件 Codec 的规范二进制树表示。 */
final class CatalogComponentCodec {
    private static final int MAX_DEPTH = 64;
    private static final int LITERAL = 0;
    private static final int TRANSLATION = 1;
    private static final int RICH = 2;

    private enum Argument { TEXT, COMPONENT, INTEGER, LONG, FLOAT, DOUBLE, BOOLEAN }

    private CatalogComponentCodec() {}

    static void writeOptional(RegistryFriendlyByteBuf buf, @Nullable Component value) {
        buf.writeBoolean(value != null);
        if (value != null) write(buf, value);
    }

    static @Nullable Component readOptional(RegistryFriendlyByteBuf buf) {
        return buf.readBoolean() ? read(buf) : null;
    }

    static void write(RegistryFriendlyByteBuf buf, Component value) {
        write(buf, value, 0);
    }

    private static void write(RegistryFriendlyByteBuf buf, Component value, int depth) {
        checkDepth(depth);
        if (value.getStyle().isEmpty() && value.getSiblings().isEmpty()) {
            switch (value.getContents()) {
                case PlainTextContents literal -> {
                    buf.writeByte(LITERAL);
                    buf.writeUtf(literal.text());
                    return;
                }
                case TranslatableContents translated when Arrays.stream(translated.getArgs())
                        .allMatch(CatalogComponentCodec::isSimpleArgument) -> {
                    buf.writeByte(TRANSLATION);
                    buf.writeUtf(translated.getKey());
                    var fallback = translated.getFallback();
                    buf.writeBoolean(fallback != null);
                    if (fallback != null) buf.writeUtf(fallback);
                    var args = translated.getArgs();
                    buf.writeVarInt(args.length);
                    for (var arg : args) writeArgument(buf, arg, depth + 1);
                    return;
                }
                default -> {}
            }
        }
        buf.writeByte(RICH);
        var ops = RegistryOps.create(JsonOps.INSTANCE, buf.registryAccess());
        writeTree(buf, ComponentSerialization.CODEC.encodeStart(ops, value).getOrThrow(), depth);
    }

    private static boolean isSimpleArgument(Object arg) {
        return arg instanceof String || arg instanceof Component || arg instanceof Integer
                || arg instanceof Long || arg instanceof Float || arg instanceof Double || arg instanceof Boolean;
    }

    private static void writeArgument(RegistryFriendlyByteBuf buf, Object arg, int depth) {
        switch (arg) {
            case String value -> {
                buf.writeEnum(Argument.TEXT);
                buf.writeUtf(value);
            }
            case Component value -> {
                buf.writeEnum(Argument.COMPONENT);
                write(buf, value, depth);
            }
            case Integer value -> {
                buf.writeEnum(Argument.INTEGER);
                buf.writeVarInt(value);
            }
            case Long value -> {
                buf.writeEnum(Argument.LONG);
                buf.writeVarLong(value);
            }
            case Float value -> {
                buf.writeEnum(Argument.FLOAT);
                buf.writeFloat(value);
            }
            case Double value -> {
                buf.writeEnum(Argument.DOUBLE);
                buf.writeDouble(value);
            }
            case Boolean value -> {
                buf.writeEnum(Argument.BOOLEAN);
                buf.writeBoolean(value);
            }
            default -> throw new IllegalArgumentException("Expected a simple catalog component argument");
        }
    }

    private static Object readArgument(RegistryFriendlyByteBuf buf, int depth) {
        return switch (buf.readEnum(Argument.class)) {
            case TEXT -> buf.readUtf();
            case COMPONENT -> read(buf, depth);
            case INTEGER -> buf.readVarInt();
            case LONG -> buf.readVarLong();
            case FLOAT -> buf.readFloat();
            case DOUBLE -> buf.readDouble();
            case BOOLEAN -> buf.readBoolean();
        };
    }

    static Component read(RegistryFriendlyByteBuf buf) {
        return read(buf, 0);
    }

    private static Component read(RegistryFriendlyByteBuf buf, int depth) {
        checkDepth(depth);
        return switch (buf.readUnsignedByte()) {
            case LITERAL -> Component.literal(buf.readUtf());
            case TRANSLATION -> {
                var key = buf.readUtf();
                var fallback = buf.readNullable(FriendlyByteBuf::readUtf);
                int count = CatalogStreamCodec.readCount(buf);
                var args = new Object[count];
                for (int i = 0; i < count; i++) args[i] = readArgument(buf, depth + 1);
                yield Component.translatableWithFallback(key, fallback, args);
            }
            case RICH -> ComponentSerialization.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, buf.registryAccess()),
                    readTree(buf, depth)).getOrThrow(DecoderException::new);
            default -> throw new DecoderException("Unknown catalog component kind");
        };
    }

    private static void writeTree(RegistryFriendlyByteBuf buf, JsonElement value, int depth) {
        checkDepth(depth);
        switch (value) {
            case JsonObject object -> {
                buf.writeByte(0);
                buf.writeVarInt(object.size());
                object.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                    buf.writeUtf(entry.getKey());
                    writeTree(buf, entry.getValue(), depth + 1);
                });
            }
            case JsonArray array -> {
                buf.writeByte(1);
                buf.writeVarInt(array.size());
                for (var entry : array) writeTree(buf, entry, depth + 1);
            }
            case JsonPrimitive primitive when primitive.isBoolean() -> {
                buf.writeByte(2);
                buf.writeBoolean(primitive.getAsBoolean());
            }
            case JsonPrimitive primitive when primitive.isNumber() -> {
                buf.writeByte(3);
                buf.writeUtf(primitive.getAsNumber().toString());
            }
            case JsonPrimitive primitive -> {
                buf.writeByte(4);
                buf.writeUtf(primitive.getAsString());
            }
            case JsonNull ignored -> buf.writeByte(5);
            default -> throw new IllegalArgumentException("Unsupported catalog component tree node");
        }
    }

    private static JsonElement readTree(RegistryFriendlyByteBuf buf, int depth) {
        checkDepth(depth);
        return switch (buf.readUnsignedByte()) {
            case 0 -> {
                var object = new JsonObject();
                int count = CatalogStreamCodec.readCount(buf);
                for (int i = 0; i < count; i++) object.add(buf.readUtf(), readTree(buf, depth + 1));
                yield object;
            }
            case 1 -> {
                var array = new JsonArray();
                int count = CatalogStreamCodec.readCount(buf);
                for (int i = 0; i < count; i++) array.add(readTree(buf, depth + 1));
                yield array;
            }
            case 2 -> new JsonPrimitive(buf.readBoolean());
            case 3 -> new JsonPrimitive(new BigDecimal(buf.readUtf()));
            case 4 -> new JsonPrimitive(buf.readUtf());
            case 5 -> JsonNull.INSTANCE;
            default -> throw new DecoderException("Unknown rich catalog component value");
        };
    }

    private static void checkDepth(int depth) {
        if (depth > MAX_DEPTH) throw new DecoderException("Catalog component exceeds the tree depth budget");
    }
}
