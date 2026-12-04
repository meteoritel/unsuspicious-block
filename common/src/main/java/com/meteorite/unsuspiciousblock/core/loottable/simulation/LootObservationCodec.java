package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Entrance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Atom;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Cause;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Source;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Target;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationInputs.ReadValues;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Query;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramEvaluator.Event;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 原始观测的线下表示。物品、来源和查询只使用具名值。 */
public final class LootObservationCodec {
    private static final String TABLE = "table";
    private static final String ATOMS = "atoms";
    private static final String VALUES = "values";
    private static final String ITEMS_KEY = "items";
    private static final String SIGNATURES = "signatures";
    private static final String CAUSES = "causes";
    private static final String VALUE = "value";
    private static final String KEYS = "keys";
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

    private static final Codec<Target> TARGET = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.optionalFieldOf("item").forGetter(target -> Optional.ofNullable(target.item())),
            SIGNATURE.optionalFieldOf("signature").forGetter(target -> Optional.ofNullable(target.signature())),
            SITE.optionalFieldOf("source").forGetter(target -> Optional.ofNullable(target.source())),
            Codec.STRING.optionalFieldOf("group").forGetter(target -> Optional.ofNullable(target.group())),
            Codec.BOOL.optionalFieldOf("accepts_empty", false).forGetter(Target::acceptsEmpty)
    ).apply(instance, (item, signature, source, group, acceptsEmpty) ->
            new Target(item.orElse(null), signature.orElse(null), source.orElse(null), group.orElse(null), acceptsEmpty)));

    private static final Codec<Atom> ATOM = RecordCodecBuilder.create(instance -> instance.group(
            STAGE.fieldOf("stage").forGetter(Atom::stage),
            SITE.listOf().fieldOf("path").forGetter(Atom::path),
            TARGET.fieldOf("target").forGetter(Atom::target)
    ).apply(instance, Atom::new));

    private static final Codec<Source> SOURCE = RecordCodecBuilder.create(instance -> instance.group(
            SITE.listOf().fieldOf("path").forGetter(Source::path),
            Codec.STRING.optionalFieldOf("group").forGetter(source -> Optional.ofNullable(source.group()))
    ).apply(instance, (path, group) -> new Source(path, group.orElse(null))));

    private static final Codec<Cause> CAUSE = RecordCodecBuilder.create(instance -> instance.group(
            REASON.fieldOf("reason").forGetter(Cause::reason),
            STAGE.fieldOf("stage").forGetter(Cause::stage),
            SITE.listOf().fieldOf("path").forGetter(Cause::path),
            Codec.STRING.fieldOf("operation").forGetter(Cause::operation)
    ).apply(instance, Cause::new));

    static CompoundTag nativeQuery(ResourceLocation table, boolean split, LootObservation.Query query) {
        var encoded = new CompoundTag();
        encoded.putString(TABLE, table.toString());
        encoded.putBoolean("split", split);
        encoded.put(ATOMS, ordered(ATOM, query.atoms()));
        return encoded;
    }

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

    static ListTag orderedQueries(Iterable<Query> values) {
        return ordered(QUERY, values);
    }

    static CompoundTag nativeEvidence(CompoundTag query, LootObservation.Result result) {
        var atoms = ATOM.listOf().parse(NbtOps.INSTANCE, query.get(ATOMS)).getOrThrow();
        var indices = new HashMap<Atom, Integer>();
        for (int index = 0; index < atoms.size(); index++) indices.put(atoms.get(index), index);
        var encoded = new CompoundTag();
        var unions = new ArrayList<CompoundTag>();
        for (var entry : result.unions().entrySet()) {
            var value = new CompoundTag();
            value.putIntArray(KEYS, entry.getKey().stream().mapToInt(indices::get).sorted().toArray());
            value.put(VALUE, BOUNDS.encodeStart(NbtOps.INSTANCE, entry.getValue()).getOrThrow());
            unions.add(value);
        }
        unions.sort(Comparator.comparing(value -> value.get(KEYS).toString()));
        var values = new ListTag();
        values.addAll(unions);
        encoded.put(VALUES, values);
        encoded.put(ITEMS_KEY, sourceMap(ResourceLocation.CODEC, result.items()));
        encoded.put(SIGNATURES, sourceMap(SIGNATURE, result.signatures()));
        var causes = new CompoundTag();
        result.causes().forEach((atom, reasons) -> causes.put(Integer.toString(indices.get(atom)), ordered(CAUSE, reasons)));
        encoded.put(CAUSES, causes);
        return encoded;
    }

    private static <K> CompoundTag sourceMap(Codec<K> codec, Map<K, Set<Source>> discoveries) {
        var encoded = new CompoundTag();
        discoveries.forEach((key, sources) ->
                encoded.put(codec.encodeStart(NbtOps.INSTANCE, key).getOrThrow().getAsString(), ordered(SOURCE, sources)));
        return encoded;
    }

    static LootObservation.Result readNative(CompoundTag query, CompoundTag encoded, ReadValues reads) {
        if (!query.contains(ATOMS, Tag.TAG_LIST)) throw new IllegalArgumentException("Missing observation atoms");
        var atoms = ATOM.listOf().parse(NbtOps.INSTANCE, query.get(ATOMS)).getOrThrow();
        var missing = new HashSet<>(atoms);
        if (missing.size() != atoms.size()) throw new IllegalArgumentException("Duplicate observation atoms");
        requireList(encoded, VALUES, Tag.TAG_COMPOUND);
        var unions = new LinkedHashMap<Set<Atom>, Bounds>();
        for (Tag value : encoded.getList(VALUES, Tag.TAG_COMPOUND)) {
            var union = (CompoundTag) value;
            if (!(union.get(KEYS) instanceof IntArrayTag keys)) throw new IllegalArgumentException("Missing union atom indices");
            var selected = new LinkedHashSet<Atom>();
            for (int index : keys.getAsIntArray()) {
                if (index < 0 || index >= atoms.size() || !selected.add(atoms.get(index))) {
                    throw new IllegalArgumentException("Invalid union atom index");
                }
            }
            if (selected.size() == 1) missing.remove(selected.iterator().next());
            var bounds = BOUNDS.parse(NbtOps.INSTANCE, union.get(VALUE)).getOrThrow();
            if (selected.isEmpty() || unions.put(Set.copyOf(selected), bounds) != null) {
                throw new IllegalArgumentException("Invalid observation union");
            }
        }
        if (!missing.isEmpty()) throw new IllegalArgumentException("Missing observation marginals");
        var items = readSources(ResourceLocation.CODEC, requireCompound(encoded, ITEMS_KEY));
        var signatures = readSources(SIGNATURE, requireCompound(encoded, SIGNATURES));
        var causes = new LinkedHashMap<Atom, Set<Cause>>();
        var causeValues = requireCompound(encoded, CAUSES);
        for (String index : causeValues.getAllKeys()) {
            var atom = atoms.get(Integer.parseInt(index));
            var reasons = CAUSE.listOf().parse(NbtOps.INSTANCE, causeValues.get(index)).getOrThrow();
            if (reasons.stream().anyMatch(reason -> reason.stage() != atom.stage() || !reason.path().equals(atom.path()))
                    || causes.put(atom, Set.copyOf(reasons)) != null) {
                throw new IllegalArgumentException("Invalid observation cause");
            }
        }
        return new LootObservation.Result(unions, items, signatures, causes, reads);
    }

    private static <K> Map<K, Set<Source>> readSources(Codec<K> codec, CompoundTag encoded) {
        var result = new LinkedHashMap<K, Set<Source>>();
        for (String name : encoded.getAllKeys()) {
            var key = codec.parse(NbtOps.INSTANCE, StringTag.valueOf(name)).getOrThrow();
            var sources = SOURCE.listOf().parse(NbtOps.INSTANCE, encoded.get(name)).getOrThrow();
            if (result.put(key, Set.copyOf(sources)) != null) throw new IllegalArgumentException("Duplicate observation source");
        }
        return result;
    }

    private static CompoundTag requireCompound(CompoundTag value, String key) {
        if (value.get(key) instanceof CompoundTag compound) return compound;
        throw new IllegalArgumentException("Missing observation compound " + key);
    }

    private static void requireList(CompoundTag value, String key, int elementType) {
        if (value.get(key) instanceof ListTag list && (list.isEmpty() || list.getElementType() == elementType)) return;
        throw new IllegalArgumentException("Invalid observation list " + key);
    }

    /** 校验存档中的查询和证据，派生缓存中的异常记录可独立重算。 */
    public static boolean validStoredEvidence(CompoundTag query, CompoundTag evidence) {
        try {
            if (!query.contains(TABLE, Tag.TAG_STRING) || ResourceLocation.tryParse(query.getString(TABLE)) == null) return false;
            if (query.contains(ATOMS)) {
                readNative(query, evidence, ReadValues.EMPTY);
                return true;
            }
            requireList(query, "observations", Tag.TAG_COMPOUND);
            QUERY.listOf().parse(NbtOps.INSTANCE, query.get("observations")).getOrThrow();
            var vector = Evidence.CODEC.parse(NbtOps.INSTANCE, evidence).getOrThrow();
            if (vector.values().stream().map(Value::event).distinct().count() != vector.values().size()) return false;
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
                    List<SignatureItem> signatureItems) {
        static final Codec<Evidence> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Value.CODEC.listOf().fieldOf("values").forGetter(Evidence::values),
                BOUNDS.fieldOf("items").forGetter(Evidence::items),
                BOUNDS.fieldOf("children").forGetter(Evidence::children),
                SIGNATURE.listOf().fieldOf("discoveries").forGetter(Evidence::discoveries),
                SignatureItem.CODEC.listOf().fieldOf("signature_items").forGetter(Evidence::signatureItems)
        ).apply(instance, Evidence::new));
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
