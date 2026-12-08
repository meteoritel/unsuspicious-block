package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 有界分片信封，完整事务的含义由各数据流定义。 */
public record JournalTransferPayload(Kind kind, long revision, long ticket,
                                     int total, int offset, byte[] bytes) implements CustomPacketPayload {
    public static final int MAX_PAYLOAD_BYTES = 128 * 1024;
    public static final int HEADER_BYTES = 96;
    public static final int PIECE_BYTES = MAX_PAYLOAD_BYTES - HEADER_BYTES;
    public static final Type<JournalTransferPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "journal_transfer_v21"));
    public static final StreamCodec<RegistryFriendlyByteBuf, JournalTransferPayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> {
                buffer.writeEnum(payload.kind());
                buffer.writeVarLong(payload.revision());
                buffer.writeVarLong(payload.ticket());
                buffer.writeVarInt(payload.total());
                buffer.writeVarInt(payload.offset());
                buffer.writeByteArray(payload.bytes());
            }, buffer -> {
                Kind kind = buffer.readEnum(Kind.class);
                long revision = buffer.readVarLong();
                long ticket = buffer.readVarLong();
                int total = buffer.readVarInt();
                int offset = buffer.readVarInt();
                byte[] bytes = buffer.readByteArray(PIECE_BYTES);
                boolean failure = total == 0 && offset == 0 && bytes.length == 0;
                boolean validPiece = offset >= 0 && offset < total && offset % PIECE_BYTES == 0
                        && bytes.length == Math.min(PIECE_BYTES, total - offset);
                if (revision < 0 || ticket < 0 || total > kind.maxWireBytes() || (!failure && !validPiece)
                        || buffer.isReadable()) {
                    throw new DecoderException("Invalid archaeology journal fragment envelope");
                }
                return new JournalTransferPayload(kind, revision, ticket, total, offset, bytes);
            });

    /** 同一流按发送顺序一次提交一个事务。 */
    public enum Stream { LOG, PROGRESS, CATALOG, DETAIL, INVOCATION }

    /** 切到已缓存表或关闭页面时，凭旧票据释放服务端排队的正文。 */
    public record Cancel(Stream stream, long ticket) implements CustomPacketPayload {
        public static final Type<Cancel> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "cancel_journal_transfer_v1"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Cancel> STREAM_CODEC = StreamCodec.of(
                (buffer, cancel) -> {
                    buffer.writeEnum(cancel.stream());
                    buffer.writeVarLong(cancel.ticket());
                }, buffer -> {
                    Stream stream = buffer.readEnum(Stream.class);
                    long ticket = buffer.readVarLong();
                    if ((stream != Stream.DETAIL && stream != Stream.INVOCATION) || ticket < 1 || buffer.isReadable()) {
                        throw new DecoderException("Invalid archaeology journal cancellation");
                    }
                    return new Cancel(stream, ticket);
                });

        @Override
        public @NotNull Type<Cancel> type() { return TYPE; }
    }

    /** 总预算与解码端共享。历史预算覆盖服务端分片存档的 NBT 读取配额。 */
    public enum Kind {
        LOG_SUMMARY(Stream.LOG, 64),
        LOG_CHANGE(Stream.LOG, 64),
        LOG_HISTORY(Stream.LOG, 64),
        PROGRESS_BASELINE(Stream.PROGRESS, 64),
        PROGRESS_CHANGE(Stream.PROGRESS, 64),
        CATALOG(Stream.CATALOG, 64),
        TABLE_DETAIL(Stream.DETAIL, 64),
        LOOT_INVOCATION(Stream.INVOCATION, 64);

        private final Stream stream;
        private final int maxBytes;

        Kind(Stream stream, int maxMiB) {
            this.stream = stream;
            this.maxBytes = maxMiB * 1024 * 1024;
        }

        public Stream stream() { return stream; }

        /** 解压后的正文硬上限。 */
        public int maxBytes() { return maxBytes; }

        /** 分片重组容量包含压缩封装及最坏情况下的块开销。 */
        public int maxWireBytes() { return JournalWireCompression.maxWireBytes(maxBytes); }
    }

    @Override
    public @NotNull Type<JournalTransferPayload> type() { return TYPE; }
}
