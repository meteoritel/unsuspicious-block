package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.Dependencies;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Area;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.ShardFormat;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootMeasurementCodec;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.List;

/** 保存常规场景已收敛的黑箱试抽证据，服务端线程按需读写。 */
public final class BlackboxLootData {
    private static final int BUCKETS = 4;
    private static final int MAX_BUCKET_BYTES = 1024 * 1024;
    private static final int MAX_BUCKET_ENTRIES = 512;
    private static final int ENTRY_OVERHEAD = 160;
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final int MAX_EVIDENCE_ENTRIES = 4096;
    private static final int MAX_TEXT_LENGTH = 512;
    private static final String ENTRIES = "entries";
    private static final String ACCESSED_AT = "accessed_at";
    private static final Comparator<Entry> COLDEST = Comparator.comparingLong(entry -> entry.accessedAt);
    private static final Bucket EMPTY = new Bucket(Map.of());
    static final ShardFormat<Bucket> FORMAT = new ShardFormat<>("blackbox", BlackboxProbeFingerprint.FORMAT_VERSION,
            BUCKETS, MAX_BUCKET_BYTES, EMPTY, BlackboxLootData::readBucket, BlackboxLootData::writeBucket);

    private final Area<Bucket> area;

    BlackboxLootData(Area<Bucket> area) {
        this.area = area;
    }

    /** 所有维度共用同一证据区，目标维度参与指纹。 */
    public static BlackboxLootData get(MinecraftServer server) {
        return LootCacheStorage.get(server).blackbox();
    }

    /** 恢复已收敛的证据，空产出也返回一条有效记录；按需解码并局部隔离损坏载荷。 */
    public @Nullable BlackboxLootEvidence lookup(BlackboxProbeFingerprint fingerprint) {
        var slot = area.slots().get(bucket(fingerprint));
        var current = slot.read();
        var entry = current.entries().get(fingerprint);
        if (entry == null) {
            return null;
        }
        var decoded = entry.evidence();
        if (decoded == null) {
            var updated = new LinkedHashMap<>(current.entries());
            updated.remove(fingerprint);
            slot.replace(updated.isEmpty() ? EMPTY : new Bucket(Map.copyOf(updated)));
            return null;
        }
        entry.accessedAt = System.currentTimeMillis();
        return decoded;
    }

    /** 登记经过调用方收敛校验的证据，普通写入由存档节拍提交。 */
    public void put(BlackboxProbeFingerprint fingerprint, BlackboxLootEvidence evidence) {
        var slot = area.slots().get(bucket(fingerprint));
        var current = slot.read();
        var body = encode(evidence);
        if (body == null) {
            return;
        }
        var existing = current.entries().get(fingerprint);
        if (existing != null && existing.matchesBody(body)) {
            return;
        }
        var updated = new LinkedHashMap<>(current.entries());
        updated.put(fingerprint, new Entry(fingerprint, evidence, body, System.currentTimeMillis()));
        long bytes = updated.values().stream().mapToLong(Entry::bytes).sum();
        while (updated.size() > MAX_BUCKET_ENTRIES || bytes > MAX_BUCKET_BYTES) {
            var victim = updated.values().stream().min(COLDEST).orElseThrow();
            updated.remove(victim.fingerprint);
            bytes -= victim.bytes();
        }
        if (updated.containsKey(fingerprint)) {
            slot.replace(new Bucket(Map.copyOf(updated)));
        }
    }

    /** 熔断立即提交受影响的桶，包含尚未读入内存的证据。 */
    public void invalidate(ResourceLocation modifier) {
        for (var slot : area.slots()) {
            var current = slot.read();
            var updated = new LinkedHashMap<>(current.entries());
            if (updated.values().removeIf(entry -> {
                var decoded = entry.evidence();
                return decoded == null || decoded.modifiers().contains(modifier);
            })) {
                slot.replace(updated.isEmpty() ? EMPTY : new Bucket(Map.copyOf(updated)));
            }
            slot.flushPending();
        }
    }

    private static int bucket(BlackboxProbeFingerprint fingerprint) {
        return LootCacheStorage.bucket(fingerprint.table().toString(), BUCKETS);
    }

    private static Bucket readBucket(CompoundTag tag, int bucket) throws IOException {
        var records = LootCacheStorage.compoundList(tag, ENTRIES);
        if (records.size() > MAX_BUCKET_ENTRIES) {
            throw new IOException("Blackbox bucket exceeds its entry budget");
        }
        var keys = new LinkedHashSet<BlackboxProbeFingerprint>();
        var entries = new LinkedHashMap<BlackboxProbeFingerprint, Entry>();
        long bytes = 0;
        for (Tag value : records) {
            var record = (CompoundTag) value;
            var table = ResourceLocation.tryParse(record.getString("table"));
            if (table == null || !table.toString().equals(record.getString("table"))
                    || !(record.get("fingerprint") instanceof ByteArrayTag digest) || digest.size() != LootCacheDigest.BYTES
                    || !(record.get("evidence") instanceof ByteArrayTag body) || body.isEmpty() || body.size() > MAX_BODY_BYTES
                    || !record.contains(ACCESSED_AT, Tag.TAG_LONG) || record.getLong(ACCESSED_AT) < 0) {
                throw new IOException("Invalid blackbox bucket entry");
            }
            var fingerprint = new BlackboxProbeFingerprint(table, LootCacheDigest.fromBytes(digest.getAsByteArray()));
            bytes += entryBytes(fingerprint, body.size());
            if (bucket(fingerprint) != bucket || bytes > MAX_BUCKET_BYTES || !keys.add(fingerprint)) {
                throw new IOException("Blackbox bucket contains a misplaced or duplicate key or exceeds its byte budget");
            }
            var data = body.getAsByteArray();
            entries.put(fingerprint, new Entry(fingerprint, null, data, record.getLong(ACCESSED_AT)));
        }
        return entries.isEmpty() ? EMPTY : new Bucket(Map.copyOf(entries));
    }

    private static CompoundTag writeBucket(Bucket bucket) {
        var tag = new CompoundTag();
        var records = new ListTag();
        for (var entry : bucket.entries().values()) {
            var record = new CompoundTag();
            record.putString("table", entry.fingerprint.table().toString());
            record.putByteArray("fingerprint", entry.fingerprint.digest().bytes());
            record.putByteArray("evidence", entry.body);
            record.putLong(ACCESSED_AT, entry.accessedAt);
            records.add(record);
        }
        tag.put(ENTRIES, records);
        return tag;
    }

    private static byte @Nullable [] encode(BlackboxLootEvidence evidence) {
        if (evidence.discoveries().size() > MAX_EVIDENCE_ENTRIES
                || evidence.modifiers().size() > MAX_EVIDENCE_ENTRIES) {
            return null;
        }
        var buffer = new FriendlyByteBuf(Unpooled.buffer(256, MAX_BODY_BYTES));
        try {
            var reads = evidence.dependencies();
            buffer.writeBoolean(reads.tool()).writeBoolean(reads.luck()).writeBoolean(reads.biome())
                    .writeBoolean(reads.origin());
            buffer.writeEnum(evidence.batch().status());
            buffer.writeVarInt(evidence.batch().draws());
            buffer.writeVarInt(evidence.childSources().size());
            evidence.childSources().forEach((key, ids) -> {
                buffer.writeUtf(key, MAX_TEXT_LENGTH);
                buffer.writeCollection(ids, FriendlyByteBuf::writeResourceLocation);
            });
            buffer.writeVarInt(evidence.modifiers().size());
            for (var modifier : evidence.modifiers().stream().sorted().toList()) {
                buffer.writeUtf(modifier.toString(), MAX_TEXT_LENGTH);
            }
            buffer.writeVarInt(evidence.discoveries().size());
            evidence.discoveries().stream().map(LootResultSignature::toStoredKey).sorted()
                    .forEach(key -> buffer.writeUtf(key, MAX_TEXT_LENGTH));
            buffer.writeVarInt(evidence.experiments().size());
            for (var entry : new TreeMap<>(evidence.experiments()).entrySet()) {
                buffer.writeUtf(entry.getKey(), MAX_TEXT_LENGTH);
                buffer.writeBoolean(evidence.affected().contains(entry.getKey()));
                buffer.writeCollection(entry.getValue(), LootMeasurementCodec::writeLayer);
            }
            LootMeasurementCodec.writeComposition(buffer, evidence.children());
            var bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return bytes;
        } catch (IndexOutOfBoundsException | EncoderException oversized) {
            return null;
        } finally {
            buffer.release();
        }
    }

    private static BlackboxLootEvidence decode(byte[] data) {
        var buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
        try {
            var reads = new Dependencies(buffer.readBoolean(), buffer.readBoolean(), buffer.readBoolean(), buffer.readBoolean());
            var status = buffer.readEnum(BlackboxLootEvidence.Status.class);
            var batch = new BlackboxLootEvidence.Batch(status, buffer.readVarInt(), true);
            if (!batch.reusable() || status == BlackboxLootEvidence.Status.NEW_EDGE) {
                throw new DecoderException("Invalid blackbox completion");
            }
            var paths = new LinkedHashMap<String, List<ResourceLocation>>();
            for (int index = 0, count = readCount(buffer); index < count; index++) {
                String key = buffer.readUtf(MAX_TEXT_LENGTH);
                var ids = new ArrayList<ResourceLocation>();
                for (int remaining = readCount(buffer); remaining > 0; remaining--) ids.add(buffer.readResourceLocation());
                if (ids.isEmpty() || paths.put(key, List.copyOf(ids)) != null) {
                    throw new DecoderException("Invalid blackbox child sources");
                }
            }
            var modifiers = new LinkedHashSet<ResourceLocation>();
            for (int index = 0, count = readCount(buffer); index < count; index++) {
                var modifier = readIdentifier(buffer);
                if (!modifiers.add(modifier)) {
                    throw new DecoderException("Duplicate blackbox modifier");
                }
            }
            var discoveries = new LinkedHashSet<LootResultSignature>();
            for (int index = 0, count = readCount(buffer); index < count; index++) {
                String key = buffer.readUtf(MAX_TEXT_LENGTH);
                var signature = LootResultSignature.fromStoredKey(key);
                if (signature == null || !key.equals(signature.toStoredKey())
                        || invalidSource(signature.similarInjectionSource())
                        || !BuiltInRegistries.ITEM.containsKey(signature.itemId())
                        || !discoveries.add(signature)) {
                    throw new DecoderException("Invalid blackbox item signature");
                }
            }
            var experiments = new LinkedHashMap<String, List<Probability.Layer>>();
            var affected = new LinkedHashSet<String>();
            for (int index = 0, count = readCount(buffer); index < count; index++) {
                String key = buffer.readUtf(MAX_TEXT_LENGTH);
                if (buffer.readBoolean()) affected.add(key);
                int size = readCount(buffer);
                var layers = new ArrayList<Probability.Layer>(size);
                for (int layer = 0; layer < size; layer++) layers.add(LootMeasurementCodec.readLayer(buffer));
                long draws = layers.stream().mapToLong(Probability.Layer::draws).sum();
                if (draws != batch.draws() || experiments.putIfAbsent(key, layers) != null) {
                    throw new DecoderException("Invalid experiment layers");
                }
            }
            var children = LootMeasurementCodec.readComposition(buffer);
            if (buffer.isReadable() || modifiers.isEmpty()) {
                throw new DecoderException("Invalid blackbox evidence");
            }
            return new BlackboxLootEvidence(discoveries, modifiers, experiments, affected, batch, reads, paths, children);
        } finally {
            buffer.release();
        }
    }

    private static int readCount(FriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > MAX_EVIDENCE_ENTRIES || count > buffer.readableBytes()) {
            throw new DecoderException("Blackbox collection exceeds its entry budget");
        }
        return count;
    }

    private static ResourceLocation readIdentifier(FriendlyByteBuf buffer) {
        String value = buffer.readUtf(MAX_TEXT_LENGTH);
        var id = ResourceLocation.tryParse(value);
        if (id == null || !value.equals(id.toString())) {
            throw new DecoderException("Invalid blackbox identifier");
        }
        return id;
    }

    private static boolean invalidSource(@Nullable String source) {
        return source == null || source.isEmpty() || ResourceLocation.tryBuild(source, "source") == null;
    }

    private static long entryBytes(BlackboxProbeFingerprint fingerprint, int length) {
        return (long) ENTRY_OVERHEAD + fingerprint.table().toString().length() + length;
    }

    record Bucket(Map<BlackboxProbeFingerprint, Entry> entries) {}

    private static final class Entry {
        private final BlackboxProbeFingerprint fingerprint;
        private @Nullable BlackboxLootEvidence evidence;
        private final byte[] body;
        private long accessedAt;

        private Entry(BlackboxProbeFingerprint fingerprint, @Nullable BlackboxLootEvidence evidence, byte[] body, long accessedAt) {
            this.fingerprint = fingerprint;
            this.evidence = evidence;
            this.body = body;
            this.accessedAt = accessedAt;
        }

        private @Nullable BlackboxLootEvidence evidence() {
            if (evidence != null) {
                return evidence;
            }
            try {
                evidence = decode(body);
                return evidence;
            } catch (DecoderException | IllegalArgumentException | IndexOutOfBoundsException invalid) {
                Constants.LOG.warn("{}Ignoring invalid blackbox evidence: table={} key={}", Constants.LOG_TAG,
                        fingerprint.table(), fingerprint.digest(), invalid);
                return null;
            }
        }

        private boolean matchesBody(byte[] candidate) {
            return Arrays.equals(body, candidate);
        }

        private long bytes() {
            return entryBytes(fingerprint, body.length);
        }
    }
}
