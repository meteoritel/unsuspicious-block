package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Call;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Composition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Reading;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Trigger;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.RemovalCodec;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.Nullable;

/** 持久化最终证据，展示提示由当代目录读取测量后重新派生。 */
public final class LootMeasurementCodec {
    /** 限制每条独立测量的解码分配。 */
    public static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_ENTRIES = 16384;
    private static final int EXACT = 0;
    private static final int INTERVAL = 1;
    private static final int BASELINE = 2;
    private static final int SAMPLED = 3;
    private static final int UNKNOWN = 4;
    private static final int EXCLUDED = 5;
    private static final int ESTIMATED = 6;

    private LootMeasurementCodec() {}

    /** 用定宽概率值和有界集合编码，避免浮点证据在重启后改变。 */
    public static byte @Nullable [] encode(SimulationMeasurement value) {
        var out = new FriendlyByteBuf(Unpooled.buffer(256, MAX_BYTES));
        try {
            writeMap(out, value.itemProbabilities(), LootMeasurementCodec::writeText, LootMeasurementCodec::writeProbability);
            writeMap(out, value.childProbabilities(), FriendlyByteBuf::writeResourceLocation, LootMeasurementCodec::writeProbability);
            writeMap(out, value.groupProbabilities(), LootMeasurementCodec::writeText, LootMeasurementCodec::writeProbability);
            writeList(out, value.discoveredSignatures().keySet(), LootMeasurementCodec::writeText);
            writeList(out, value.discoveredDirectly(), LootMeasurementCodec::writeText);
            writeMap(out, value.discoveredChildSources(), LootMeasurementCodec::writeText,
                    (buf, ids) -> writeList(buf, ids, FriendlyByteBuf::writeResourceLocation));
            writeMap(out, value.discoveredInlineSources(), LootMeasurementCodec::writeText,
                    (buf, names) -> writeList(buf, names, LootMeasurementCodec::writeText));
            writeMap(out, value.identityProbabilities(), FriendlyByteBuf::writeResourceLocation, LootMeasurementCodec::writeProbability);
            writeMap(out, value.callProbabilities(), FriendlyByteBuf::writeResourceLocation, (buf, calls) ->
                    writeMap(buf, calls, LootInvocationCodec.ADDRESS::encode, LootMeasurementCodec::writeProbability));
            writeMap(out, value.causes(), LootMeasurementCodec::writeText,
                    (buf, causes) -> writeList(buf, causes, LootMeasurementCodec::writeCause));
            out.writeBoolean(value.possibleUnlisted());
            RemovalCodec.write(out, value.itemProbabilities().keySet(), value.removals());
            out.writeBoolean(value.excludedEntries());
            var bytes = new byte[out.readableBytes()];
            out.readBytes(bytes);
            return bytes;
        } catch (IndexOutOfBoundsException | EncoderException overBudget) {
            return null;
        } finally {
            out.release();
        }
    }

    /** 验证磁盘输入中的概率、签名、键唯一性与读入边界后才交还测量。 */
    public static SimulationMeasurement decode(byte[] bytes) {
        var in = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
        try {
            var items = readMap(in, LootMeasurementCodec::readText, LootMeasurementCodec::readEvidence);
            var children = readMap(in, FriendlyByteBuf::readResourceLocation, LootMeasurementCodec::readEvidence);
            var groups = readMap(in, LootMeasurementCodec::readText, LootMeasurementCodec::readEvidence);
            var discoveries = new LinkedHashMap<String, LootResultSignature>();
            for (var key : readList(in, LootMeasurementCodec::readText)) {
                if (discoveries.putIfAbsent(key, readSignature(key)) != null || !items.containsKey(key)) {
                    throw new DecoderException("Invalid measured discovery");
                }
            }
            var listedDirect = readList(in, LootMeasurementCodec::readText);
            var direct = new LinkedHashSet<>(listedDirect);
            var childSources = readMap(in, LootMeasurementCodec::readText,
                    buf -> readList(buf, FriendlyByteBuf::readResourceLocation));
            var inlineSources = readMap(in, LootMeasurementCodec::readText,
                    buf -> readList(buf, LootMeasurementCodec::readText));
            var identities = readMap(in, FriendlyByteBuf::readResourceLocation, LootMeasurementCodec::readEvidence);
            var calls = readMap(in, FriendlyByteBuf::readResourceLocation, buf ->
                    readMap(buf, LootInvocationCodec.ADDRESS::decode, LootMeasurementCodec::readProbability));
            var causes = readMap(in, LootMeasurementCodec::readText, buf -> readList(buf, LootMeasurementCodec::readCause));
            var reading = new SimulationMeasurement(items, children, groups, discoveries, direct, childSources, inlineSources,
                    in.readBoolean(), identities, calls, causes, RemovalCodec.read(in, items.keySet()), in.readBoolean());
            if (in.isReadable()) throw new DecoderException("Trailing measurement bytes");
            for (var key : reading.removals().keySet()) {
                if (items.get(key).level() != Probability.Level.IMPOSSIBLE) throw new DecoderException("Invalid removal evidence");
            }
            if (direct.size() != listedDirect.size() || !items.keySet().containsAll(direct)
                    || !items.keySet().containsAll(childSources.keySet())
                    || !items.keySet().containsAll(inlineSources.keySet())
                    || calls.entrySet().stream().anyMatch(group -> group.getValue().keySet().stream()
                            .anyMatch(address -> !address.tableId().equals(group.getKey())))) {
                throw new DecoderException("Invalid measurement sources or call group");
            }
            items.keySet().forEach(LootMeasurementCodec::readSignature);
            return reading;
        } finally {
            in.release();
        }
    }

    private static LootResultSignature readSignature(String key) {
        var signature = LootResultSignature.fromStoredKey(key);
        if (signature == null || !signature.toStoredKey().equals(key)) throw new DecoderException("Invalid measured signature");
        return signature;
    }

    private static void writeCause(FriendlyByteBuf out, ObservationCause cause) {
        out.writeEnum(cause.reason());
        writeText(out, cause.stage());
        LootInvocationCodec.writePath(out, cause.path());
        writeText(out, cause.operation());
    }

    private static ObservationCause readCause(FriendlyByteBuf in) {
        return new ObservationCause(in.readEnum(UnknownReason.class), readText(in),
                LootInvocationCodec.readPath(in), readText(in));
    }

    /** 缓存和场景正文共享相同的分层统计字段。 */
    public static void writeLayer(FriendlyByteBuf out, Probability.Layer layer) {
        out.writeResourceLocation(layer.biome());
        out.writeVarInt(layer.region());
        out.writeVarInt(layer.confirmed());
        out.writeVarInt(layer.possible());
        out.writeVarInt(layer.draws());
        out.writeVarLong(layer.quantity());
        out.writeVarInt(layer.prefix());
        out.writeVarInt(layer.retained());
        out.writeDouble(layer.prefixMass());
        out.writeBoolean(layer.confidence() != null);
        if (layer.confidence() != null) out.writeDouble(layer.confidence().lower()).writeDouble(layer.confidence().upper());
    }

    /** 恢复独立确认批的计数，交由领域类型校验。 */
    public static Probability.Layer readLayer(FriendlyByteBuf in) {
        return new Probability.Layer(in.readResourceLocation(), in.readVarInt(), in.readVarInt(), in.readVarInt(),
                in.readVarInt(), in.readVarLong(), in.readVarInt(), in.readVarInt(), in.readDouble(),
                in.readBoolean() ? new Probability.Confidence(in.readDouble(), in.readDouble()) : null);
    }

    /** 黑箱分片独占原始联合计数，测量与网络只复用概率值的编码。 */
    public static void writeComposition(FriendlyByteBuf out, Composition composition) {
        out.writeCollection(composition.triggers(), (buffer, trigger) -> {
            buffer.writeResourceLocation(trigger.biome());
            buffer.writeVarInt(trigger.region());
            buffer.writeVarInt(trigger.hits());
            buffer.writeVarInt(trigger.draws());
            buffer.writeBoolean(trigger.predeclared());
            buffer.writeDouble(trigger.confidence().lower()).writeDouble(trigger.confidence().upper());
            buffer.writeVarInt(trigger.counts().size());
            trigger.counts().forEach((call, count) -> {
                buffer.writeResourceLocation(call.modifier());
                buffer.writeResourceLocation(call.child().tableId());
                buffer.writeEnum(call.child().callMode());
                buffer.writeEnum(call.child().context());
                buffer.writeVarInt(count);
            });
        });
        out.writeVarInt(composition.readings().size());
        composition.readings().forEach((key, reading) -> {
            out.writeUtf(key);
            writeProbability(out, reading.estimate());
            out.writeDouble(reading.confidence().lower()).writeDouble(reading.confidence().upper());
        });
    }

    /** 集合长度以分片剩余字节校验，调用向量不裁剪。 */
    public static Composition readComposition(FriendlyByteBuf in) {
        var triggers = new ArrayList<Trigger>();
        for (int remaining = compositionSize(in); remaining > 0; remaining--) {
            var biome = in.readResourceLocation();
            int region = in.readVarInt();
            int hits = in.readVarInt();
            int draws = in.readVarInt();
            boolean predeclared = in.readBoolean();
            var confidence = new Probability.Confidence(in.readDouble(), in.readDouble());
            var vector = new LinkedHashMap<Call, Integer>();
            for (int keys = compositionSize(in); keys > 0; keys--) {
                var modifier = in.readResourceLocation();
                var child = new ChildCallKey(in.readResourceLocation(), in.readEnum(LootCallSite.Kind.class),
                        in.readEnum(ChildCallKey.ChildContextKey.class));
                int count = in.readVarInt();
                if (count <= 0 || !child.context().supported() || vector.put(new Call(modifier, child), count) != null) {
                    throw new DecoderException("Invalid child call vector");
                }
            }
            triggers.add(new Trigger(biome, region, vector, hits, draws, predeclared, confidence));
        }
        var readings = new LinkedHashMap<String, Reading>();
        for (int remaining = compositionSize(in); remaining > 0; remaining--) {
            String key = in.readUtf();
            var reading = new Reading(readEvidence(in), new Probability.Confidence(in.readDouble(), in.readDouble()));
            if (readings.put(key, reading) != null) throw new DecoderException("Duplicate child probability");
        }
        return new Composition(triggers, readings);
    }

    private static int compositionSize(FriendlyByteBuf in) {
        int count = in.readVarInt();
        if (count < 0 || count > in.readableBytes()) throw new DecoderException("Invalid child evidence length");
        return count;
    }

    private static void writeProbability(FriendlyByteBuf out, Probability value) {
        switch (value) {
            case Probability.Exact(var fraction) -> out.writeByte(EXACT).writeDouble(fraction);
            case Probability.Interval interval -> {
                out.writeByte(INTERVAL);
                writeInterval(out, interval);
            }
            case Probability.Baseline(var lower, var upper, var reason, var reference, var excluded, var range, var estimated) -> {
                out.writeByte(BASELINE).writeDouble(lower).writeDouble(upper);
                out.writeEnum(reason);
                out.writeNullable(reference, FriendlyByteBuf::writeEnum);
                writeList(out, excluded, FriendlyByteBuf::writeResourceLocation);
                out.writeNullable(range, LootMeasurementCodec::writeInterval);
                out.writeBoolean(estimated);
            }
            case Probability.Estimated(var lower, var upper) -> out.writeByte(ESTIMATED).writeDouble(lower).writeDouble(upper);
            case Probability.Sampled(var hits, var draws, var confidence) -> {
                out.writeByte(SAMPLED);
                out.writeVarInt(hits);
                out.writeVarInt(draws);
                out.writeNullable(confidence, (buf, range) -> buf.writeDouble(range.lower()).writeDouble(range.upper()));
            }
            case Probability.Unknown(var reason) -> {
                out.writeByte(UNKNOWN);
                out.writeEnum(reason);
            }
            case Probability.Excluded ignored -> out.writeByte(EXCLUDED);
            case Probability.Joint ignored -> throw new IllegalArgumentException("Experiments use the blackbox store");
            case Probability.Witness ignored -> throw new IllegalArgumentException("Runtime observations belong to the observation store");
            case Probability.NeedsCondition ignored -> throw new IllegalArgumentException("Display hints belong to the current catalog");
        }
    }

    private static Probability readProbability(FriendlyByteBuf in) {
        return switch (in.readUnsignedByte()) {
            case EXACT -> new Probability.Exact(in.readDouble());
            case INTERVAL -> readInterval(in);
            case BASELINE -> new Probability.Baseline(in.readDouble(), in.readDouble(), in.readEnum(UnknownReason.class),
                    in.readNullable(buf -> buf.readEnum(UnknownReason.class)),
                    readList(in, FriendlyByteBuf::readResourceLocation), in.readNullable(LootMeasurementCodec::readInterval),
                    in.readBoolean());
            case ESTIMATED -> new Probability.Estimated(in.readDouble(), in.readDouble());
            case SAMPLED -> new Probability.Sampled(in.readVarInt(), in.readVarInt(),
                    in.readNullable(buf -> new Probability.Confidence(buf.readDouble(), buf.readDouble())));
            case UNKNOWN -> new Probability.Unknown(in.readEnum(UnknownReason.class));
            case EXCLUDED -> new Probability.Excluded();
            default -> throw new DecoderException("Invalid measured probability kind");
        };
    }

    private static Evidence readEvidence(FriendlyByteBuf in) {
        if (readProbability(in) instanceof Evidence evidence) return evidence;
        throw new DecoderException("Expected measured evidence");
    }

    private static void writeInterval(FriendlyByteBuf out, Probability.Interval interval) {
        out.writeDouble(interval.lower()).writeDouble(interval.upper());
        out.writeEnum(interval.reason());
    }

    private static Probability.Interval readInterval(FriendlyByteBuf in) {
        return new Probability.Interval(in.readDouble(), in.readDouble(), in.readEnum(UnknownReason.class));
    }

    private static void writeText(FriendlyByteBuf out, String value) {
        out.writeUtf(value, MAX_BYTES);
    }

    private static String readText(FriendlyByteBuf in) {
        return in.readUtf(MAX_BYTES);
    }

    private static int readCount(FriendlyByteBuf in) {
        int size = in.readVarInt();
        if (size < 0 || size > MAX_ENTRIES || size > in.readableBytes()) throw new DecoderException("Invalid measurement count");
        return size;
    }

    private static <T> void writeList(FriendlyByteBuf out, Collection<T> values, BiConsumer<FriendlyByteBuf, T> write) {
        if (values.size() > MAX_ENTRIES) throw new EncoderException("Measurement exceeds its collection budget");
        out.writeVarInt(values.size());
        for (T value : values) write.accept(out, value);
    }

    private static <T> List<T> readList(FriendlyByteBuf in, Function<FriendlyByteBuf, T> read) {
        int size = readCount(in);
        var values = new ArrayList<T>(size);
        for (int index = 0; index < size; index++) values.add(read.apply(in));
        return List.copyOf(values);
    }

    private static <K, V> void writeMap(FriendlyByteBuf out, Map<K, V> values,
                                        BiConsumer<FriendlyByteBuf, K> key, BiConsumer<FriendlyByteBuf, V> value) {
        if (values.size() > MAX_ENTRIES) throw new EncoderException("Measurement exceeds its collection budget");
        out.writeVarInt(values.size());
        values.forEach((k, v) -> {
            key.accept(out, k);
            value.accept(out, v);
        });
    }

    private static <K, V> Map<K, V> readMap(FriendlyByteBuf in, Function<FriendlyByteBuf, K> key,
                                          Function<FriendlyByteBuf, V> value) {
        int size = readCount(in);
        var values = new LinkedHashMap<K, V>();
        for (int index = 0; index < size; index++) {
            if (values.putIfAbsent(key.apply(in), value.apply(in)) != null) throw new DecoderException("Duplicate measurement key");
        }
        return values;
    }
}
