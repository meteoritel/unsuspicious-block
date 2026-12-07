package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import io.netty.buffer.ByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

/** 在同一次编码中测量实际字节，供目录长尾和共享池粒度分析。 */
final class CatalogEncodingProfile {
    enum Section {HEADER, ITEMS, HINTS, PATH, CONDITIONS, FUNCTIONS, CHILDREN}
    enum Value {CONDITION, FUNCTION, CONDITION_LIST, FUNCTION_LIST}

    private final long[] sections = new long[Section.values().length];
    private final Repetition[] repetitions = new Repetition[Value.values().length];
    private final ByteBuf buffer;
    private final int tableStart;

    CatalogEncodingProfile(ByteBuf buffer) {
        this.buffer = buffer;
        this.tableStart = buffer.writerIndex();
        for (var value : Value.values()) repetitions[value.ordinal()] = new Repetition();
    }

    static void segment(@Nullable CatalogEncodingProfile profile, Section section, int start) {
        if (profile != null) profile.sections[section.ordinal()] += profile.buffer.writerIndex() - start;
    }

    static void value(@Nullable CatalogEncodingProfile profile, Value value, int start) {
        if (profile != null) {
            var bytes = profile.buffer.slice(start, profile.buffer.writerIndex() - start);
            profile.repetitions[value.ordinal()].add(bytes);
        }
    }

    void log(ResourceLocation table, CatalogEncodingProfile total) {
        int bytes = buffer.writerIndex() - tableStart;
        var digest = sha256();
        digest.update(buffer.nioBuffer(tableStart, bytes));
        Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                .log("{}Archaeology catalog table: table={} sha256={} bytes={} header={} items={} hints={} "
                                + "path={} conditions={} functions={} children_sources_notices={} "
                                + "condition_nodes={} function_nodes={} condition_lists={} function_lists={}",
                        Constants.LOG_TAG, table, HexFormat.of().formatHex(digest.digest()), bytes,
                        sections[Section.HEADER.ordinal()], sections[Section.ITEMS.ordinal()],
                        sections[Section.HINTS.ordinal()], sections[Section.PATH.ordinal()],
                        sections[Section.CONDITIONS.ordinal()], sections[Section.FUNCTIONS.ordinal()],
                        sections[Section.CHILDREN.ordinal()], repetitions[Value.CONDITION.ordinal()],
                        repetitions[Value.FUNCTION.ordinal()], repetitions[Value.CONDITION_LIST.ordinal()],
                        repetitions[Value.FUNCTION_LIST.ordinal()]);
        for (var section : Section.values()) total.sections[section.ordinal()] += sections[section.ordinal()];
        for (var value : Value.values()) total.repetitions[value.ordinal()].merge(repetitions[value.ordinal()]);
    }

    void logTotal(int tableCountBytes, int categoryBytes, int declarationBytes) {
        Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                .log("{}Archaeology catalog body: bytes={} table_count_prefix={} categories={} declarations={} "
                                + "header={} items={} hints={} path={} conditions={} functions={} children_sources_notices={} "
                                + "condition_nodes={} function_nodes={} condition_lists={} function_lists={}",
                        Constants.LOG_TAG, buffer.writerIndex() - tableStart, tableCountBytes,
                        categoryBytes, declarationBytes,
                        sections[Section.HEADER.ordinal()], sections[Section.ITEMS.ordinal()],
                        sections[Section.HINTS.ordinal()], sections[Section.PATH.ordinal()],
                        sections[Section.CONDITIONS.ordinal()], sections[Section.FUNCTIONS.ordinal()],
                        sections[Section.CHILDREN.ordinal()], repetitions[Value.CONDITION.ordinal()],
                        repetitions[Value.FUNCTION.ordinal()], repetitions[Value.CONDITION_LIST.ordinal()],
                        repetitions[Value.FUNCTION_LIST.ordinal()]);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable in this JVM", exception);
        }
    }

    // 节点按实际写出的完整子树分组，列表包含数量前缀。各组独立估算，避免把重叠区间相加。
    // 切片只读已写区间，统计在编码结束前使用，生命周期与编码缓冲区一致。
    private static final class Repetition {
        private final Set<ByteBuf> distinct = new HashSet<>();
        private long count;
        private long bytes;
        private long uniqueBytes;

        private void add(ByteBuf encoded) {
            count++;
            bytes += encoded.readableBytes();
            if (distinct.add(encoded)) uniqueBytes += encoded.readableBytes();
        }

        private void merge(Repetition other) {
            count += other.count;
            bytes += other.bytes;
            for (var encoded : other.distinct) {
                if (distinct.add(encoded)) uniqueBytes += encoded.readableBytes();
            }
        }

        @Override
        public String toString() {
            long repeatedBytes = bytes - uniqueBytes;
            double repeatedRatio = bytes == 0 ? 0.0 : (double) repeatedBytes / bytes;
            return "{count=" + count + ", unique=" + distinct.size() + ", bytes=" + bytes
                    + ", unique_bytes=" + uniqueBytes + ", repeated_bytes=" + repeatedBytes
                    + ", repeated_ratio=" + repeatedRatio + "}";
        }
    }
}
