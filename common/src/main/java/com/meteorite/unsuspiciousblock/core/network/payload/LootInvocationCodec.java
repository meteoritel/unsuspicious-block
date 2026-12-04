package com.meteorite.unsuspiciousblock.core.network.payload;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.List;

/** 调用引用和可重新绑定地址共用的线格式。 */
public final class LootInvocationCodec {
    private static final int MAX_TOKEN = 128;

    public static final StreamCodec<FriendlyByteBuf, LootInvocationAddress> ADDRESS =
            StreamCodec.of(LootInvocationCodec::writeAddress, LootInvocationCodec::readAddress);
    public static final StreamCodec<FriendlyByteBuf, LootInvocationRef> REFERENCE =
            StreamCodec.of(LootInvocationCodec::writeReference, LootInvocationCodec::readReference);

    private LootInvocationCodec() {}

    private static void writeAddress(FriendlyByteBuf buffer, LootInvocationAddress value) {
        buffer.writeEnum(value.kind());
        buffer.writeResourceLocation(value.entryId());
        buffer.writeResourceLocation(value.rootTable());
        writePath(buffer, value.path());
    }

    /** 编码从当前表开始的调用路径。 */
    public static void writePath(FriendlyByteBuf buffer, List<LootCallSite> path) {
        buffer.writeVarInt(path.size());
        for (LootCallSite site : path) {
            buffer.writeResourceLocation(site.source());
            buffer.writeResourceLocation(site.target());
            buffer.writeUtf(site.position(), LootInvocationAddress.MAX_POSITION);
            buffer.writeEnum(site.kind());
        }
    }

    private static LootInvocationAddress readAddress(FriendlyByteBuf buffer) {
        var kind = buffer.readEnum(LootInvocationAddress.Kind.class);
        var entry = buffer.readResourceLocation();
        var root = buffer.readResourceLocation();
        try {
            return new LootInvocationAddress(kind, entry, root, readPath(buffer));
        } catch (IllegalArgumentException invalid) {
            throw new DecoderException("Invalid loot invocation address", invalid);
        }
    }

    /** 解码有界的调用路径。 */
    public static List<LootCallSite> readPath(FriendlyByteBuf buffer) {
        int steps = buffer.readVarInt();
        if (steps < 0 || steps > LootInvocationAddress.MAX_PATH)
            throw new DecoderException("Invalid loot invocation path length");
        var path = new ArrayList<LootCallSite>(steps);
        for (int i = 0; i < steps; i++) {
            path.add(new LootCallSite(buffer.readResourceLocation(), buffer.readResourceLocation(),
                    buffer.readUtf(LootInvocationAddress.MAX_POSITION), buffer.readEnum(LootCallSite.Kind.class)));
        }
        return path;
    }

    private static void writeReference(FriendlyByteBuf buffer, LootInvocationRef value) {
        buffer.writeVarLong(value.generation());
        ADDRESS.encode(buffer, value.address());
        buffer.writeUtf(value.token(), MAX_TOKEN);
    }

    private static LootInvocationRef readReference(FriendlyByteBuf buffer) {
        long generation = buffer.readVarLong();
        var address = ADDRESS.decode(buffer);
        String token = buffer.readUtf(MAX_TOKEN);
        try {
            return new LootInvocationRef(generation, address, token);
        } catch (IllegalArgumentException invalid) {
            throw new DecoderException("Invalid signed loot invocation", invalid);
        }
    }
}
