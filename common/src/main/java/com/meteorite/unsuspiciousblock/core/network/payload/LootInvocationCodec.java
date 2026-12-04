package com.meteorite.unsuspiciousblock.core.network.payload;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;

/** 调用引用和可重新绑定地址共用的线格式。 */
public final class LootInvocationCodec {
    private static final int MAX_PATH = 64;
    private static final int MAX_POSITION = 1024;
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
        buffer.writeVarInt(value.path().size());
        for (LootCallSite site : value.path()) {
            buffer.writeResourceLocation(site.source());
            buffer.writeResourceLocation(site.target());
            buffer.writeUtf(site.position(), MAX_POSITION);
            buffer.writeEnum(site.kind());
        }
    }

    private static LootInvocationAddress readAddress(FriendlyByteBuf buffer) {
        var kind = buffer.readEnum(LootInvocationAddress.Kind.class);
        var entry = buffer.readResourceLocation();
        var root = buffer.readResourceLocation();
        int steps = SimulationInputCodec.count(buffer, MAX_PATH);
        var path = new ArrayList<LootCallSite>(steps);
        for (int i = 0; i < steps; i++) {
            path.add(new LootCallSite(buffer.readResourceLocation(), buffer.readResourceLocation(),
                    buffer.readUtf(MAX_POSITION), buffer.readEnum(LootCallSite.Kind.class)));
        }
        try {
            return new LootInvocationAddress(kind, entry, root, path);
        } catch (IllegalArgumentException invalid) {
            throw new DecoderException("Invalid loot invocation address", invalid);
        }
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
