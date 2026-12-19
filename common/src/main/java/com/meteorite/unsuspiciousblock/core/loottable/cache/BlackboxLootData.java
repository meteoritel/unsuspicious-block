package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.cache.BlackboxProbeFingerprint.Inputs;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.Area;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage.ShardFormat;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.Dependencies;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 按表索引试抽证据，服务端线程在指纹命中或熔断时按需解码。 */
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
    private static final String READS = "reads";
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

    /** 仅查询该表已有的读集，完整空抽同样可以命中。 */
    public @Nullable BlackboxLootEvidence lookup(Inputs inputs) {
        var slot = area.slots().get(bucket(inputs.table()));
        var current = slot.read();
        for (var reads : current.reads().getOrDefault(inputs.table(), Set.of())) {
            var fingerprint = inputs.fingerprint(reads);
            if (fingerprint == null) continue;
            var entry = current.entries().get(fingerprint);
            if (entry == null) {
                continue;
            }
            var decoded = entry.evidence();
            if (decoded != null) {
                entry.accessedAt = System.currentTimeMillis();
                return decoded;
            }
            var updated = new LinkedHashMap<>(current.entries());
            updated.remove(fingerprint);
            current = updated.isEmpty() ? EMPTY : new Bucket(Map.copyOf(updated));
            slot.replace(current);
        }
        return null;
    }

    /** 按该批次实际读取的输入保存证据，普通写入由存档节拍提交。 */
    public void put(Inputs inputs, BlackboxLootEvidence evidence) {
        var fingerprint = inputs.fingerprint(evidence.dependencies());
        if (fingerprint == null) return;
        var slot = area.slots().get(bucket(inputs.table()));
        var current = slot.read();
        var body = encode(evidence);
        if (body == null) {
            return;
        }
        var existing = current.entries().get(fingerprint);
        if (existing != null && Arrays.equals(existing.body, body)) {
            return;
        }
        var updated = new LinkedHashMap<>(current.entries());
        updated.put(fingerprint, new Entry(fingerprint, evidence.dependencies(), evidence, body, System.currentTimeMillis()));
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

    /** 熔断时一并撤回尚未加载的分片中依赖该修改器的证据。 */
    public void invalidate(ResourceLocation modifier) {
        for (var slot : area.slots()) {
            var updated = new LinkedHashMap<>(slot.read().entries());
            boolean removed = updated.values().removeIf(entry -> {
                var evidence = entry.evidence();
                return evidence == null || entry.reads.nativeFull() || evidence.modifiers().contains(modifier);
            });
            if (removed) {
                slot.replace(updated.isEmpty() ? EMPTY : new Bucket(Map.copyOf(updated)));
                slot.flushPending();
            }
        }
    }

    private static int bucket(ResourceLocation table) {
        return LootCacheStorage.bucket(table.toString(), BUCKETS);
    }

    private static Bucket readBucket(CompoundTag tag, int bucket) throws IOException {
        var records = LootCacheStorage.compoundList(tag, ENTRIES);
        if (records.size() > MAX_BUCKET_ENTRIES) {
            throw new IOException("Blackbox bucket exceeds its entry budget");
        }
        var entries = new LinkedHashMap<BlackboxProbeFingerprint, Entry>();
        long bytes = 0;
        for (Tag value : records) {
            var record = (CompoundTag) value;
            var table = ResourceLocation.tryParse(record.getString("table"));
            if (table == null || !table.toString().equals(record.getString("table"))
                    || !(record.get("fingerprint") instanceof ByteArrayTag digest) || digest.size() != LootCacheDigest.BYTES
                    || !(record.get("evidence") instanceof ByteArrayTag body) || body.isEmpty() || body.size() > MAX_BODY_BYTES
                    || !record.contains(READS, Tag.TAG_BYTE)
                    || !record.contains(ACCESSED_AT, Tag.TAG_LONG) || record.getLong(ACCESSED_AT) < 0) {
                throw new IOException("Invalid blackbox bucket entry");
            }
            var fingerprint = new BlackboxProbeFingerprint(table, LootCacheDigest.fromBytes(digest.getAsByteArray()));
            bytes += entryBytes(fingerprint, body.size());
            if (bucket(table) != bucket || bytes > MAX_BUCKET_BYTES || entries.containsKey(fingerprint)) {
                throw new IOException("Blackbox bucket contains a misplaced or duplicate key or exceeds its byte budget");
            }
            var reads = Dependencies.fromMask(record.getByte(READS));
            entries.put(fingerprint, new Entry(fingerprint, reads, null, body.getAsByteArray(), record.getLong(ACCESSED_AT)));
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
            record.putByte(READS, (byte) entry.reads.mask());
            record.putByteArray("evidence", entry.body);
            record.putLong(ACCESSED_AT, entry.accessedAt);
            records.add(record);
        }
        tag.put(ENTRIES, records);
        return tag;
    }

    private static byte @Nullable [] encode(BlackboxLootEvidence evidence) {
        if (evidence.experiments().size() > MAX_EVIDENCE_ENTRIES
                || evidence.discoveries().size() > MAX_EVIDENCE_ENTRIES
                || evidence.modifiers().size() > MAX_EVIDENCE_ENTRIES) {
            return null;
        }
        var buffer = new FriendlyByteBuf(Unpooled.buffer(256, MAX_BODY_BYTES));
        try {
            buffer.writeEnum(evidence.batch().status());
            buffer.writeVarInt(evidence.batch().draws());
            buffer.writeBoolean(evidence.batch().fullCoverage());
            buffer.writeCollection(evidence.modifiers(), FriendlyByteBuf::writeResourceLocation);
            buffer.writeVarInt(evidence.discoveries().size());
            for (var signature : evidence.discoveries()) {
                buffer.writeResourceLocation(signature.itemId());
                buffer.writeUtf(Objects.requireNonNull(signature.similarInjectionSource()), MAX_TEXT_LENGTH);
                buffer.writeBoolean(evidence.enchanted().contains(signature));
                var children = evidence.childSources().getOrDefault(signature.toStoredKey(), List.of());
                buffer.writeCollection(children, FriendlyByteBuf::writeResourceLocation);
            }
            writeExperiments(buffer, evidence);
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

    // 同一批次的所有目标共享环境层与分母。逐目标只保存命中、可能命中和数量。
    private static void writeExperiments(FriendlyByteBuf buffer, BlackboxLootEvidence evidence) {
        var experiments = evidence.experiments();
        buffer.writeVarInt(experiments.size());
        if (experiments.isEmpty()) {
            return;
        }

        var strata = experiments.values().iterator().next();
        buffer.writeCollection(strata, (out, layer) -> {
            out.writeResourceLocation(layer.biome());
            out.writeVarInt(layer.region());
            out.writeVarInt(layer.draws());
        });
        for (var entry : experiments.entrySet()) {
            buffer.writeUtf(entry.getKey(), MAX_TEXT_LENGTH);
            buffer.writeBoolean(evidence.affected().contains(entry.getKey()));
            for (var layer : entry.getValue()) {
                buffer.writeVarInt(layer.confirmed());
                buffer.writeVarInt(layer.possible());
                buffer.writeVarLong(layer.quantity());
            }
        }
    }

    private static BlackboxLootEvidence decode(byte[] data, Dependencies reads) {
        var buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
        try {
            var status = buffer.readEnum(BlackboxLootEvidence.Status.class);
            var batch = new BlackboxLootEvidence.Batch(status, buffer.readVarInt(), buffer.readBoolean());
            if (!batch.persistable()) {
                throw new DecoderException("Invalid blackbox completion");
            }
            var modifiers = new LinkedHashSet<ResourceLocation>();
            for (int index = 0, count = readCount(buffer); index < count; index++) {
                if (!modifiers.add(buffer.readResourceLocation())) {
                    throw new DecoderException("Duplicate blackbox modifier");
                }
            }
            var paths = new LinkedHashMap<String, List<ResourceLocation>>();
            var discoveries = new LinkedHashSet<LootResultSignature>();
            var enchanted = new LinkedHashSet<LootResultSignature>();
            for (int index = 0, count = readCount(buffer); index < count; index++) {
                var item = buffer.readResourceLocation();
                var owner = buffer.readUtf(MAX_TEXT_LENGTH);
                if (!BuiltInRegistries.ITEM.containsKey(item) || owner.isEmpty()
                        || ResourceLocation.tryBuild(owner, "source") == null) {
                    throw new DecoderException("Invalid blackbox item signature");
                }
                var signature = LootResultSignature.similarInjection(item, owner);
                if (!discoveries.add(signature)) {
                    throw new DecoderException("Duplicate blackbox item");
                }
                if (buffer.readBoolean()) {
                    enchanted.add(signature);
                }
                var ids = new ArrayList<ResourceLocation>();
                for (int remaining = readCount(buffer); remaining > 0; remaining--) {
                    ids.add(buffer.readResourceLocation());
                }
                if (!ids.isEmpty()) {
                    paths.put(signature.toStoredKey(), List.copyOf(ids));
                }
            }
            var experiments = new LinkedHashMap<String, List<Probability.Layer>>();
            var affected = new LinkedHashSet<String>();
            readExperiments(buffer, batch.draws(), experiments, affected);
            var children = LootMeasurementCodec.readComposition(buffer);
            if (buffer.isReadable() || modifiers.isEmpty()) {
                throw new DecoderException("Invalid blackbox evidence");
            }
            return new BlackboxLootEvidence(discoveries, enchanted, modifiers, experiments, affected, batch, reads, paths, children);
        } finally {
            buffer.release();
        }
    }

    private static void readExperiments(FriendlyByteBuf buffer, int draws, Map<String, List<Probability.Layer>> experiments,
                                        Set<String> affected) {
        int targets = readCount(buffer);
        if (targets == 0) {
            return;
        }

        record Stratum(ResourceLocation biome, int region, int draws) {}
        var strata = new ArrayList<Stratum>();
        for (int remaining = readCount(buffer); remaining > 0; remaining--) {
            strata.add(new Stratum(buffer.readResourceLocation(), buffer.readVarInt(), buffer.readVarInt()));
        }
        if (strata.stream().mapToLong(Stratum::draws).sum() != draws) {
            throw new DecoderException("Invalid blackbox draw count");
        }

        for (int index = 0; index < targets; index++) {
            String key = buffer.readUtf(MAX_TEXT_LENGTH);
            if (buffer.readBoolean()) {
                affected.add(key);
            }
            var layers = new ArrayList<Probability.Layer>(strata.size());
            for (var stratum : strata) {
                layers.add(new Probability.Layer(stratum.biome(), stratum.region(), buffer.readVarInt(), buffer.readVarInt(),
                        stratum.draws(), buffer.readVarLong(), 0, 0, -1, null));
            }
            if (experiments.putIfAbsent(key, layers) != null) {
                throw new DecoderException("Duplicate blackbox target");
            }
        }
    }

    private static int readCount(FriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > MAX_EVIDENCE_ENTRIES || count > buffer.readableBytes()) {
            throw new DecoderException("Blackbox collection exceeds its entry budget");
        }
        return count;
    }

    private static long entryBytes(BlackboxProbeFingerprint fingerprint, int length) {
        return (long) ENTRY_OVERHEAD + fingerprint.table().toString().length() + length;
    }

    record Bucket(Map<BlackboxProbeFingerprint, Entry> entries, Map<ResourceLocation, Set<Dependencies>> reads) {
        Bucket(Map<BlackboxProbeFingerprint, Entry> entries) {
            this(entries, new HashMap<>());
            for (var entry : entries.values()) {
                reads.computeIfAbsent(entry.fingerprint.table(), ignored -> new LinkedHashSet<>()).add(entry.reads);
            }
        }
    }

    private static final class Entry {
        private final BlackboxProbeFingerprint fingerprint;
        private final Dependencies reads;
        private @Nullable BlackboxLootEvidence evidence;
        private final byte[] body;
        private long accessedAt;

        private Entry(BlackboxProbeFingerprint fingerprint, Dependencies reads, @Nullable BlackboxLootEvidence evidence,
                      byte[] body, long accessedAt) {
            this.fingerprint = fingerprint;
            this.reads = reads;
            this.evidence = evidence;
            this.body = body;
            this.accessedAt = accessedAt;
        }

        private @Nullable BlackboxLootEvidence evidence() {
            if (evidence != null) {
                return evidence;
            }
            try {
                evidence = decode(body, reads);
                return evidence;
            } catch (DecoderException | IllegalArgumentException | IndexOutOfBoundsException invalid) {
                Constants.LOG.warn("{}Ignoring invalid blackbox evidence: table={} key={}", Constants.LOG_TAG,
                        fingerprint.table(), fingerprint.digest(), invalid);
                return null;
            }
        }

        private long bytes() {
            return entryBytes(fingerprint, body.length);
        }
    }
}
