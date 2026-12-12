package com.meteorite.tools.probe.server;

import com.google.gson.Gson;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 受控事件进入宿主的真实确认批。包私有计算类型仅由探针桥接访问。 */
public final class ConfirmationProbe {
    private static final String SIMULATION = SimulationMeasurement.class.getPackageName() + ".";
    private static final ResourceLocation ITEM = ResourceLocation.withDefaultNamespace("stone");
    private static final LootResultSignature A = LootResultSignature.similarInjection(ITEM, "a");
    private static final LootResultSignature B = LootResultSignature.similarInjection(ITEM, "b");
    private static final LootResultSignature LATE = LootResultSignature.similarInjection(
            ResourceLocation.withDefaultNamespace("emerald"), "late");

    private final Constructor<?> batch;
    private final Constructor<?> layer;
    private final Constructor<?> drop;
    private final Method freeze;
    private final Method commit;
    private final Method results;
    private final Method coverage;
    private final Method registered;
    private final Method prefix;
    private final Method seed;
    private final Method difference;

    private ConfirmationProbe() throws ReflectiveOperationException {
        var confirmation = Class.forName(SIMULATION + "BlackboxConfirmation");
        var stratum = Class.forName(confirmation.getName() + "$Stratum");
        var samplerDrop = Class.forName(SIMULATION + "LootProgramSampler$Drop");
        batch = confirmation.getDeclaredConstructor(Function.class);
        layer = stratum.getDeclaredConstructor(ResourceLocation.class, int.class);
        drop = samplerDrop.getDeclaredConstructor(ItemStack.class, Route.class);
        freeze = confirmation.getDeclaredMethod("freeze", Set.class, List.class, SimulationMeasurement.class, boolean.class);
        commit = confirmation.getDeclaredMethod("commit", stratum, Set.class, List.class, Set.class);
        prefix = confirmation.getDeclaredMethod("prefix", List.class);
        results = confirmation.getDeclaredMethod("results");
        coverage = confirmation.getDeclaredMethod("coverage");
        registered = confirmation.getDeclaredMethod("registered", LootResultSignature.class);
        var probe = Class.forName(SIMULATION + "BlackboxLootProbe");
        difference = probe.getDeclaredMethod("difference", List.class, List.class);
        seed = probe.getDeclaredMethod("drawSeed",
                long.class, stratum, boolean.class, int.class);
        for (var member : List.of(batch, layer, drop, freeze, commit, prefix, results, coverage, registered, seed, difference)) {
            member.setAccessible(true);
        }
    }

    /** 每次调用建立独立计数器，不触发游戏世界及第三方修改器。 */
    public static String observe() throws ReflectiveOperationException, NoSuchAlgorithmException {
        return new Gson().toJson(new ConfirmationProbe().capture());
    }

    private Object create(Set<LootResultSignature> targets, List<?> strata) throws ReflectiveOperationException {
        Function<ItemStack, LootResultSignature> classify = stack ->
                LootResultSignature.plain(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        Object instance = batch.newInstance(classify);
        freeze.invoke(instance, targets, strata, SimulationMeasurement.empty(), false);
        return instance;
    }

    private Object injected(ItemStack stack, String source) throws ReflectiveOperationException {
        return drop.newInstance(stack, Route.ROOT.enterInjection(source, true));
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<Probability.Layer>> layers(Object instance) throws ReflectiveOperationException {
        return (Map<String, List<Probability.Layer>>) results.invoke(instance);
    }

    private Map<String, Object> capture() throws ReflectiveOperationException, NoSuchAlgorithmException {
        var output = new LinkedHashMap<String, Object>();
        var plains = layer.newInstance(ResourceLocation.withDefaultNamespace("plains"), 0);
        var forest = layer.newInstance(ResourceLocation.withDefaultNamespace("forest"), 0);
        var targets = Set.of(A, B, LootResultSignature.plain(ResourceLocation.withDefaultNamespace("diamond")));
        var instance = create(targets, List.of(plains));
        var one = injected(new ItemStack(Items.STONE), "a");
        var two = injected(new ItemStack(Items.STONE, 2), "b");
        var ambiguous = new ItemStack(Items.STONE);
        var renamed = ambiguous.copy();
        renamed.set(DataComponents.CUSTOM_NAME, Component.literal("variant"));
        output.put("replacement", difference.invoke(null, List.of(ambiguous), List.of(renamed)));
        output.put("copied", difference.invoke(null, List.of(ambiguous), List.of(ambiguous.copy())));
        output.put("deleted", difference.invoke(null, List.of(ambiguous, ambiguous.copy()), List.of()));
        var variants = create(targets, List.of(plains));
        commit.invoke(variants, plains, Set.of(), List.of(one, injected(renamed, "a")), Set.of());
        output.put("variants", layers(variants));
        output.put("signatureA", "item:" + A.toStoredKey());
        output.put("signatureB", "item:" + B.toStoredKey());
        var copy = injected(ambiguous, "a");
        var before = prefix.invoke(instance, List.of(one));
        commit.invoke(instance, plains, before, List.of(one, two), Set.of());
        commit.invoke(instance, plains, before, List.of(), Set.of());
        commit.invoke(instance, plains, Set.of(), List.of(copy), Set.of(ambiguous));
        commit.invoke(instance, plains, Set.of(), List.of(one, copy), Set.of(ambiguous));
        output.put("short", layers(instance));
        output.put("shortStatus", coverage.invoke(instance));
        var late = injected(new ItemStack(Items.EMERALD), "late");
        commit.invoke(instance, plains, Set.of(), List.of(late), Set.of());
        for (int i = 5; i < 16; i++) {
            commit.invoke(instance, plains, Set.of(), List.of(), Set.of());
        }
        var readings = layers(instance);
        output.put("checkpoint", readings);
        output.put("status", coverage.invoke(instance));
        output.put("lateRegistered", registered.invoke(instance, LATE));
        var evidence = new BlackboxLootEvidence(Set.of(A, B, LATE), Set.of(), readings,
                new BlackboxLootEvidence.Batch(0, coverage.invoke(instance).toString(), Set.of(LATE)));
        var projected = evidence.apply(SimulationMeasurement.empty());
        output.put("joint", projected.itemProbabilities().get(A.toStoredKey()) instanceof Probability.Joint);
        output.put("lateOnly", projected.itemProbabilities().get(LATE.toStoredKey()) instanceof Probability.Unknown);

        var next = create(Set.of(A, B, LATE), List.of(plains));
        commit.invoke(next, plains, Set.of(), List.of(late), Set.of());
        output.put("next", layers(next).get("group:late"));
        var partial = create(targets, List.of(plains, forest));
        commit.invoke(partial, plains, Set.of(), List.of(one), Set.of());
        output.put("partial", coverage.invoke(partial));
        output.put("partialReadings", layers(partial));
        for (var status : List.of("MISSING_LAYER", "INCOMPLETE_CHAIN", "INCOMPLETE_CAPTURE")) {
            var incomplete = new BlackboxLootEvidence(Set.of(A), Set.of(), readings,
                    new BlackboxLootEvidence.Batch(1, status, Set.of()));
            output.put(status, List.of(incomplete.batch().reusable(),
                    incomplete.apply(SimulationMeasurement.empty()).itemProbabilities().get(A.toStoredKey()) instanceof Probability.Joint));
        }
        output.put("duplicate", coverage.invoke(create(targets, List.of(plains, plains))));
        output.put("empty", coverage.invoke(create(targets, List.of())));
        var many = new HashSet<LootResultSignature>();
        for (int i = 0; i < 1024; i++) {
            many.add(LootResultSignature.similarInjection(ITEM, "source" + i));
        }
        output.put("limit", coverage.invoke(create(many, List.of(plains, forest))));
        output.put("stream", stream(plains, 1));
        output.put("moreExploration", stream(plains, 19));
        output.put("otherLayer", stream(forest, 1));
        return output;
    }

    private String stream(Object stratum, int exploration) throws ReflectiveOperationException, NoSuchAlgorithmException {
        for (int i = 0; i < exploration; i++) {
            seed.invoke(null, 47L, stratum, false, i);
        }
        var digest = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < 4; i++) {
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong((long) seed.invoke(null, 47L, stratum, true, i)).array());
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
