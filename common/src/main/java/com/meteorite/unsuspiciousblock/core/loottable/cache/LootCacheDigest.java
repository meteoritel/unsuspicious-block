package com.meteorite.unsuspiciousblock.core.loottable.cache;

import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.NotNull;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Consumer;

/** 将具名缓存输入规约为不可变的 256 位值，避免保留展开后的规则树。 */
public record LootCacheDigest(long first, long second, long third, long fourth) implements Comparable<LootCacheDigest> {
    static final int BYTES = 32;

    /** 按固定端序恢复已通过长度校验的分片摘要。 */
    static LootCacheDigest fromBytes(byte[] bytes) {
        var buffer = ByteBuffer.wrap(bytes);
        return new LootCacheDigest(buffer.getLong(), buffer.getLong(), buffer.getLong(), buffer.getLong());
    }

    byte[] bytes() {
        return ByteBuffer.allocate(BYTES).putLong(first).putLong(second).putLong(third).putLong(fourth).array();
    }

    /** 复用相同规范编码计算单个结构值的摘要。 */
    public static LootCacheDigest of(Tag value) {
        return of(writer -> writer.tag(value));
    }

    /** 调用方按其语义顺序馈入字段，各字段的边界由长度或定宽编码保留。 */
    public static LootCacheDigest of(Consumer<Writer> encode) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
        encode.accept(new Writer(digest));
        return fromBytes(digest.digest());
    }

    /** 按无符号字节序比较，供事件等无序集合规范排序。 */
    @Override
    public int compareTo(LootCacheDigest other) {
        int order = Long.compareUnsigned(first, other.first);
        if (order != 0) return order;
        order = Long.compareUnsigned(second, other.second);
        if (order != 0) return order;
        order = Long.compareUnsigned(third, other.third);
        return order != 0 ? order : Long.compareUnsigned(fourth, other.fourth);
    }

    /** 提供稳定的十六进制诊断标识。 */
    @Override
    public @NotNull String toString() {
        return HexFormat.of().formatHex(bytes());
    }

    /** 直接向 SHA-256 写入规范值，字符串按 UTF-16 码元定界以保留所有 Java 字符串。 */
    public static final class Writer {
        private final MessageDigest digest;
        private final byte[] scratch = new byte[Long.BYTES];
        private final ByteBuffer buffer = ByteBuffer.wrap(scratch);

        private Writer(MessageDigest digest) {
            this.digest = digest;
        }

        /** 使用定宽大端表示，供有序集合记录长度。 */
        public void integer(int value) {
            buffer.putInt(0, value);
            digest.update(scratch, 0, Integer.BYTES);
        }

        private void longValue(long value) {
            buffer.putLong(0, value);
            digest.update(scratch);
        }

        /** 为具名字段保留长度边界，避免不同字段组合产生相同字节串。 */
        public void text(String value) {
            integer(value.length());
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                digest.update((byte) (character >>> Byte.SIZE));
                digest.update((byte) character);
            }
        }

        /** 按定宽值合并已计算的子摘要。 */
        public void digest(LootCacheDigest value) {
            longValue(value.first);
            longValue(value.second);
            longValue(value.third);
            longValue(value.fourth);
        }

        /** 映射按名称排序，列表保留规则执行顺序，并保留 NBT 的数值类型。 */
        @SuppressWarnings("DataFlowIssue") // 键来自当前复合标签，无并发修改。
        public void tag(Tag value) {
            digest.update(value.getId());
            switch (value) {
                case CompoundTag compound -> {
                    integer(compound.size());
                    for (String key : compound.getAllKeys().stream().sorted().toList()) {
                        text(key);
                        tag(compound.get(key));
                    }
                }
                case ListTag list -> {
                    integer(list.size());
                    list.forEach(this::tag);
                }
                case StringTag string -> text(string.getAsString());
                case ByteTag number -> digest.update(number.getAsByte());
                case ShortTag number -> integer(number.getAsShort());
                case IntTag number -> integer(number.getAsInt());
                case LongTag number -> longValue(number.getAsLong());
                case FloatTag number -> integer(Float.floatToIntBits(number.getAsFloat()));
                case DoubleTag number -> longValue(Double.doubleToLongBits(number.getAsDouble()));
                case ByteArrayTag array -> {
                    integer(array.size());
                    digest.update(array.getAsByteArray());
                }
                case IntArrayTag array -> {
                    integer(array.size());
                    for (int element : array.getAsIntArray()) integer(element);
                }
                case LongArrayTag array -> {
                    integer(array.size());
                    for (long element : array.getAsLongArray()) longValue(element);
                }
                case EndTag ignored -> { }
                default -> throw new IllegalArgumentException("Unsupported cache input tag " + value.getId());
            }
        }
    }
}
