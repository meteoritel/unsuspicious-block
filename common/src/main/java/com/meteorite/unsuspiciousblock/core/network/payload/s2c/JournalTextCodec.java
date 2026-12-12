package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.jetbrains.annotations.Nullable;

/** 展示协议只保留有界纯文本或单层模板。参数可以是注册表翻译键，不接受嵌套模板。 */
final class JournalTextCodec {
    private static final int MAX_LABEL = 512;
    private static final int MAX_ARGUMENTS = 16;

    private JournalTextCodec() {}

    static void writeOptional(FriendlyByteBuf buf, @Nullable Component label) {
        buf.writeBoolean(label != null);
        if (label != null) write(buf, label);
    }

    static @Nullable Component readOptional(FriendlyByteBuf buf) {
        return buf.readNullable(JournalTextCodec::read);
    }

    static void write(FriendlyByteBuf buf, Component label) {
        if (label.getSiblings().isEmpty() && label.getContents() instanceof TranslatableContents translation
                && translation.getArgs().length <= MAX_ARGUMENTS && translation.getKey().length() <= MAX_LABEL) {
            buf.writeBoolean(true);
            buf.writeUtf(translation.getKey(), MAX_LABEL);
            buf.writeNullable(translation.getFallback(), (out, text) -> out.writeUtf(plain(text), MAX_LABEL));
            var arguments = translation.getArgs();
            buf.writeVarInt(arguments.length);
            for (var argument : arguments) {
                if (argument instanceof Component part && part.getSiblings().isEmpty()
                        && part.getContents() instanceof TranslatableContents name && name.getArgs().length == 0
                        && name.getKey().length() <= MAX_LABEL) {
                    buf.writeBoolean(true);
                    buf.writeUtf(name.getKey(), MAX_LABEL);
                } else {
                    buf.writeBoolean(false);
                    String value = argument instanceof Component part ? part.getString() : String.valueOf(argument);
                    buf.writeUtf(plain(value), MAX_LABEL);
                }
            }
            return;
        }
        buf.writeBoolean(false);
        buf.writeUtf(plain(label.getString()), MAX_LABEL);
    }

    static String plain(String value) {
        String text = value.strip();
        if (text.contains("usb_sig|") || text.startsWith("{") || text.startsWith("[{")) {
            return "…";
        }
        if (text.length() <= MAX_LABEL) return text;
        int end = MAX_LABEL - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }

    static Component read(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return Component.literal(buf.readUtf(MAX_LABEL));
        String key = buf.readUtf(MAX_LABEL);
        String fallback = buf.readNullable(in -> in.readUtf(MAX_LABEL));
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_ARGUMENTS) throw new DecoderException("Invalid journal argument count");
        var arguments = new Object[count];
        for (int index = 0; index < count; index++) {
            boolean localized = buf.readBoolean();
            String argument = buf.readUtf(MAX_LABEL);
            arguments[index] = localized ? Component.translatable(argument) : argument;
        }
        return Component.translatableWithFallback(key, fallback, arguments);
    }
}
