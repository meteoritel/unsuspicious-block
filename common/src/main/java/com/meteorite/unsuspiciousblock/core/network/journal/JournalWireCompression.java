package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.platform.Services;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

/** 笔记事务共用的压缩封装，规范正文可独立用于摘要和内容缓存。 */
public final class JournalWireCompression {
    private static final int RAW = 0;
    private static final int DEFLATE = 1;
    private static final int HEADER_BYTES = Byte.BYTES + Integer.BYTES;
    private static final int RAW_THRESHOLD_BYTES = 8 * 1024;
    private static final int BUFFER_BYTES = 8 * 1024;

    private JournalWireCompression() {}

    /** 个人流与目录共用流式输出，避免为了判断压缩阈值先物化整个正文。 */
    @FunctionalInterface
    public interface Encoder {
        /** 编码器可以顺序写出规范正文，容量由目标流统一约束。 */
        void write(OutputStream output) throws IOException;
    }

    /** 压缩封装及原始大小，供发送端选择适合的交付路径。 */
    public record Encoded(byte[] bytes, int originalBytes) {}

    /** 为不可压缩的数据预留 zlib 块和封装头的空间，解压预算仍按原始大小执行。 */
    public static int maxWireBytes(int limit) {
        return HEADER_BYTES + limit + limit / 256 + 64;
    }

    /** 达到阈值后边编码边压缩，保留规范正文的独立身份。 */
    public static Encoded encode(int limit, Encoder encoder) {
        try (var output = new AdaptiveOutput(limit)) {
            encoder.write(output);
            return output.finish();
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to encode archaeology journal content", exception);
        }
    }

    /** 从已解压的规范正文读取一个完整对象，拒绝尾字节并释放缓冲区。 */
    public static <T> T readRegistry(byte[] body, RegistryAccess registries,
                                     Function<RegistryFriendlyByteBuf, T> decoder, String trailingError) {
        var buffer = Services.NETWORK.canonicalBuffer(Unpooled.wrappedBuffer(body), registries);
        try {
            T decoded = decoder.apply(buffer);
            if (buffer.isReadable()) {
                throw new DecoderException(trailingError);
            }
            return decoded;
        } finally {
            buffer.release();
        }
    }

    /** 将顺序写入的目录 codec 接到压缩流，保留其用于分段度量的绝对写入位置。 */
    public static void writeRegistry(OutputStream output, RegistryAccess registries,
                                     Consumer<RegistryFriendlyByteBuf> encoder) {
        var buffer = new StreamingRegistryBuffer(Unpooled.buffer(BUFFER_BYTES), registries, output);
        try {
            encoder.accept(buffer);
            buffer.drain();
        } finally {
            buffer.release();
        }
    }

    /** 在分配正文前校验预算，并要求压缩体精确结束，避免歧义与解压超限。 */
    public static byte[] decode(byte[] wire, int limit) {
        if (wire.length < HEADER_BYTES || wire.length > maxWireBytes(limit)) {
            throw new DecoderException("Invalid archaeology journal compression envelope size");
        }
        int length = ByteBuffer.wrap(wire).getInt(Byte.BYTES);
        if (length < 0 || length > limit) {
            throw new DecoderException("Archaeology journal content exceeds the decompression budget");
        }
        return switch (wire[0]) {
            case RAW -> {
                if (wire.length - HEADER_BYTES != length) {
                    throw new DecoderException("Archaeology journal raw content length mismatch");
                }
                byte[] content = new byte[length];
                System.arraycopy(wire, HEADER_BYTES, content, 0, length);
                yield content;
            }
            case DEFLATE -> inflate(wire, length);
            default -> throw new DecoderException("Unknown archaeology journal compression encoding");
        };
    }

    private static byte[] inflate(byte[] wire, int length) {
        var inflater = new Inflater();
        try {
            inflater.setInput(wire, HEADER_BYTES, wire.length - HEADER_BYTES);
            byte[] content = new byte[length];
            int offset = 0;
            while (offset < length && !inflater.finished()) {
                int count = inflater.inflate(content, offset, length - offset);
                if (count == 0) break;
                offset += count;
            }
            // 校验 zlib 尾部并区分恰好达到声明长度和仍有额外输出。
            if (offset != length || (!inflater.finished() && inflater.inflate(new byte[1]) != 0)
                    || !inflater.finished() || inflater.getRemaining() != 0) {
                throw new DecoderException("Archaeology journal compressed content length mismatch");
            }
            return content;
        } catch (DataFormatException exception) {
            throw new DecoderException("Invalid archaeology journal compressed content", exception);
        } finally {
            inflater.end();
        }
    }

    /** 用独立异常向发送者报告事务容量，保留其他编码错误的原始语义。 */
    public static final class SizeLimitException extends EncoderException {
        private SizeLimitException(int limit) {
            super("Archaeology journal content exceeds " + limit + " bytes");
        }
    }

    private static final class AdaptiveOutput extends OutputStream {
        private final int limit;
        private final byte[] single = new byte[1];
        private WireOutput wire = new WireOutput();
        private Deflater deflater;
        private DeflaterOutputStream compressed;
        private int length;

        private AdaptiveOutput(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(int value) throws IOException {
            single[0] = (byte) value;
            write(single, 0, 1);
        }

        @Override
        public void write(byte @NotNull [] bytes, int offset, int count) throws IOException {
            if (count > limit - length) throw new SizeLimitException(limit);
            if (compressed == null && length + count > RAW_THRESHOLD_BYTES) {
                WireOutput prefix = wire;
                wire = new WireOutput();
                deflater = new Deflater(Deflater.BEST_SPEED);
                compressed = new DeflaterOutputStream(wire, deflater, BUFFER_BYTES);
                prefix.writeBodyTo(compressed);
            }
            if (compressed == null) wire.write(bytes, offset, count);
            else compressed.write(bytes, offset, count);
            length += count;
        }

        private Encoded finish() throws IOException {
            if (compressed != null) compressed.finish();
            return new Encoded(wire.finish(compressed == null ? RAW : DEFLATE, length), length);
        }

        @Override
        public void close() {
            if (deflater != null) deflater.end();
        }
    }

    private static final class WireOutput extends ByteArrayOutputStream {
        private WireOutput() {
            count = HEADER_BYTES;
        }

        private void writeBodyTo(OutputStream output) throws IOException {
            output.write(buf, HEADER_BYTES, count - HEADER_BYTES);
        }

        private byte[] finish(int encoding, int originalBytes) {
            buf[0] = (byte) encoding;
            ByteBuffer.wrap(buf).putInt(Byte.BYTES, originalBytes);
            return toByteArray();
        }
    }

    // 目录 codec 顺序编码字段。符号表编排后的正文可整段直写。
    private static final class StreamingRegistryBuffer extends RegistryFriendlyByteBuf {
        private final ByteBuf scratch;
        private final OutputStream output;
        private int written;

        // 双端共享的父类构造器在 NeoForge 使用 OTHER，与规范正文解码一致。
        @SuppressWarnings({"deprecation", "RedundantSuppression"})
        private StreamingRegistryBuffer(ByteBuf scratch, RegistryAccess registries, OutputStream output) {
            super(scratch, registries);
            this.scratch = scratch;
            this.output = output;
        }

        @Override
        public int writerIndex() {
            return written + scratch.writerIndex();
        }

        @Override
        public @NotNull FriendlyByteBuf writeVarInt(int value) {
            drainIfFull();
            return super.writeVarInt(value);
        }

        @Override
        public @NotNull FriendlyByteBuf writeByte(int value) {
            drainIfFull();
            return super.writeByte(value);
        }

        @Override
        public @NotNull FriendlyByteBuf writeUtf(@NotNull String value, int maxLength) {
            drainIfFull();
            return super.writeUtf(value, maxLength);
        }

        @Override
        public @NotNull FriendlyByteBuf writeBytes(@NotNull ByteBuf source) {
            drain();
            writeToStream(source);
            return this;
        }

        private void drainIfFull() {
            if (scratch.readableBytes() >= BUFFER_BYTES) drain();
        }

        private void drain() {
            writeToStream(scratch);
            scratch.clear();
        }

        private void writeToStream(ByteBuf source) {
            int count = source.readableBytes();
            try {
                source.readBytes(output, count);
            } catch (IOException exception) {
                throw new UncheckedIOException("Failed to stream archaeology journal content", exception);
            }
            written += count;
        }
    }
}
