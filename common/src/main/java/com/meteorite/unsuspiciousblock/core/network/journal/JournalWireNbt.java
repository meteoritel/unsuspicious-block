package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression.SizeLimitException;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** 笔记 NBT 事务复用原版格式，在分片重组后使用独立的配额解码。 */
public final class JournalWireNbt {
    private JournalWireNbt() {}

    /** 编码超过线路容量时通知调用方发送失败帧。 */
    public static byte @Nullable [] encode(CompoundTag tag, int limit) {
        return encode(tag, limit, null, 0L, 0L);
    }

    /** 编码超过线路容量时记录事务上下文并返回 null，通知发送方写入失败帧。 */
    public static byte @Nullable [] encode(CompoundTag tag, Kind kind, long revision, long ticket) {
        return encode(tag, kind.maxBytes(), kind, revision, ticket);
    }

    private static byte @Nullable [] encode(CompoundTag tag, int limit, @Nullable Kind kind, long revision, long ticket) {
        try {
            return JournalWireCompression.encode(limit, out -> {
                var data = new DataOutputStream(new BufferedOutputStream(out));
                NbtIo.write(tag, data);
                data.flush();
            }).bytes();
        } catch (SizeLimitException exception) {
            if (kind != null) {
                Constants.LOG.warn("{}Archaeology journal NBT exceeds encoding capacity: kind={} revision={} ticket={} limit={}",
                        Constants.LOG_TAG, kind, revision, ticket, limit, exception);
            } else {
                Constants.LOG.warn("{}Archaeology journal NBT exceeds encoding capacity: limit={}",
                        Constants.LOG_TAG, limit, exception);
            }
            return null;
        }
    }

    /** 完整读取消费整个事务，避免多个不同解释共享同一字节序列。 */
    public static CompoundTag decode(byte[] wire, int limit, long nbtBudget) throws IOException {
        var input = new DataInputStream(new ByteArrayInputStream(JournalWireCompression.decode(wire, limit)));
        CompoundTag tag = NbtIo.read(input, NbtAccounter.create(nbtBudget));
        if (input.available() != 0) throw new IOException("Unexpected trailing bytes in archaeology journal NBT");
        return tag;
    }
}
