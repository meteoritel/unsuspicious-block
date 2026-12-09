package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Entrance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Cause;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Query;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramEvaluator.Event;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.item.Item;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 以具名值编码原始观测，使证据可在不同服务端进程间复用。 */
public final class LootObservationCodec {
    private static final Codec<Item> ITEM = BuiltInRegistries.ITEM.byNameCodec();
    private static final Codec<Set<Item>> ITEMS = ITEM.listOf().xmap(Set::copyOf, items -> items.stream()
            .sorted(Comparator.comparing(BuiltInRegistries.ITEM::getKey))
            .toList());

    private static final Codec<LootCallSite.Kind> KIND = enumCodec(LootCallSite.Kind.class);
    private static final Codec<UnknownReason> REASON = enumCodec(UnknownReason.class);
    private static final Codec<Bounds.IntervalProof> PROOF = enumCodec(Bounds.IntervalProof.class);

    private static final Codec<LootCallSite> SITE = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("source").forGetter(LootCallSite::source),
            ResourceLocation.CODEC.fieldOf("target").forGetter(LootCallSite::target),
            Codec.STRING.fieldOf("position").forGetter(LootCallSite::position),
            KIND.fieldOf("kind").forGetter(LootCallSite::kind)
    ).apply(instance, LootCallSite::new));

    private static final Codec<Origin> ORIGIN = RecordCodecBuilder.create(instance -> instance.group(
            SITE.optionalFieldOf("site").forGetter(origin -> Optional.ofNullable(origin.site())),
            Codec.STRING.optionalFieldOf("inline").forGetter(origin -> Optional.ofNullable(origin.inlineSource()))
    ).apply(instance, (site, inline) -> new Origin(site.orElse(null), inline.orElse(null))));

    private static final Codec<List<LootCallSite>> PATH = SITE.listOf();
    private static final Codec<Set<List<LootCallSite>>> PATHS = PATH.listOf().xmap(Set::copyOf, paths -> paths.stream()
            .sorted(Comparator.comparing(path -> LootCacheDigest.of(encodePath(path)))).toList());

    private static final Codec<Entrance> ENTRANCE = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("target").forGetter(Entrance::target),
            SITE.optionalFieldOf("site").forGetter(entrance -> Optional.ofNullable(entrance.site())),
            PATHS.optionalFieldOf("paths", Set.of()).forGetter(Entrance::paths)
    ).apply(instance, (target, site, paths) -> new Entrance(target, site.orElse(null), paths)));

    private static final Codec<Query> QUERY = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("signature").forGetter(query -> Optional.ofNullable(query.signature())),
            ORIGIN.optionalFieldOf("origin").forGetter(query -> Optional.ofNullable(query.origin())),
            ENTRANCE.optionalFieldOf("entrance").forGetter(query -> Optional.ofNullable(query.entrance())),
            ITEMS.optionalFieldOf("items", Set.of()).forGetter(Query::items),
            Codec.BOOL.optionalFieldOf("raw", false).forGetter(Query::raw),
            ITEMS.optionalFieldOf("excluded", Set.of()).forGetter(Query::excluded),
            Codec.STRING.optionalFieldOf("group").forGetter(query -> Optional.ofNullable(query.group())),
            ITEM.optionalFieldOf("identity").forGetter(query -> Optional.ofNullable(query.identity())),
            Codec.BOOL.fieldOf("nonempty").forGetter(Query::nonEmpty)
    ).apply(instance, (signature, origin, entrance, items, raw, excluded, group, identity, nonempty) ->
            new Query(signature.orElse(null), origin.orElse(null), entrance.orElse(null), items, raw, excluded,
                    group.orElse(null), identity.orElse(null), nonempty)));

    private static final Codec<Event> EVENT = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("item").forGetter(event -> Optional.ofNullable(event.item())),
            ResourceLocation.CODEC.optionalFieldOf("child").forGetter(event -> Optional.ofNullable(event.child())),
            Codec.BOOL.optionalFieldOf("raw", false).forGetter(Event::raw),
            QUERY.optionalFieldOf("query").forGetter(event -> Optional.ofNullable(event.query()))
    ).apply(instance, (item, child, raw, query) -> new Event(item.orElse(null), child.orElse(null), raw, query.orElse(null))));

    private static final Codec<Bounds> BOUNDS = RecordCodecBuilder.<Bounds>create(instance -> instance.group(
            Codec.DOUBLE.fieldOf("lower").forGetter(Bounds::lower),
            Codec.DOUBLE.fieldOf("upper").forGetter(Bounds::upper),
            REASON.optionalFieldOf("reason").forGetter(bounds -> Optional.ofNullable(bounds.reason())),
            PROOF.optionalFieldOf("proof", Bounds.IntervalProof.NONE).forGetter(Bounds::proof),
            Codec.BOOL.optionalFieldOf("estimated", false).forGetter(Bounds::estimated)
    ).apply(instance, (lower, upper, reason, proof, estimated) -> new Bounds(lower, upper, reason.orElse(null), proof, estimated)))
            // 加权求和会越过概率端点数个 ULP，保留原始精度以复用后续递推。
            .validate(bounds -> Double.isFinite(bounds.lower()) && Double.isFinite(bounds.upper())
                    && bounds.lower() >= -LootProbabilityMath.EPSILON
                    && bounds.upper() <= 1 + LootProbabilityMath.EPSILON
                    && bounds.lower() <= bounds.upper() + LootProbabilityMath.EPSILON
                    ? DataResult.success(bounds) : DataResult.error(() -> "Invalid observed probability bounds"));

    private static final Codec<LootResultSignature> SIGNATURE = Codec.STRING.comapFlatMap(key -> {
        var signature = LootResultSignature.fromStoredKey(key);
        return signature != null && signature.toStoredKey().equals(key) ? DataResult.success(signature)
                : DataResult.error(() -> "Invalid observed item signature");
    }, LootResultSignature::toStoredKey);

    private static final Codec<Stage> STAGE = enumCodec(Stage.class);

    private static final Codec<Cause> CAUSE = RecordCodecBuilder.create(instance -> instance.group(
            REASON.fieldOf("reason").forGetter(Cause::reason),
            STAGE.fieldOf("stage").forGetter(Cause::stage),
            SITE.listOf().fieldOf("path").forGetter(Cause::path),
            Codec.STRING.fieldOf("operation").forGetter(Cause::operation)
    ).apply(instance, Cause::new));

    static Tag encodePath(List<LootCallSite> path) {
        return PATH.encodeStart(NbtOps.INSTANCE, path).getOrThrow();
    }

    static ListTag orderedEvents(Collection<Event> values) {
        record EncodedEvent(LootCacheDigest digest, Tag tag) {}
        var encoded = new ArrayList<EncodedEvent>(values.size());
        for (Event value : values) {
            var tag = EVENT.encodeStart(NbtOps.INSTANCE, value).getOrThrow();
            encoded.add(new EncodedEvent(LootCacheDigest.of(tag), tag));
        }
        encoded.sort(Comparator.comparing(EncodedEvent::digest));
        var list = new ListTag();
        encoded.forEach(value -> list.add(value.tag()));
        return list;
    }

    static DataResult<StoredEvidence> encode(Evidence evidence) {
        return Evidence.CODEC.encodeStart(JsonOps.INSTANCE, evidence).map(json -> {
            var bytes = json.toString().getBytes(StandardCharsets.UTF_8);
            return new StoredEvidence(new ByteArrayTag(bytes), evidence);
        });
    }

    /** 在磁盘边界解析一次证据，供同分片的后台查询复用。 */
    public static StoredEvidence decode(ByteArrayTag tag) throws IOException {
        var payload = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(tag.getAsByteArray())).toString();
        var result = Evidence.CODEC.parse(JsonOps.INSTANCE, GsonHelper.parse(payload));
        var evidence = result.result().orElseThrow(() -> new IOException(
                result.error().orElseThrow().message()));
        if (evidence.values().stream().map(Value::event).distinct().count() != evidence.values().size()
                || evidence.causes().stream().map(TargetCauses::query).distinct().count() != evidence.causes().size()
                || evidence.signatureItems().stream().map(SignatureItem::signature).distinct().count()
                != evidence.signatureItems().size()
                || evidence.unavailable().stream().map(UnavailableTarget::event).distinct().count()
                != evidence.unavailable().size()) {
            throw new IOException("Duplicate observed evidence keys");
        }
        return new StoredEvidence(tag, evidence);
    }

    /** 证据自带已编码的字节体，主线程可以直接计量和提交。 */
    public static final class StoredEvidence {
        private final ByteArrayTag encoded;
        private final Evidence evidence;

        private StoredEvidence(ByteArrayTag encoded, Evidence evidence) {
            this.encoded = encoded;
            this.evidence = evidence;
        }

        /** 只计量纯证据体，查询和依赖摘要另计入分片开销。 */
        public int bytes() {
            return encoded.size();
        }

        /** 交给分片写盘的副本与后台保留的证据分离。 */
        public Tag toTag() {
            return encoded.copy();
        }

        Evidence evidence() {
            return evidence;
        }
    }

    record Value(Event event, Bounds bounds) {
        private static final Codec<Value> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                EVENT.fieldOf("event").forGetter(Value::event),
                BOUNDS.fieldOf("probability").forGetter(Value::bounds)
        ).apply(instance, Value::new));
    }

    record Evidence(List<Value> values, Bounds items, Bounds children, List<LootResultSignature> discoveries,
                    List<SignatureItem> signatureItems, List<TargetCauses> causes,
                    List<UnavailableTarget> unavailable, boolean excludedEntries) {
        Evidence {
            values = List.copyOf(values);
            discoveries = List.copyOf(discoveries);
            signatureItems = List.copyOf(signatureItems);
            causes = List.copyOf(causes);
            unavailable = List.copyOf(unavailable);
        }

        private static final Codec<Evidence> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Value.CODEC.listOf().fieldOf("values").forGetter(Evidence::values),
                BOUNDS.fieldOf("items").forGetter(Evidence::items),
                BOUNDS.fieldOf("children").forGetter(Evidence::children),
                SIGNATURE.listOf().fieldOf("discoveries").forGetter(Evidence::discoveries),
                SignatureItem.CODEC.listOf().fieldOf("signature_items").forGetter(Evidence::signatureItems),
                TargetCauses.CODEC.listOf().fieldOf("causes").forGetter(Evidence::causes),
                UnavailableTarget.CODEC.listOf().fieldOf("unavailable").forGetter(Evidence::unavailable),
                Codec.BOOL.fieldOf("excluded_entries").forGetter(Evidence::excludedEntries)
        ).apply(instance, Evidence::new));
    }

    record UnavailableTarget(Event event, UnknownReason reason) {
        private static final Codec<UnavailableTarget> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                EVENT.fieldOf("event").forGetter(UnavailableTarget::event),
                REASON.fieldOf("reason").forGetter(UnavailableTarget::reason)
        ).apply(instance, UnavailableTarget::new));
    }

    record TargetCauses(Query query, List<Cause> causes) {
        TargetCauses {
            causes = List.copyOf(causes);
        }

        private static final Codec<TargetCauses> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                QUERY.fieldOf("query").forGetter(TargetCauses::query),
                CAUSE.listOf().fieldOf("causes").forGetter(TargetCauses::causes)
        ).apply(instance, TargetCauses::new));
    }

    record SignatureItem(String signature, Item item) {
        private static final Codec<SignatureItem> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("signature").forGetter(SignatureItem::signature),
                ITEM.fieldOf("item").forGetter(SignatureItem::item)
        ).apply(instance, SignatureItem::new));
    }

    private static <E extends Enum<E>> Codec<E> enumCodec(Class<E> type) {
        return Codec.STRING.comapFlatMap(name -> {
            for (E value : type.getEnumConstants()) {
                if (value.name().equals(name)) return DataResult.success(value);
            }
            return DataResult.error(() -> "Unknown observation enum value: " + name);
        }, Enum::name);
    }

    private LootObservationCodec() {}
}
