package com.meteorite.unsuspiciousblock.core.network.payload;

import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature.SignatureType;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;

import java.util.HexFormat;

/** 自包含的目标定义，跨正文按内容寻址，目录代次由外层调用票据绑定。 */
public final class JournalTargetCodec {
    private static final int DIGEST_BYTES = 32;

    private JournalTargetCodec() {}

    /** 精确变体只下发定长摘要。类似物品保留可公开的来源命名空间。 */
    public static void write(FriendlyByteBuf buf, LootResultSignature signature) {
        var reference = signature.displayReference();
        buf.writeResourceLocation(reference.itemId());
        buf.writeEnum(reference.type());
        if (reference.isDisplayReference()) {
            buf.writeBytes(HexFormat.of().parseHex(reference.data(), 1, 1 + DIGEST_BYTES * 2));
        } else {
            buf.writeBoolean(reference.data() != null);
            if (reference.data() != null) buf.writeUtf(reference.data());
        }
    }

    /** 恢复客户端索引使用的公开身份。 */
    public static LootResultSignature read(FriendlyByteBuf buf) {
        var id = buf.readResourceLocation();
        var type = buf.readEnum(SignatureType.class);
        if (type == SignatureType.COMPONENT_EXACT) {
            byte[] digest = new byte[DIGEST_BYTES];
            buf.readBytes(digest);
            return new LootResultSignature(id, type, "#" + HexFormat.of().formatHex(digest));
        }
        String detail = buf.readNullable(FriendlyByteBuf::readUtf);
        if (type == SignatureType.SIMILAR_INJECTION && (detail == null || detail.isEmpty())) {
            throw new DecoderException("Missing injection source");
        }
        return new LootResultSignature(id, type, detail);
    }

    /** 路径、来源、物品级诊断与签名级目标共享一个带类型的键。 */
    public static void writeKey(FriendlyByteBuf buf, String key) {
        boolean signature = key.startsWith("usb_sig|");
        buf.writeBoolean(signature);
        if (!signature) {
            buf.writeUtf(key);
            return;
        }
        var target = LootResultSignature.fromStoredKey(key);
        if (target == null) throw new EncoderException("Malformed journal target");
        write(buf, target);
    }

    /** 本地映射只在解码后派生，线路不携带持久化签名。 */
    public static String readKey(FriendlyByteBuf buf) {
        return buf.readBoolean() ? read(buf).toStoredKey() : buf.readUtf();
    }
}
