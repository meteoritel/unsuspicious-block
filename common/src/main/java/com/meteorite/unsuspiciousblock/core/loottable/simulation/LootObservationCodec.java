package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Entrance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Cause;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationInputs.ReadValues;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Query;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramEvaluator.Event;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 原始观测的线下表示。物品、来源和查询只使用具名值。 */
public final class LootObservationCodec {
    private static final String TABLE = "table";
    private static final Codec<Item> ITEM = BuiltInRegistries.ITEM.byNameCodec();
    private static final Codec<Set<Item>> ITEMS = ITEM.listOf().xmap(Set::copyOf, items -> items.stream()
            .sorted(Comparator.comparing(BuiltInRegistries.ITEM::getKey))
            .toList());

    private static final Codec<LootCallSite.Kind> KIND = enumCodec(LootCallSite.Kind.class);
    private static final Codec<UnknownReason> REASON = enumCodec(UnknownReason.class);
    private static final Codec<Bounds.IntervalProof> PROOF = enumCodec(Bounds.IntervalProof.class);

    static final Codec<LootCallSite> SITE = RecordCodecBuilder.create(instance -> instance.group(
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
            .sorted(Comparator.comparing(path -> canonicalText(encodePath(path)))).toList());

    private static final Codec<Entrance> ENTRANCE = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("target").forGetter(Entrance::target),
            SITE.optionalFieldOf("site").forGetter(entrance -> Optional.ofNullable(entrance.site())),
            PATHS.optionalFieldOf("paths", Set.of()).forGetter(Entrance::paths)
    ).apply(instance, (target, site, paths) -> new Entrance(target, site.orElse(null), paths)));

    static final Codec<Query> QUERY = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("signature").forGetter(query -> Optional.ofNullable(query.signature())),
            ORIGIN.optionalFieldOf("origin").forGetter(query -> Optional.ofNullable(query.origin())),
            ENTRANCE.optionalFieldOf("entrance").forGetter(query -> Optional.ofNullable(query.entrance())),
            ITEMS.optionalFieldOf("items", Set.of()).forGetter(Query::items),
            Codec.BOOL.optionalFieldOf("raw", false).forGetter(Query::raw),
            ITEMS.optionalFieldOf("excluded", Set.of()).forGetter(Query::excluded),
            Codec.STRING.optionalFieldOf("group").forGetter(query -> Optional.ofNullable(query.group())),
            ITEM.optionalFieldOf("identity").forGetter(query -> Optional.ofNullable(query.identity()))
    ).apply(instance, (signature, origin, entrance, items, raw, excluded, group, identity) ->
            new Query(signature.orElse(null), origin.orElse(null), entrance.orElse(null), items, raw, excluded,
                    group.orElse(null), identity.orElse(null))));

    private static final Codec<Event> EVENT = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("item").forGetter(event -> Optional.ofNullable(event.item())),
            ResourceLocation.CODEC.optionalFieldOf("child").forGetter(event -> Optional.ofNullable(event.child())),
            Codec.BOOL.optionalFieldOf("raw", false).forGetter(Event::raw),
            QUERY.optionalFieldOf("query").forGetter(event -> Optional.ofNullable(event.query()))
    ).apply(instance, (item, child, raw, query) -> new Event(item.orElse(null), child.orElse(null), raw, query.orElse(null))));

    private static final Codec<Bounds> BOUNDS = RecordCodecBuilder.<Bounds>create(instance -> instance.group(
            Codec.doubleRange(0, 1).fieldOf("lower").forGetter(Bounds::lower),
            Codec.doubleRange(0, 1).fieldOf("upper").forGetter(Bounds::upper),
            REASON.optionalFieldOf("reason").forGetter(bounds -> Optional.ofNullable(bounds.reason())),
            PROOF.optionalFieldOf("proof", Bounds.IntervalProof.NONE).forGetter(Bounds::proof)
    ).apply(instance, (lower, upper, reason, proof) -> new Bounds(lower, upper, reason.orElse(null), proof)))
            .validate(bounds -> Double.isFinite(bounds.lower()) && Double.isFinite(bounds.upper())
                    && bounds.lower() <= bounds.upper()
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

    static CompoundTag reads(ReadValues reads) {
        var encoded = new CompoundTag();
        for (var entry : reads.values().entrySet()) {
            String name = entry.getKey().domain().toString();
            var domain = encoded.getCompound(name);
            domain.put(entry.getKey().subject(), entry.getValue());
            encoded.put(name, domain);
        }
        return encoded;
    }

    static Tag encodePath(List<LootCallSite> path) {
        return PATH.encodeStart(NbtOps.INSTANCE, path).getOrThrow();
    }

    static ListTag orderedEvents(Iterable<Event> values) {
        return ordered(EVENT, values);
    }

    private static void requireList(CompoundTag value, String key, int elementType) {
        if (value.get(key) instanceof ListTag list && (list.isEmpty() || list.getElementType() == elementType)) return;
        throw new IllegalArgumentException("Invalid observation list " + key);
    }

    /** 校验存档中的查询和证据，派生缓存中的异常记录可独立重算。 */
    public static boolean validStoredEvidence(CompoundTag query, CompoundTag evidence) {
        try {
            if (!query.contains(TABLE, Tag.TAG_STRING) || ResourceLocation.tryParse(query.getString(TABLE)) == null) return false;
            requireList(query, "observations", Tag.TAG_COMPOUND);
            EVENT.listOf().parse(NbtOps.INSTANCE, query.get("observations")).getOrThrow();
            var vector = Evidence.CODEC.parse(NbtOps.INSTANCE, evidence).getOrThrow();
            if (vector.values().stream().map(Value::event).distinct().count() != vector.values().size()) return false;
            if (vector.causes().stream().map(TargetCauses::query).distinct().count() != vector.causes().size()) return false;
            return vector.signatureItems().stream().map(SignatureItem::signature).distinct().count()
                    == vector.signatureItems().size();
        } catch (RuntimeException exception) {
            return false;
        }
    }

    static void checkEncoding(CompoundTag key, CompoundTag evidence) throws IOException {
        try (var output = new DataOutputStream(OutputStream.nullOutputStream())) {
            // NBT 字符串编码长度以字节计，有独立于观测容量的上限。
            key.write(output);
            evidence.write(output);
        }
    }

    private static <T> ListTag ordered(Codec<T> codec, Iterable<T> values) {
        var encoded = new ArrayList<Tag>();
        for (T value : values) encoded.add(codec.encodeStart(NbtOps.INSTANCE, value).getOrThrow());
        encoded.sort(Comparator.comparing(LootObservationCodec::canonicalText));
        var list = new ListTag();
        list.addAll(encoded);
        return list;
    }

    private static String canonicalText(Tag tag) {
        if (!(tag instanceof CompoundTag) && !(tag instanceof ListTag)) return tag.toString();
        var text = new StringBuilder();
        if (tag instanceof CompoundTag compound) {
            text.append('{');
            for (String key : compound.getAllKeys().stream().sorted().toList()) {
                text.append(StringTag.valueOf(key)).append(':').append(canonicalText(compound.get(key))).append(',');
            }
            return text.append('}').toString();
        }
        text.append('[');
        for (Tag element : (ListTag) tag) text.append(canonicalText(element)).append(',');
        return text.append(']').toString();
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
        static final Codec<Evidence> CODEC = RecordCodecBuilder.create(instance -> instance.group(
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
