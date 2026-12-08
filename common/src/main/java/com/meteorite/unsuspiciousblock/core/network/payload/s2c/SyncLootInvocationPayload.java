package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression.Encoded;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 小调用说明的单包快路径，使用与分片路径相同的压缩正文。 */
public record SyncLootInvocationPayload(long requestId, long generation, byte[] wire) implements CustomPacketPayload {
    public static final Type<SyncLootInvocationPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_loot_invocation_v5"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncLootInvocationPayload> STREAM_CODEC =
            StreamCodec.of((buffer, payload) -> {
                buffer.writeVarLong(payload.requestId());
                buffer.writeVarLong(payload.generation());
                buffer.writeByteArray(payload.wire());
            }, buffer -> {
                long requestId = buffer.readVarLong();
                long generation = buffer.readVarLong();
                byte[] wire = buffer.readByteArray(JournalTransferPayload.PIECE_BYTES);
                if (requestId < 1 || generation < 0 || wire.length == 0 || buffer.isReadable()) {
                    throw new DecoderException("Invalid archaeology invocation reply");
                }
                return new SyncLootInvocationPayload(requestId, generation, wire);
            });

    /** 调用引用与受理输入在同一正文中提交，后续测量可以按输入归并。 */
    public record Reply(LootInvocationRef ref, @Nullable Descriptor descriptor, @Nullable String inputKey) {}

    /** 双端用同一个版本化路由交付调用说明。 */
    @Override
    public @NotNull Type<SyncLootInvocationPayload> type() {
        return TYPE;
    }

    /** 只编码一次，按实际大小选择单包或进入同一流的独立队列。 */
    public static Encoded encode(Reply reply, RegistryAccess registries) {
        return JournalWireCompression.encode(Kind.LOOT_INVOCATION.maxBytes(), output ->
                JournalWireCompression.writeRegistry(output, registries, buffer -> write(buffer, reply)));
    }

    /** 核验快路径的票据后，按同一分片提交入口应用正文。 */
    public JournalTransferPayload asTransfer() {
        return new JournalTransferPayload(Kind.LOOT_INVOCATION, generation, requestId, wire.length, 0, wire);
    }

    /** 在客户端当前连接的注册表中读取完整说明，尾部字节会使事务失效。 */
    public static Reply decode(byte[] wire, RegistryAccess registries) {
        byte[] content = JournalWireCompression.decode(wire, Kind.LOOT_INVOCATION.maxBytes());
        var buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(content), registries);
        try {
            var reply = read(buffer);
            if (buffer.isReadable()) throw new DecoderException("Unexpected trailing bytes in archaeology invocation");
            return reply;
        } finally {
            buffer.release();
        }
    }

    private static void write(RegistryFriendlyByteBuf buffer, Reply payload) {
        LootInvocationCodec.REFERENCE.encode(buffer, payload.ref());
        var descriptor = payload.descriptor();
        buffer.writeBoolean(descriptor != null);
        if (descriptor == null) return;
        CatalogStreamCodec.writeDescriptor(buffer, descriptor);
        var inputKey = payload.inputKey();
        buffer.writeBoolean(inputKey != null);
        if (inputKey != null) buffer.writeUtf(inputKey);
    }

    private static Reply read(RegistryFriendlyByteBuf buffer) {
        var ref = LootInvocationCodec.REFERENCE.decode(buffer);
        if (!buffer.readBoolean()) return new Reply(ref, null, null);
        var descriptor = CatalogStreamCodec.readDescriptor(buffer, ref);
        return new Reply(ref, descriptor, buffer.readNullable(FriendlyByteBuf::readUtf));
    }
}
