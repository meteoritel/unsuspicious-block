package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Entrance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Query;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramEvaluator.Event;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

import java.util.List;
import java.util.Comparator;
import java.util.Optional;
import java.util.Set;

/** 原始观测的线下表示。物品、来源和查询只使用具名值。 */
final class LootObservationCodec {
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

    private static final Codec<Entrance> ENTRANCE = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("target").forGetter(Entrance::target),
            SITE.optionalFieldOf("site").forGetter(entrance -> Optional.ofNullable(entrance.site()))
    ).apply(instance, (target, site) -> new Entrance(target, site.orElse(null))));

    static final Codec<Query> QUERY = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("signature").forGetter(query -> Optional.ofNullable(query.signature())),
            ORIGIN.optionalFieldOf("origin").forGetter(query -> Optional.ofNullable(query.origin())),
            ENTRANCE.optionalFieldOf("entrance").forGetter(query -> Optional.ofNullable(query.entrance())),
            ITEMS.optionalFieldOf("items", Set.of()).forGetter(Query::items),
            Codec.BOOL.optionalFieldOf("raw", false).forGetter(Query::raw),
            ITEMS.optionalFieldOf("excluded", Set.of()).forGetter(Query::excluded),
            Codec.STRING.optionalFieldOf("group").forGetter(query -> Optional.ofNullable(query.group()))
    ).apply(instance, (signature, origin, entrance, items, raw, excluded, group) ->
            new Query(signature.orElse(null), origin.orElse(null), entrance.orElse(null), items, raw, excluded,
                    group.orElse(null))));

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
