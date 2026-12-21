package com.meteorite.unsuspiciousblock.core.network.payload;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.ConfirmedRemoval;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 网络增量和磁盘测量共用同一稀疏字典。签名索引按调用方提供的有序键表解释。 */
public final class RemovalCodec {
    private RemovalCodec() {}

    /** 只写一次来源，未发生移除时只需一个空计数。索引与 {@code keys} 的顺序一一对应。 */
    public static void write(FriendlyByteBuf out, List<String> keys, Map<String, ConfirmedRemoval> removals) {
        out.writeVarInt(removals.size());
        if (removals.isEmpty()) return;
        var dictionary = new LinkedHashMap<ConfirmedRemoval, Integer>();
        for (int i = 0; i < keys.size(); i++) {
            var removal = removals.get(keys.get(i));
            if (removal == null) continue;
            out.writeVarInt(i);
            var index = dictionary.putIfAbsent(removal, dictionary.size());
            if (index == null) {
                out.writeVarInt(dictionary.size() - 1);
                out.writeUtf(removal.ownerModId());
                out.writeResourceLocation(removal.modifierId());
                out.writeEnum(removal.kind());
            } else {
                out.writeVarInt(index);
            }
        }
    }

    /** 按 {@code keys} 的顺序恢复移除签名，拒绝重复、越界和前向引用。 */
    public static Map<String, ConfirmedRemoval> read(FriendlyByteBuf in, List<String> keys) {
        int count = in.readVarInt();
        if (count == 0) return Map.of();
        if (count < 0 || count > keys.size()) throw new DecoderException("Invalid removal count");
        var dictionary = new ArrayList<ConfirmedRemoval>();
        var removals = new HashMap<String, ConfirmedRemoval>();
        for (int i = 0; i < count; i++) {
            int item = in.readVarInt();
            int source = in.readVarInt();
            if (item < 0 || item >= keys.size() || source < 0 || source > dictionary.size()) {
                throw new DecoderException("Invalid removal index");
            }
            if (source == dictionary.size()) {
                dictionary.add(new ConfirmedRemoval(in.readUtf(), in.readResourceLocation(), in.readEnum(ConfirmedRemoval.Kind.class)));
            }
            if (removals.put(keys.get(item), dictionary.get(source)) != null) {
                throw new DecoderException("Duplicate removal");
            }
        }
        return Map.copyOf(removals);
    }
}
