package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.mojang.serialization.JsonOps;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Draw;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Path;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.PathNotes;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableIds;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TablePrefix;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Trigger;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Position;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.DoubleStream;
import java.util.stream.Stream;
import java.util.stream.Collectors;

/**
 * 将实际入口中的列表行为和抽取调用编译为已有的有序规则。
 */
final class LootModifierCompiler {
    private static final Set<String> REPORTED_FALLBACKS = ConcurrentHashMap.newKeySet();
    private static final int MAX_INSTRUCTIONS = 512;
    private static final int MAX_CALL_DEPTH = 8;
    private static final int MAX_PATHS = 32;
    private static final int MAX_WORK = MAX_INSTRUCTIONS * MAX_PATHS;
    private static final int MAX_PENDING = 2 * MAX_PATHS;
    private static final String LIST = Type.getInternalName(ObjectArrayList.class);
    private static final String ARRAY_LIST = Type.getInternalName(ArrayList.class);
    private static final String CONTEXT = Type.getInternalName(LootContext.class);
    private static final String RANDOM = Type.getInternalName(RandomSource.class);
    private static final String JAVA_RANDOM = Type.getInternalName(Random.class);
    private static final long FLOAT_RANDOM_STEPS = 1L << 24;
    private static final long DOUBLE_RANDOM_STEPS = 1L << 53;
    private static final String TABLE = Type.getInternalName(LootTable.class);
    private static final String ITEM_STACK = Type.getInternalName(ItemStack.class);
    private static final String CONDITION = Type.getInternalName(LootItemCondition.class);
    private static final String RESOLVER = Type.getInternalName(HolderGetter.Provider.class);
    private static final String LOOKUP = Type.getInternalName(HolderGetter.class);
    private static final String REFERENCE = Type.getInternalName(Holder.Reference.class);
    private static final String REGISTRIES = Type.getInternalName(Registries.class);
    private static final String KEY = Type.getDescriptor(ResourceKey.class);
    private static final String LOCATION = Type.getInternalName(ResourceLocation.class);
    private static final String LIST_TYPE = Type.getDescriptor(ObjectArrayList.class);
    private static final String CONTEXT_TYPE = Type.getDescriptor(LootContext.class);
    private static final String PARAMETER = Type.getDescriptor(LootContextParam.class);
    private static final String CONDITION_ENTRY = "(" + CONTEXT_TYPE + ")Z";
    private static final String ENTRY = "(" + LIST_TYPE + CONTEXT_TYPE + ")" + LIST_TYPE;
    private static final String RAW_DRAW = "(" + CONTEXT_TYPE + Type.getDescriptor(Consumer.class) + ")V";
    private static final String METAFACTORY = "java/lang/invoke/LambdaMetafactory";
    private static final String COPY_OBJECT_COLLECTION = "<init>(Lit/unimi/dsi/fastutil/objects/ObjectCollection;)V";
    private static final String COPY_OBJECT_LIST = "<init>(Lit/unimi/dsi/fastutil/objects/ObjectList;)V";
    private static final String ADD_ALL_OBJECT_LIST = "addAll(Lit/unimi/dsi/fastutil/objects/ObjectList;)Z";

    private final @Nullable MinecraftServer server;
    private final boolean conditionMode;
    private final LootModifierInputs inputs;
    private final @Nullable Class<?> initializedType;
    private final Work work;
    private final boolean readOnlyCallback;
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private final List<LootItemCondition> repeatedConditions = new ArrayList<>();
    private final Set<ConditionIdentity> observedLocations = new LinkedHashSet<>();
    private final Set<Object> escapedInputs = Collections.newSetFromMap(new IdentityHashMap<>());
    private Decisions decisions = Decisions.EMPTY;
    private int randomDraws;
    private final List<Draw> executedDraws = new ArrayList<>();
    private boolean opaqueTrigger;
    private boolean opaqueRandom;

    private LootModifierCompiler(@Nullable MinecraftServer server, boolean conditionMode, LootModifierInputs inputs) {
        this(server, conditionMode, inputs, null, new Work(), false);
    }

    private LootModifierCompiler(@Nullable MinecraftServer server, boolean conditionMode, LootModifierInputs inputs,
                                 @Nullable Class<?> initializedType, Work work, boolean readOnlyCallback) {
        this.server = server;
        this.conditionMode = conditionMode;
        this.inputs = inputs;
        this.initializedType = initializedType;
        this.work = work;
        this.readOnlyCallback = readOnlyCallback;
    }

    /** 仅当完整入口已证明对列表无影响时返回 {@link Optional#empty()}。 */
    static Optional<LootModifierRule> compile(MinecraftServer server, ResourceLocation id, IGlobalLootModifier modifier,
                                              LootModifierInputs inputs) {
        List<LootItemCondition> conditions = List.of();
        try {
            boolean base = modifier.getClass().getMethod("apply", ObjectArrayList.class, LootContext.class)
                    .getDeclaringClass() == LootModifier.class;
            if (base) conditions = List.of(((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions());
            String name = base ? "doApply" : "apply";
            Class<?> owner = implementation(modifier.getClass(), name);
            var entry = method(owner, name, ENTRY, false);
            var compiler = new LootModifierCompiler(server, false, inputs, modifier.getClass(), new Work(), false);
            compiler.enter(owner, entry,
                    new Object[]{modifier, new DropList(LIST, true), Symbol.CONTEXT});
            Analysis analysis = analyze(compiler);
            var residual = analysis.diagnostic == null || entry.instructions.size() > MAX_INSTRUCTIONS
                    ? LootModifierOutputUsage.Effect.UNKNOWN : LootModifierOutputUsage.analyze(owner, entry);
            List<Path> paths = analysis.paths(residual);
            if (paths.isEmpty()) return Optional.empty();
            String diagnostic = analysis.diagnostic;
            if (diagnostic != null) report(id, diagnostic);
            return Optional.of(new LootModifierRule(id, conditions, paths, diagnostic == null ? "bytecode" : "bytecode: " + diagnostic));
        } catch (ReflectiveOperationException | LinkageError | Unsupported | LootModifierCode.Unavailable exception) {
            String diagnostic = reason(exception);
            report(id, diagnostic);
            return Optional.of(new LootModifierRule(id, conditions, List.of(
                    new LootModifierCompiler(server, false, inputs).residual()), diagnostic));
        }
    }

    private static void report(ResourceLocation id, String diagnostic) {
        if (REPORTED_FALLBACKS.add(diagnostic)) {
            Constants.LOG.warn("{}GLM 分析降级 {}：{}", Constants.LOG_TAG, id, diagnostic);
        }
    }

    private static String reason(Throwable failure) {
        return failure instanceof LootModifierCode.Unavailable unavailable
                ? unavailable.reason().name() : failure.getClass().getSimpleName();
    }

    /** 读取始终返回生效配置值或把它与随机抽取比较的条件。 */
    static @Nullable Double configurationChance(LootItemCondition condition) {
        try {
            Class<?> owner = implementation(condition.getClass(), "test", CONDITION_ENTRY);
            var compiler = new LootModifierCompiler(null, true, new LootModifierInputs());
            compiler.enter(owner, method(owner, "test", CONDITION_ENTRY, false), new Object[]{condition, Symbol.CONTEXT});
            Analysis analysis = analyze(compiler);
            return analysis.diagnostic == null ? Math.clamp(analysis.conditionChance, 0, 1) : null;
        } catch (ReflectiveOperationException | LinkageError | Unsupported | LootModifierCode.Unavailable exception) {
            return null;
        }
    }

    private static Analysis analyze(LootModifierCompiler initial) {
        var analysis = new Analysis();
        var pending = new ArrayDeque<LootModifierCompiler>();
        var visited = new HashSet<StateKey>();
        pending.add(initial);
        while (!pending.isEmpty()) {
            var current = pending.removeFirst();
            while (!current.frames.isEmpty()) {
                Frame frame = current.frames.getLast();
                var instruction = frame.next;
                if (!current.work.spend()) {
                    analysis.incomplete(current, "work budget");
                    break;
                }
                if (instruction == null) {
                    analysis.incomplete(current, "missing return");
                    break;
                }
                // 在块入口去重，避免循环反复传播同一符号状态。
                if ((instruction instanceof LabelNode || instruction == frame.method.instructions.getFirst())
                        && !visited.add(current.key())) break;
                List<Object> operands = instruction instanceof MethodInsnNode || instruction instanceof JumpInsnNode
                        || instruction.getOpcode() == Opcodes.INSTANCEOF ? new ArrayList<>(frame.stack) : null;
                try {
                    frame.next = instruction.getNext();
                    Object result = current.transfer(frame, instruction);
                    if (result instanceof Returned(var value)) {
                        if (current.frames.size() == 1) {
                            analysis.complete(current, value);
                            break;
                        }
                        current.frames.removeLast();
                        if (Type.getReturnType(frame.method.desc).getSort() != Type.VOID) current.frames.getLast().stack.add(value);
                    }
                } catch (Observe observation) {
                    frame.next = instruction;
                    frame.stack.clear();
                    frame.stack.addAll(Objects.requireNonNull(operands));
                    for (var choice : observation.choices(current.decisions)) {
                        var successor = current.fork(choice);
                        if (pending.size() < MAX_PENDING) pending.addLast(successor);
                        else analysis.incomplete(successor, "state budget");
                    }
                    break;
                } catch (OpaqueBranch branch) {
                    current.opaqueTrigger = true;
                    var alternative = current.fork(current.decisions);
                    alternative.frames.getLast().next = branch.target;
                    if (pending.size() < MAX_PENDING) pending.addLast(alternative);
                    else analysis.incomplete(alternative, "state budget");
                } catch (ReflectiveOperationException | LinkageError | Unsupported | LootModifierCode.Unavailable failure) {
                    analysis.incomplete(current, reason(failure) + " @" + frame.owner.getName() + "." + frame.method.name
                            + "#" + frame.method.instructions.indexOf(instruction));
                    break;
                }
            }
        }
        return analysis;
    }

    private void enter(Class<?> owner, MethodNode method, Object[] arguments) {
        if (frames.size() >= MAX_CALL_DEPTH || method.instructions.size() > MAX_WORK) throw Unsupported.INSTANCE;
        frames.addLast(new Frame(owner, method, arguments));
    }

    private LootModifierCompiler fork(Decisions choice) {
        var next = new LootModifierCompiler(server, conditionMode, inputs, initializedType, work, readOnlyCallback);
        next.decisions = choice;
        next.randomDraws = randomDraws;
        next.executedDraws.addAll(executedDraws);
        next.opaqueTrigger = opaqueTrigger;
        next.opaqueRandom = opaqueRandom;
        next.repeatedConditions.addAll(repeatedConditions);
        next.observedLocations.addAll(observedLocations);
        next.escapedInputs.addAll(escapedInputs);
        IdentityHashMap<Object, Object> copies = new IdentityHashMap<>();
        for (Frame frame : frames) next.frames.addLast(frame.copy(copies));
        return next;
    }

    private StateKey key() {
        List<FrameKey> points = new ArrayList<>(frames.size());
        for (Frame frame : frames) {
            points.add(new FrameKey(frame.next, Arrays.stream(frame.locals).map(LootModifierCompiler::valueKey).toList(),
                    frame.stack.stream().map(LootModifierCompiler::valueKey).toList()));
        }
        var escaped = escapedInputs.stream().map(IdentityValue::new).collect(Collectors.toUnmodifiableSet());
        return new StateKey(points, decisions, randomDraws, List.copyOf(executedDraws), escaped,
                List.copyOf(repeatedConditions), opaqueTrigger, opaqueRandom);
    }

    private static @Nullable Object valueKey(@Nullable Object value) {
        return switch (value) {
            case DropList list -> list.key();
            case DropStream stream -> new StreamKey(stream.list().key());
            case StackObject item -> new HeapValue(item.identity, item.state);
            case SeededRandom random -> new HeapValue(random.identity, random.unknown ? UnknownValue.WIDE : random.seed);
            case ItemIterator iterator -> new HeapValue(iterator.identity, iterator.index);
            case Callback callback -> new CallbackKey(callback.target(),
                    Arrays.stream(callback.captures()).map(LootModifierCompiler::valueKey).toList());
            case Optional<?> option -> option.map(LootModifierCompiler::valueKey);
            case null -> null;
            case Symbol ignored -> value;
            case UnknownValue ignored -> value;
            case String ignored -> value;
            case Integer ignored -> value;
            case Long ignored -> value;
            case Float ignored -> value;
            case Double ignored -> value;
            case Boolean ignored -> value;
            case RandomDraw ignored -> value;
            case ScaledDraw ignored -> value;
            case RandomComparison ignored -> value;
            case DefaultStack ignored -> value;
            case ParameterValue ignored -> value;
            case TableReference ignored -> value;
            case ResourceLocation ignored -> value;
            default -> new IdentityValue(value);
        };
    }

    private static @Nullable Object copyValue(@Nullable Object value, IdentityHashMap<Object, Object> copies) {
        if (value == null) return null;
        Object copy = copies.get(value);
        if (copy != null) return copy;
        copy = switch (value) {
            case DropList list -> list.copy(copies);
            case DropStream stream -> new DropStream((DropList) copyValue(stream.list(), copies));
            case StackObject item -> new StackObject(item.identity, item.state);
            case SeededRandom random -> new SeededRandom(random);
            case ItemIterator iterator -> new ItemIterator(iterator.identity, iterator.liveSource, iterator.values, iterator.index);
            case Callback callback -> new Callback(callback.target(),
                    Arrays.stream(callback.captures()).map(capture -> copyValue(capture, copies)).toArray());
            case Optional<?> option -> option.map(element -> copyValue(element, copies));
            default -> value;
        };
        if (copy != value) copies.put(value, copy);
        return copy;
    }

    private Path path(Operation operation, List<ItemStack> items, List<Draw> draws, @Nullable Item removed) {
        return path(operation, items, draws, removed, List.of());
    }

    private Path path(Operation operation, List<ItemStack> items, List<Draw> draws, @Nullable Item removed,
                      List<ResourceLocation> possibleItems) {
        double chance = decisions.chance();
        Trigger trigger = opaqueTrigger ? (chance == 1 ? Trigger.WORLD_FACT : Trigger.UPPER_BOUND) : Trigger.INDEPENDENT;
        return new Path(decisions.inputs(), repeatedConditions, operation, chance, items, removed,
                decisions.parameters(), decisions.tables(), trigger, PathNotes.DEFAULT, draws, possibleItems);
    }

    private Path residual() {
        return path(Operation.UNKNOWN, List.of(), List.of(), null);
    }

    private @Nullable Path result(Object result) {
        if (!(result instanceof DropList drops)) throw Unsupported.INSTANCE;
        List<Draw> draws = List.of();
        if (drops.draws.size() == executedDraws.size()) {
            for (int index = 0; index < drops.draws.size(); index++) {
                if (drops.draws.get(index) != index) throw Unsupported.INSTANCE;
            }
            draws = executedDraws;
        } else if (!(drops.draws.isEmpty() && executedDraws.size() == 1 && Boolean.TRUE.equals(decisions.rawEmpty()))) {
            throw Unsupported.INSTANCE;
        }
        if (drops.unchanged()) return null;
        List<ItemStack> items = new ArrayList<>();
        Set<ResourceLocation> possibleItems = new LinkedHashSet<>();
        boolean unknownItems = drops.unknownItems;
        for (Object element : drops.items) {
            if (element instanceof DefaultStack(var item)) {
                if (escapedInputs.contains(item)) unknownItems = true;
                else possibleItems.add(BuiltInRegistries.ITEM.getKey(item));
                continue;
            }
            ItemStack stack = snapshot(element);
            if (stack == null) unknownItems = true;
            else items.add(stack);
        }
        if (drops.removedItem != null) {
            if (!drops.keepsInput || !draws.isEmpty() || !items.isEmpty() || !possibleItems.isEmpty() || unknownItems) {
                throw Unsupported.INSTANCE;
            }
            return path(Operation.REMOVE_ITEM, List.of(), List.of(), drops.removedItem);
        }
        if (unknownItems || !possibleItems.isEmpty()) {
            if (!draws.isEmpty()) throw Unsupported.INSTANCE;
            Operation operation = drops.keepsInput
                    ? (unknownItems ? Operation.UNKNOWN_APPEND : Operation.APPEND_CANDIDATES)
                    : (unknownItems ? Operation.UNKNOWN_REPLACE : Operation.REPLACE_CANDIDATES);
            return path(operation, items, List.of(), null, List.copyOf(possibleItems));
        }
        if (drops.keepsInput && draws.isEmpty() && items.isEmpty()) return null;
        Operation operation = drops.keepsInput ? (draws.isEmpty() ? Operation.APPEND : Operation.APPEND_RAW_TABLE) : Operation.REPLACE;
        return path(operation, items, draws, null);
    }

    private static Class<?> implementation(Class<?> type, String name) throws NoSuchMethodException {
        return implementation(type, name, ENTRY);
    }

    private static Class<?> implementation(Class<?> type, String name, String descriptor) throws NoSuchMethodException {
        for (Class<?> owner = type; owner != null; owner = owner.getSuperclass()) {
            for (var method : owner.getDeclaredMethods()) {
                if (method.getName().equals(name) && Type.getMethodDescriptor(method).equals(descriptor)) return owner;
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static MethodNode method(Class<?> owner, String name, String descriptor, boolean isStatic) {
        return method(LootModifierCode.require(owner), name, descriptor, isStatic);
    }

    private static MethodNode method(ClassNode code, String name, String descriptor, boolean isStatic) {
        for (MethodNode candidate : code.methods) {
            if (candidate.name.equals(name) && candidate.desc.equals(descriptor)
                    && ((candidate.access & Opcodes.ACC_STATIC) != 0) == isStatic
                    && (candidate.access & (Opcodes.ACC_SYNCHRONIZED | Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) == 0
                    && candidate.tryCatchBlocks.isEmpty()) {
                return candidate;
            }
        }
        throw Unsupported.INSTANCE;
    }

    private @Nullable Object transfer(Frame frame, AbstractInsnNode instruction) throws ReflectiveOperationException {
        Class<?> owner = frame.owner;
        Object[] locals = frame.locals;
        ArrayList<Object> stack = frame.stack;
        int opcode = instruction.getOpcode();
        switch (opcode) {
            case -1, Opcodes.NOP -> { }
            case Opcodes.ACONST_NULL -> stack.add(null);
            case Opcodes.ALOAD, Opcodes.ILOAD, Opcodes.FLOAD, Opcodes.DLOAD, Opcodes.LLOAD ->
                    stack.add(locals[((VarInsnNode) instruction).var]);
            case Opcodes.ASTORE, Opcodes.ISTORE, Opcodes.FSTORE, Opcodes.DSTORE, Opcodes.LSTORE ->
                    locals[((VarInsnNode) instruction).var] = stack.removeLast();
            case Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2 -> stack.add((float) (opcode - Opcodes.FCONST_0));
            case Opcodes.DCONST_0, Opcodes.DCONST_1 -> stack.add((double) (opcode - Opcodes.DCONST_0));
            case Opcodes.LCONST_0, Opcodes.LCONST_1 -> stack.add((long) (opcode - Opcodes.LCONST_0));
            case Opcodes.D2F, Opcodes.D2I, Opcodes.I2D -> {
                Object value = stack.removeLast();
                stack.add(switch (value) {
                    case Double number when opcode == Opcodes.D2F -> number.floatValue();
                    case Double number when opcode == Opcodes.D2I -> number.intValue();
                    case Integer number when opcode == Opcodes.I2D -> number.doubleValue();
                    case null, default -> opcode == Opcodes.I2D ? UnknownValue.WIDE : UnknownValue.SCALAR;
                });
            }
            case Opcodes.FADD, Opcodes.FSUB, Opcodes.FMUL, Opcodes.FDIV -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                if (left instanceof Float a && right instanceof Float b) {
                    stack.add(switch (opcode) {
                        case Opcodes.FADD -> a + b;
                        case Opcodes.FSUB -> a - b;
                        case Opcodes.FMUL -> a * b;
                        default -> a / b;
                    });
                } else stack.add(UnknownValue.SCALAR);
            }
            case Opcodes.DADD, Opcodes.DSUB, Opcodes.DMUL, Opcodes.DDIV -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                if (left instanceof Double a && right instanceof Double b) {
                    stack.add(switch (opcode) {
                        case Opcodes.DADD -> a + b;
                        case Opcodes.DSUB -> a - b;
                        case Opcodes.DMUL -> a * b;
                        default -> a / b;
                    });
                } else if (opcode == Opcodes.DMUL && left instanceof RandomDraw draw && right instanceof Double scale
                        && Double.isFinite(scale) && scale > 0) {
                    stack.add(new ScaledDraw(draw, scale, List.of()));
                } else if (opcode == Opcodes.DSUB && right instanceof Double weight && Double.isFinite(weight)
                        && left instanceof ScaledDraw(var draw, var scale, var prior) && prior.size() < MAX_PATHS) {
                    var weights = new ArrayList<>(prior);
                    weights.add(weight);
                    stack.add(new ScaledDraw(draw, scale, List.copyOf(weights)));
                } else stack.add(UnknownValue.WIDE);
            }
            case Opcodes.LXOR, Opcodes.LMUL -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                if (left instanceof Long a && right instanceof Long b) stack.add(opcode == Opcodes.LXOR ? a ^ b : a * b);
                else stack.add(UnknownValue.WIDE);
            }
            case Opcodes.LDC -> stack.add(((LdcInsnNode) instruction).cst);
            case Opcodes.DUP -> stack.add(stack.getLast());
            case Opcodes.POP -> stack.removeLast();
            case Opcodes.POP2 -> {
                Object value = stack.removeLast();
                if (!(value instanceof Long || value instanceof Double || value == UnknownValue.WIDE
                        || value instanceof RandomDraw draw && draw.steps() == DOUBLE_RANDOM_STEPS
                        || value instanceof ScaledDraw)) stack.removeLast();
            }
            case Opcodes.BIPUSH, Opcodes.SIPUSH -> stack.add(((IntInsnNode) instruction).operand);
            case Opcodes.ICONST_M1, Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2,
                 Opcodes.ICONST_3, Opcodes.ICONST_4, Opcodes.ICONST_5 -> stack.add(opcode - Opcodes.ICONST_0);
            case Opcodes.NEW -> {
                if (readOnlyCallback) throw Unsupported.INSTANCE;
                String type = ((TypeInsnNode) instruction).desc;
                if (type.equals(LIST) || type.equals(ARRAY_LIST)) stack.add(new DropList(type, false));
                else if (type.equals(ITEM_STACK)) stack.add(new StackObject());
                else if (type.equals(JAVA_RANDOM)) stack.add(new SeededRandom());
                else if (!conditionMode) stack.add(UnknownValue.FRESH);
                else throw Unsupported.INSTANCE;
            }
            case Opcodes.CHECKCAST -> {
                String type = ((TypeInsnNode) instruction).desc;
                Object value = stack.getLast();
                if (value instanceof ParameterValue parameter) {
                    Class<?> expected = resolveType(owner, type);
                    if (!expected.isAssignableFrom(parameter.key().type())
                            && !Boolean.TRUE.equals(knownParameter(parameter.id(), expected))
                            && !Boolean.FALSE.equals(knownParameter(parameter.id(), null))) throw Unsupported.INSTANCE;
                } else if (!validCast(owner, type, value)) throw Unsupported.INSTANCE;
            }
            case Opcodes.INSTANCEOF -> {
                Object value = stack.removeLast();
                Class<?> type = resolveType(owner, ((TypeInsnNode) instruction).desc);
                if (value instanceof ParameterValue parameter) stack.add(observesParameter(parameter.id(), type));
                else if (value == null) stack.add(false);
                else if (opaque(value)) stack.add(UnknownValue.SCALAR);
                else throw Unsupported.INSTANCE;
            }
            case Opcodes.GETSTATIC -> stack.add(platformConstant(owner, (FieldInsnNode) instruction));
            case Opcodes.GETFIELD -> {
                var field = (FieldInsnNode) instruction;
                Object receiver = stack.removeLast();
                try {
                    stack.add(readField(field, receiver));
                } catch (Unsupported failure) {
                    if (conditionMode || readOnlyCallback || protectedValue(receiver)) throw failure;
                    stack.add(unknown(Type.getType(field.desc)));
                }
            }
            case Opcodes.INVOKEDYNAMIC -> {
                var dynamic = (InvokeDynamicInsnNode) instruction;
                if (dynamic.bsm.getTag() != Opcodes.H_INVOKESTATIC || !dynamic.bsm.getOwner().equals(METAFACTORY)
                        || !dynamic.bsm.getName().equals("metafactory")
                        || !(dynamic.bsmArgs[1] instanceof Handle target)) throw Unsupported.INSTANCE;
                stack.add(new Callback(target, arguments(stack, Type.getArgumentTypes(dynamic.desc).length)));
            }
            case Opcodes.INVOKEINTERFACE, Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC -> {
                var call = (MethodInsnNode) instruction;
                Object[] values = arguments(stack, Type.getArgumentTypes(call.desc).length);
                Object receiver = opcode == Opcodes.INVOKESTATIC ? null : stack.removeLast();
                Object value;
                try {
                    value = invoke(owner, call, receiver, values);
                } catch (Unsupported | ReflectiveOperationException | LinkageError | LootModifierCode.Unavailable failure) {
                    if (conditionMode || readOnlyCallback) throw failure;
                    value = opaqueCall(call, receiver, values);
                }
                Type returnType = Type.getReturnType(call.desc);
                if (value instanceof Call(var targetOwner, var targetMethod, var targetArguments)) {
                    enter(targetOwner, targetMethod, targetArguments);
                } else if (returnType.getSort() != Type.VOID) stack.add(value);
            }
            case Opcodes.DCMPG, Opcodes.DCMPL, Opcodes.FCMPG, Opcodes.FCMPL -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                stack.add(opaque(left) || opaque(right) ? UnknownValue.SCALAR : compareNumbers(left, right, opcode));
            }
            case Opcodes.LCMP -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                if (left instanceof Long first && right instanceof Long second) stack.add(Long.compare(first, second));
                else if (opaque(left) || opaque(right)) stack.add(UnknownValue.SCALAR);
                else throw Unsupported.INSTANCE;
            }
            case Opcodes.ARRAYLENGTH -> {
                Object value = stack.removeLast();
                if (value instanceof LootItemCondition[] conditions) stack.add(conditions.length);
                else if (opaque(value)) stack.add(UnknownValue.SCALAR);
                else throw Unsupported.INSTANCE;
            }
            case Opcodes.AALOAD -> {
                Object index = stack.removeLast();
                Object array = stack.removeLast();
                if (array instanceof LootItemCondition[] values && index instanceof Integer slot
                        && slot >= 0 && slot < values.length) stack.add(values[slot]);
                else if (opaque(array)) stack.add(UnknownValue.REFERENCE);
                else throw Unsupported.INSTANCE;
            }
            case Opcodes.IINC -> {
                var increment = (IincInsnNode) instruction;
                Object value = locals[increment.var];
                locals[increment.var] = value instanceof Integer integer ? integer + increment.incr : UnknownValue.SCALAR;
            }
            case Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPGE, Opcodes.IF_ICMPLT,
                 Opcodes.IF_ICMPGT, Opcodes.IF_ICMPLE -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                var target = ((JumpInsnNode) instruction).label;
                if (opaque(left) || opaque(right)) throw new OpaqueBranch(target);
                if (branchMatches(Integer.compare(integer(left), integer(right)), opcode - Opcodes.IF_ICMPEQ + Opcodes.IFEQ))
                    frame.next = target;
            }
            case Opcodes.IFNULL, Opcodes.IFNONNULL -> {
                Object value = stack.removeLast();
                var target = ((JumpInsnNode) instruction).label;
                boolean present = switch (value) {
                    case UnknownValue.REFERENCE -> throw new OpaqueBranch(target);
                    case ParameterValue parameter -> observesParameter(parameter.id(), null);
                    case null -> false;
                    default -> true;
                };
                if (present == (opcode == Opcodes.IFNONNULL)) frame.next = target;
            }
            case Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                var target = ((JumpInsnNode) instruction).label;
                if (opaque(left) || opaque(right) || left instanceof ParameterValue || right instanceof ParameterValue
                        || left instanceof Symbol || right instanceof Symbol) {
                    throw new OpaqueBranch(target);
                }
                if ((left == right) == (opcode == Opcodes.IF_ACMPEQ)) frame.next = target;
            }
            case Opcodes.IFEQ, Opcodes.IFNE, Opcodes.IFGE, Opcodes.IFLT, Opcodes.IFLE, Opcodes.IFGT -> {
                Object value = stack.removeLast();
                var target = ((JumpInsnNode) instruction).label;
                boolean jump;
                if (value instanceof StructureLookup(var location)) {
                    if (readOnlyCallback) throw Unsupported.INSTANCE;
                    jump = branchMatches(observesLocation(location) ? 1 : 0, opcode);
                } else if (value instanceof LootItemCondition condition && (opcode == Opcodes.IFEQ || opcode == Opcodes.IFNE)) {
                    if (readOnlyCallback) throw Unsupported.INSTANCE;
                    jump = opcode == Opcodes.IFNE;
                    verifyGuard(jump ? instruction.getNext() : target, locals);
                    repeatedConditions.add(condition);
                } else if (value instanceof RandomComparison comparison) {
                    jump = randomBranch(comparison, opcode);
                } else if (opaque(value) || value == Symbol.REMOVED_ITEMS) {
                    throw new OpaqueBranch(target);
                } else {
                    jump = branchMatches(value instanceof Boolean bool ? (bool ? 1 : 0) : integer(value), opcode);
                }
                if (jump) frame.next = target;
            }
            case Opcodes.GOTO -> frame.next = ((JumpInsnNode) instruction).label;
            case Opcodes.ARETURN, Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN, Opcodes.DRETURN -> {
                return new Returned(stack.removeLast());
            }
            case Opcodes.RETURN -> { return new Returned(null); }
            default -> throw Unsupported.INSTANCE;
        }
        return null;
    }

    private static boolean opaque(@Nullable Object value) {
        return value instanceof UnknownValue;
    }

    private static @Nullable Object unknown(Type type) {
        return switch (type.getSort()) {
            case Type.OBJECT, Type.ARRAY -> UnknownValue.REFERENCE;
            case Type.DOUBLE, Type.LONG -> UnknownValue.WIDE;
            case Type.VOID -> null;
            default -> UnknownValue.SCALAR;
        };
    }

    private static boolean protectedValue(@Nullable Object value) {
        return switch (value) {
            case DropList ignored -> true;
            case DropStream ignored -> true;
            case SeededRandom ignored -> true;
            case ItemIterator ignored -> true;
            case StackObject ignored -> true;
            case DefaultStack ignored -> true;
            case ValueStream ignored -> true;
            case DoubleValues ignored -> true;
            case ItemStack ignored -> true;
            case Callback callback -> Arrays.stream(callback.captures()).anyMatch(LootModifierCompiler::protectedValue);
            case Optional<?> option -> option.isPresent() && protectedValue(option.get());
            case Symbol symbol -> symbol == Symbol.INPUT_STACK;
            case null, default -> false;
        };
    }

    private static boolean accessesRandom(@Nullable Object value) {
        return value == Symbol.CONTEXT || value == Symbol.RANDOM
                || value instanceof Callback callback && Arrays.stream(callback.captures()).anyMatch(LootModifierCompiler::accessesRandom);
    }

    private @Nullable Object opaqueCall(MethodInsnNode call, @Nullable Object receiver, Object[] arguments) {
        forgetMutations(receiver);
        for (Object argument : arguments) forgetMutations(argument);
        opaqueRandom |= accessesRandom(receiver) || Arrays.stream(arguments).anyMatch(LootModifierCompiler::accessesRandom);
        return unknown(Type.getReturnType(call.desc));
    }

    private void forgetMutations(@Nullable Object value) {
        switch (value) {
            case null -> {}
            case StackObject item -> item.state = null;
            case Callback callback -> {
                for (Object capture : callback.captures()) forgetMutations(capture);
            }
            case Optional<?> option -> option.ifPresent(this::forgetMutations);
            default -> {
                if (protectedValue(value)) throw Unsupported.INSTANCE;
                if (!(value instanceof Symbol || opaque(value) || value instanceof Number || value instanceof Boolean
                        || value instanceof String || value instanceof ResourceLocation)) escapedInputs.add(value);
            }
        }
    }

    private boolean observesLocation(LocationCheck location) {
        if (server == null) throw Unsupported.INSTANCE;
        var identity = ConditionIdentity.ofRaw(location, RegistryOps.create(JsonOps.INSTANCE, server.registryAccess()));
        if (!identity.semantic()) throw Unsupported.INSTANCE;
        Boolean value = decisions.locations().get(identity);
        if (value == null) throw new ObserveLocation(identity);
        LootItemCondition gate = value ? location : new InvertedLootItemCondition(location);
        if (observedLocations.add(identity)) repeatedConditions.add(gate);
        return value;
    }

    private LocationCheck structureCondition(String descriptor, Object argument) {
        if (server == null) throw Unsupported.INSTANCE;
        var registry = server.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var parameters = Type.getArgumentTypes(descriptor);
        if (!parameters[0].equals(Type.getType(BlockPos.class))
                || !Type.getReturnType(descriptor).equals(Type.getType(StructureStart.class))) throw Unsupported.INSTANCE;
        if (parameters[1].equals(Type.getType(Structure.class)) && argument instanceof Structure structure) {
            var key = registry.getResourceKey(structure).orElseThrow(() -> Unsupported.INSTANCE);
            var holder = registry.getHolder(key).orElseThrow(() -> Unsupported.INSTANCE);
            return LoadedLootLocation.structurePieceCondition(HolderSet.direct(holder));
        }
        if (parameters[1].equals(Type.getType(TagKey.class))
                && argument instanceof TagKey<?>(ResourceKey<?> registryKey, ResourceLocation location)
                && registryKey.equals(Registries.STRUCTURE)) {
            var tag = TagKey.create(Registries.STRUCTURE, location);
            var holders = registry.getTag(tag).orElseThrow(() -> Unsupported.INSTANCE);
            return LoadedLootLocation.structurePieceCondition(HolderSet.direct(holders.stream().toList()));
        }
        if (parameters[1].equals(Type.getType(HolderSet.class))
                && (argument instanceof HolderSet.Direct<?> || argument instanceof HolderSet.Named<?>)) {
            var holders = (HolderSet<?>) argument;
            List<Holder<Structure>> resolved = new ArrayList<>();
            for (var holder : holders) {
                if (resolved.size() >= MAX_INSTRUCTIONS || !(holder.value() instanceof Structure structure)) {
                    throw Unsupported.INSTANCE;
                }
                var key = registry.getResourceKey(structure).orElseThrow(() -> Unsupported.INSTANCE);
                var current = registry.getHolder(key).orElseThrow(() -> Unsupported.INSTANCE);
                if (current != holder) throw Unsupported.INSTANCE;
                resolved.add(current);
            }
            return LoadedLootLocation.structurePieceCondition(HolderSet.direct(resolved));
        }
        throw Unsupported.INSTANCE;
    }

    private static boolean validCast(Class<?> owner, String name, Object value) throws ClassNotFoundException {
        if (value == null || opaque(value)) return true;
        if (value instanceof DropList list) return resolveType(owner, name).isAssignableFrom(resolveType(owner, list.type));
        return switch (name) {
            case "java/lang/Boolean" -> value instanceof Boolean;
            case "java/lang/Double" -> value instanceof Double;
            case "java/lang/Float" -> value instanceof Float;
            case "java/lang/Integer" -> value instanceof Integer;
            default -> switch (value) {
                case TableReference ignored -> name.equals(TABLE);
                case StackObject ignored -> name.equals(ITEM_STACK);
                case DefaultStack ignored -> name.equals(ITEM_STACK);
                case Symbol symbol -> name.equals(ITEM_STACK) && symbol == Symbol.INPUT_STACK;
                default -> resolveType(owner, name).isInstance(value);
            };
        };
    }

    private static boolean truth(Object value) {
        if (value instanceof Boolean bool) return bool;
        if (value instanceof Integer integer) return integer != 0;
        throw Unsupported.INSTANCE;
    }

    private static int integer(Object value) {
        if (value instanceof Integer integer) return integer;
        throw Unsupported.INSTANCE;
    }

    private void verifyGuard(AbstractInsnNode failure, Object[] locals) {
        if (frames.size() != 1 || !executedDraws.isEmpty()) throw Unsupported.INSTANCE;
        while (failure != null && failure.getOpcode() == -1) failure = failure.getNext();
        if (!(failure instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ALOAD
                || !(locals[load.var] instanceof DropList list) || !list.unchanged()
                || failure.getNext() == null || failure.getNext().getOpcode() != Opcodes.ARETURN) throw Unsupported.INSTANCE;
    }

    private static Object compareNumbers(Object left, Object right, int opcode) {
        int nanOrder = opcode == Opcodes.FCMPG || opcode == Opcodes.DCMPG ? 1 : -1;
        if (right instanceof Number threshold && (left instanceof RandomDraw || left instanceof ScaledDraw)) {
            double value = threshold.doubleValue();
            return Double.isNaN(value) ? nanOrder : randomComparison(left, value, false);
        }
        if (left instanceof Number threshold && (right instanceof RandomDraw || right instanceof ScaledDraw)) {
            double value = threshold.doubleValue();
            return Double.isNaN(value) ? nanOrder : randomComparison(right, value, true);
        }
        if (left instanceof Number first && right instanceof Number second) {
            double a = first.doubleValue();
            double b = second.doubleValue();
            if (Double.isNaN(a) || Double.isNaN(b)) return nanOrder;
            if (a == b) return 0;
            return Double.compare(a, b);
        }
        throw Unsupported.INSTANCE;
    }

    private static RandomComparison randomComparison(Object sample, double threshold, boolean reversed) {
        if (sample instanceof ScaledDraw draw) {
            return new RandomComparison(draw.draw(), draw.firstRank(threshold, false), draw.firstRank(threshold, true), reversed);
        }
        var draw = (RandomDraw) sample;
        double scaled = threshold * draw.steps();
        long below = (long) Math.clamp(Math.ceil(scaled), 0, draw.steps());
        long atMost = threshold >= 1 ? draw.steps() : (long) Math.clamp(Math.floor(scaled) + 1, 0, draw.steps());
        return new RandomComparison(draw, below, atMost, reversed);
    }

    private boolean randomBranch(RandomComparison comparison, int opcode) {
        var draw = comparison.draw();
        long below = comparison.below();
        long atMost = comparison.atMost();
        var current = decisions.random().getOrDefault(draw, new RandomRange(0, draw.steps()));
        boolean jump = randomBranchAt(current.start(), below, atMost, comparison.reversed(), opcode);
        List<RandomRange> partitions = new ArrayList<>(3);
        long start = current.start();
        boolean previous = jump;
        for (long cut : new long[]{below, atMost}) {
            if (cut <= start || cut >= current.end()) continue;
            boolean after = randomBranchAt(cut, below, atMost, comparison.reversed(), opcode);
            if (previous == after) continue;
            partitions.add(new RandomRange(start, cut));
            start = cut;
            previous = after;
        }
        if (partitions.isEmpty()) return jump;
        partitions.add(new RandomRange(start, current.end()));
        throw new ObserveRandom(draw, partitions);
    }

    private static boolean randomBranchAt(long rank, long below, long atMost, boolean reversed, int opcode) {
        int order = rank < below ? -1 : rank < atMost ? 0 : 1;
        return branchMatches(reversed ? -order : order, opcode);
    }

    private static boolean branchMatches(int order, int opcode) {
        return switch (opcode) {
            case Opcodes.IFEQ -> order == 0;
            case Opcodes.IFNE -> order != 0;
            case Opcodes.IFLT -> order < 0;
            case Opcodes.IFLE -> order <= 0;
            case Opcodes.IFGE -> order >= 0;
            case Opcodes.IFGT -> order > 0;
            default -> throw Unsupported.INSTANCE;
        };
    }

    private @Nullable Object readField(FieldInsnNode field, Object receiver)
            throws ReflectiveOperationException {
        if (receiver == null || escapedInputs.contains(receiver)) throw Unsupported.INSTANCE;
        // 字节码中的字段所有者可以是声明类的子类。
        Class<?> declaring = receiver.getClass();
        while (declaring != null && !Type.getInternalName(declaring).equals(field.owner))
            declaring = declaring.getSuperclass();
        for (; declaring != null; declaring = declaring.getSuperclass()) {
            for (var candidate : declaring.getDeclaredFields()) {
                if (candidate.getName().equals(field.name) && Type.getDescriptor(candidate.getType()).equals(field.desc)
                        && !Modifier.isStatic(candidate.getModifiers())
                        && candidate.trySetAccessible()) {
                    return inputs.read(candidate, receiver);
                }
            }
        }
        throw Unsupported.INSTANCE;
    }

    private Object platformConstant(Class<?> owner, FieldInsnNode field) throws ReflectiveOperationException {
        if (field.owner.equals(REGISTRIES) && field.desc.equals(KEY)) {
            if (field.name.equals("LOOT_TABLE")) return Registries.LOOT_TABLE;
            if (field.name.equals("STRUCTURE")) return Registries.STRUCTURE;
        }
        if (field.owner.equals(ITEM_STACK) && field.name.equals("EMPTY") && field.desc.equals(Type.getDescriptor(ItemStack.class)))
            return ItemStack.EMPTY;
        if (field.owner.equals(Type.getInternalName(Items.class)) && field.desc.equals(Type.getDescriptor(Item.class))) {
            var constant = Items.class.getField(field.name);
            if (Modifier.isStatic(constant.getModifiers()) && Modifier.isFinal(constant.getModifiers())
                    && constant.getType() == Item.class) return constant.get(null);
            throw Unsupported.INSTANCE;
        }
        if (field.owner.equals(Type.getInternalName(StructureTags.class)) && field.desc.equals(Type.getDescriptor(TagKey.class))) {
            var constant = StructureTags.class.getField(field.name);
            if (Modifier.isFinal(constant.getModifiers()) && Modifier.isStatic(constant.getModifiers())
                    && constant.get(null) instanceof TagKey<?> key && key.registry().equals(Registries.STRUCTURE)) return key;
        }
        if (field.owner.equals(Type.getInternalName(LootContextParams.class)) && field.desc.equals(PARAMETER)) {
            var constant = LootContextParams.class.getField(field.name);
            if (constant.getType() == LootContextParam.class && Modifier.isStatic(constant.getModifiers())
                    && Modifier.isFinal(constant.getModifiers())
                    && constant.getGenericType() instanceof ParameterizedType generic
                    && generic.getActualTypeArguments()[0] instanceof Class<?> type) {
                return new ParameterKey((LootContextParam<?>) constant.get(null), type);
            }
        }
        if (conditionMode) {
            Class<?> declaring = resolveType(owner, field.owner);
            var source = owner.getProtectionDomain().getCodeSource();
            if (source == null || !source.equals(declaring.getProtectionDomain().getCodeSource())) throw Unsupported.INSTANCE;
            var constant = declaring.getDeclaredField(field.name);
            int modifiers = constant.getModifiers();
            if (Modifier.isStatic(modifiers)
                    && field.desc.equals(Type.getDescriptor(constant.getType())) && constant.trySetAccessible()) {
                Object value = constant.get(null);
                if (value != null) return value;
            }
        }
        if (initializedType != null && !readOnlyCallback) {
            for (Class<?> declaring = initializedType; declaring != null; declaring = declaring.getSuperclass()) {
                if (!Type.getInternalName(declaring).equals(field.owner)) continue;
                var member = declaring.getDeclaredField(field.name);
                if (Modifier.isStatic(member.getModifiers()) && Collection.class.isAssignableFrom(member.getType())
                        && field.desc.equals(Type.getDescriptor(member.getType())) && member.trySetAccessible()) {
                    var value = inputs.read(member, null);
                    if (value instanceof Collection<?> collection && knownCollection(collection)) return collection;
                }
                break;
            }
        }
        if (!conditionMode) return unknown(Type.getType(field.desc));
        throw Unsupported.INSTANCE;
    }

    private static Object[] arguments(ArrayList<Object> stack, int count) {
        var result = new Object[count];
        for (int i = count - 1; i >= 0; i--) result[i] = stack.removeLast();
        return result;
    }

    private Object invoke(Class<?> owner, MethodInsnNode call, Object receiver, Object[] args)
            throws ReflectiveOperationException {
        String signature = call.name + call.desc;
        if (conditionMode) return conditionCall(call, receiver, args);
        if (readOnlyCallback && (protectedValue(receiver) || accessesRandom(receiver)
                || Arrays.stream(args).anyMatch(value -> protectedValue(value) || accessesRandom(value)))) {
            throw Unsupported.INSTANCE;
        }
        if (call.owner.equals(ITEM_STACK) && receiver == Symbol.INPUT_STACK
                && signature.equals("is(" + Type.getDescriptor(Item.class) + ")Z") && args[0] instanceof Item item) {
            return new InputTest(item, true);
        }
        if (receiver instanceof DropStream(var drops) && call.owner.equals(Type.getInternalName(Stream.class))
                && call.desc.equals("(Ljava/util/function/Predicate;)Z")
                && (call.name.equals("anyMatch") || call.name.equals("noneMatch")) && args[0] instanceof Callback callback) {
            InputTest test = stackPredicate(owner, callback);
            if (!drops.draws.isEmpty() || drops.removedItem != null || drops.unknownItems) throw Unsupported.INSTANCE;
            boolean unresolved = false;
            for (Object element : drops.items) {
                var stack = snapshot(element);
                if (stack == null) unresolved = true;
                else if (test.observes(stack)) return call.name.equals("anyMatch");
            }
            boolean found = drops.keepsInput && observesInput(test);
            if (!found && unresolved) return UnknownValue.SCALAR;
            return found == call.name.equals("anyMatch");
        }
        if (receiver instanceof ValueStream(var source, var values)) {
            if (escapedInputs.contains(source)) throw Unsupported.INSTANCE;
            if (call.owner.equals(Type.getInternalName(Stream.class))
                    && signature.equals("anyMatch(" + Type.getDescriptor(Predicate.class) + ")Z") && args[0] instanceof Callback callback) {
                for (Object element : values) {
                    if (truth(readCallback(owner, callback, element))) return true;
                }
                return false;
            }
            if (call.owner.equals(Type.getInternalName(Stream.class))
                    && signature.equals("mapToDouble(" + Type.getDescriptor(ToDoubleFunction.class) + ")" + Type.getDescriptor(DoubleStream.class))
                    && args[0] instanceof Callback callback) {
                double[] mapped = new double[values.size()];
                for (int index = 0; index < mapped.length; index++) {
                    if (!(readCallback(owner, callback, values.get(index)) instanceof Number number)) throw Unsupported.INSTANCE;
                    mapped[index] = number.doubleValue();
                }
                return new DoubleValues(mapped);
            }
        }
        if (receiver instanceof DoubleValues(var values) && call.owner.equals(Type.getInternalName(DoubleStream.class))
                && signature.equals("sum()D")) return Arrays.stream(values).sum();
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getRandom()" + Type.getDescriptor(RandomSource.class))) return Symbol.RANDOM;
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getQueriedLootTableId()" + Type.getDescriptor(ResourceLocation.class)))
            return Symbol.QUERIED_TABLE;
        if ((call.owner.equals(LOCATION) && signature.equals("equals(Ljava/lang/Object;)Z"))
                || (call.owner.equals(Type.getInternalName(Objects.class))
                && signature.equals("equals(Ljava/lang/Object;Ljava/lang/Object;)Z"))) {
            Object first = call.getOpcode() == Opcodes.INVOKESTATIC ? args[1] : receiver;
            if (first == Symbol.QUERIED_TABLE && args[0] instanceof ResourceLocation table)
                return observesTable(new TableIds(Set.of(table)));
            if (args[0] == Symbol.QUERIED_TABLE && first instanceof ResourceLocation table)
                return observesTable(new TableIds(Set.of(table)));
            if (first instanceof ResourceLocation id && args[0] instanceof ResourceLocation other) return id.equals(other);
        }
        if (call.owner.equals(LOCATION) && call.getOpcode() == Opcodes.INVOKESTATIC) {
            if (signature.equals("parse(Ljava/lang/String;)" + Type.getDescriptor(ResourceLocation.class))
                    && args[0] instanceof String id) {
                var location = ResourceLocation.tryParse(id);
                if (location != null) return location;
            }
            if (signature.equals("fromNamespaceAndPath(Ljava/lang/String;Ljava/lang/String;)"
                    + Type.getDescriptor(ResourceLocation.class)) && args[0] instanceof String namespace
                    && args[1] instanceof String path) {
                var location = ResourceLocation.tryBuild(namespace, path);
                if (location != null) return location;
            }
        }
        if (call.owner.equals(LOCATION) && receiver == Symbol.QUERIED_TABLE && signature.equals("getPath()Ljava/lang/String;"))
            return Symbol.QUERIED_PATH;
        if (call.owner.equals(LOCATION) && receiver == Symbol.QUERIED_TABLE && signature.equals("toString()Ljava/lang/String;"))
            return Symbol.QUERIED_ID;
        if (call.owner.equals(Type.getInternalName(String.class)) && signature.equals("equals(Ljava/lang/Object;)Z")) {
            if (receiver == Symbol.QUERIED_ID && args[0] instanceof String literal) return observesTableId(literal);
            if (args[0] == Symbol.QUERIED_ID && receiver instanceof String literal) return observesTableId(literal);
            if (receiver instanceof String string && args[0] instanceof String other) return string.equals(other);
        }
        if (call.owner.equals(Type.getInternalName(String.class)) && receiver == Symbol.QUERIED_PATH
                && signature.equals("startsWith(Ljava/lang/String;)Z") && args[0] instanceof String prefix)
            return observesTable(new TablePrefix(prefix));
        if (call.owner.equals(Type.getInternalName(String.class)) && signature.equals("startsWith(Ljava/lang/String;)Z")
                && args[0] instanceof String prefix) {
            if (receiver instanceof String string) return string.startsWith(prefix);
            if (receiver == Symbol.QUERIED_ID && server != null) {
                Set<ResourceLocation> matches = new LinkedHashSet<>();
                for (var id : server.reloadableRegistries().getKeys(Registries.LOOT_TABLE)) {
                    if (!work.spend()) throw Unsupported.INSTANCE;
                    if (id.toString().startsWith(prefix)) matches.add(id);
                }
                return observesTable(new TableIds(matches));
            }
        }
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && args.length == 1 && args[0] instanceof ParameterKey parameter) {
            if (signature.equals("hasParam(" + PARAMETER + ")Z")) return observesParameter(parameter.id(), null);
            if (signature.equals("getParamOrNull(" + PARAMETER + ")Ljava/lang/Object;")
                    || signature.equals("getParam(" + PARAMETER + ")Ljava/lang/Object;")
                    && Boolean.TRUE.equals(knownParameter(parameter.id(), null))) return new ParameterValue(parameter);
        }
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getLevel()" + Type.getDescriptor(ServerLevel.class))) return Symbol.SERVER_LEVEL;
        if (call.owner.equals(Type.getInternalName(ServerLevel.class)) && receiver == Symbol.SERVER_LEVEL
                && signature.equals("structureManager()" + Type.getDescriptor(StructureManager.class))) return Symbol.STRUCTURE_MANAGER;
        if (call.owner.equals(Type.getInternalName(ServerLevel.class)) && receiver == Symbol.SERVER_LEVEL
                && signature.equals("registryAccess()" + Type.getDescriptor(RegistryAccess.class))) return Symbol.REGISTRY_ACCESS;
        if (call.owner.equals(Type.getInternalName(RegistryAccess.class)) && receiver == Symbol.REGISTRY_ACCESS
                && signature.equals("registryOrThrow(" + KEY + ")" + Type.getDescriptor(Registry.class))
                && args[0] == Registries.STRUCTURE) return Symbol.STRUCTURE_REGISTRY;
        if (call.owner.equals(Type.getInternalName(Registry.class)) && receiver == Symbol.STRUCTURE_REGISTRY
                && signature.equals("get(" + Type.getDescriptor(ResourceLocation.class) + ")Ljava/lang/Object;")
                && args[0] instanceof ResourceLocation id) {
            return Objects.requireNonNull(server).registryAccess().registryOrThrow(Registries.STRUCTURE).get(id);
        }
        if (call.owner.equals(Type.getInternalName(BlockPos.class)) && call.getOpcode() == Opcodes.INVOKESTATIC
                && signature.equals("containing(" + Type.getDescriptor(Position.class) + ")" + Type.getDescriptor(BlockPos.class))
                && args[0] instanceof ParameterValue parameter && parameter.id() == LootContextParams.ORIGIN
                && parameter.key().type() == Vec3.class) return Symbol.ORIGIN_BLOCK_POS;
        if (call.owner.equals(Type.getInternalName(StructureManager.class)) && receiver == Symbol.STRUCTURE_MANAGER
                && call.name.equals("getStructureWithPieceAt") && args.length == 2 && args[0] == Symbol.ORIGIN_BLOCK_POS) {
            return new StructureLookup(structureCondition(call.desc, args[1]));
        }
        if (call.owner.equals(Type.getInternalName(StructureStart.class)) && receiver instanceof StructureLookup lookup
                && signature.equals("isValid()Z")) return lookup;
        if (call.owner.equals(RANDOM) && receiver == Symbol.RANDOM) {
            if (opaqueRandom) return unknown(Type.getReturnType(call.desc));
            switch (signature) {
                case "nextFloat()F" -> { return new RandomDraw(randomDraws++, FLOAT_RANDOM_STEPS); }
                case "nextDouble()D" -> { return new RandomDraw(randomDraws++, DOUBLE_RANDOM_STEPS); }
                case "nextInt(I)I" -> {
                    int bound = integer(args[0]);
                    if (bound <= 0 || bound > MAX_PATHS) throw Unsupported.INSTANCE;
                    var draw = new RandomDraw(randomDraws, bound);
                    var range = decisions.random().get(draw);
                    if (range != null || bound == 1) {
                        randomDraws++;
                        return range == null ? 0 : (int) range.start();
                    }
                    var choices = new ArrayList<RandomRange>(bound);
                    for (int index = 0; index < bound; index++) choices.add(new RandomRange(index, index + 1));
                    throw new ObserveRandom(draw, choices);
                }
            }
        }
        if (receiver instanceof SeededRandom random && call.owner.equals(JAVA_RANDOM)) {
            if (signature.equals("<init>(J)V")) {
                if (args[0] instanceof Long seed) random.setSeed(seed);
                else random.unknown = true;
                return null;
            }
            if (random.unknown) return unknown(Type.getReturnType(call.desc));
            return switch (signature) {
                case "nextFloat()F" -> random.nextFloat();
                case "nextDouble()D" -> random.nextDouble();
                case "nextInt(I)I" -> {
                    int bound = integer(args[0]);
                    if (bound <= 0) throw Unsupported.INSTANCE;
                    yield random.nextInt(bound);
                }
                default -> throw Unsupported.INSTANCE;
            };
        }
        if (receiver instanceof Collection<?> values && !escapedInputs.contains(values) && knownCollection(values)) {
            switch (signature) {
                case "size()I" -> { return inspectCollection(values).size(); }
                case "isEmpty()Z" -> { return inspectCollection(values).isEmpty(); }
                case "contains(Ljava/lang/Object;)Z" -> {
                    if (args[0] != Symbol.QUERIED_TABLE) break;
                    Set<ResourceLocation> ids = new LinkedHashSet<>();
                    for (Object element : inspectCollection(values)) {
                        if (!(element instanceof ResourceLocation id)) throw Unsupported.INSTANCE;
                        ids.add(id);
                    }
                    return observesTable(new TableIds(ids));
                }
                case "get(I)Ljava/lang/Object;" -> {
                    if (!(values instanceof List<?>)) break;
                    var contents = inspectCollection(values);
                    int index = integer(args[0]);
                    if (index < 0 || index >= contents.size()) throw Unsupported.INSTANCE;
                    return contents.get(index);
                }
                case "iterator()Ljava/util/Iterator;" -> {
                    return new ItemIterator(new Object(), values, inspectCollection(values), 0);
                }
                case "stream()Ljava/util/stream/Stream;" -> { return new ValueStream(values, inspectCollection(values)); }
            }
        }
        if (call.owner.equals("java/util/Iterator") && receiver instanceof ItemIterator iterator) {
            if (escapedInputs.contains(iterator.liveSource)) throw Unsupported.INSTANCE;
            if (signature.equals("hasNext()Z")) return iterator.index < iterator.values.size();
            if (signature.equals("next()Ljava/lang/Object;") && iterator.index < iterator.values.size()) return iterator.values.get(iterator.index++);
        }
        if (call.owner.equals(CONDITION) && receiver instanceof LootItemCondition && args.length == 1
                && args[0] == Symbol.CONTEXT && signature.equals("test(Ljava/lang/Object;)Z")) return receiver;
        if (call.owner.equals(ITEM_STACK) && (receiver instanceof StackObject || receiver instanceof ItemStack))
            return stackCall(signature, receiver, args);
        if (receiver instanceof Item item && signature.equals("getDefaultInstance()" + Type.getDescriptor(ItemStack.class))
                && Item.class.isAssignableFrom(resolveType(owner, call.owner))
                && item != Items.AIR && item.getClass().getMethod("getDefaultInstance").getDeclaringClass() == Item.class
                && item.getClass().getMethod("asItem").getDeclaringClass() == Item.class) {
            return new DefaultStack(item);
        }
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getResolver()" + Type.getDescriptor(HolderGetter.Provider.class)))
            return Symbol.RESOLVER;
        if (call.owner.equals(RESOLVER) && receiver == Symbol.RESOLVER && args.length >= 1
                && args[0] == Registries.LOOT_TABLE) {
            if (signature.equals("lookupOrThrow(" + KEY + ")" + Type.getDescriptor(HolderGetter.class)))
                return Symbol.LOOKUP;
            if (signature.equals("get(" + KEY + KEY + ")Ljava/util/Optional;")) {
                return Optional.ofNullable(table(args[1]));
            }
        }
        if (call.owner.equals(LOOKUP) && receiver == Symbol.LOOKUP
                && signature.equals("getOrThrow(" + KEY + ")" + Type.getDescriptor(Holder.Reference.class))) {
            var table = table(args[0]);
            if (table != null) return table;
        }
        if (call.owner.equals(REFERENCE) && receiver instanceof TableReference
                && signature.equals("value()Ljava/lang/Object;")) return receiver;
        if (call.owner.equals("java/util/Objects") && signature.equals("requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;")
                && args[0] != null) return args[0];
        if (call.owner.equals("java/util/Optional") && receiver instanceof Optional<?> option
                && signature.equals("ifPresent(Ljava/util/function/Consumer;)V") && args[0] instanceof Callback callback) {
            return option.map(argument -> accept(owner, callback, argument)).orElse(null);
        }
        if (call.owner.equals(Type.getInternalName(Optional.class)) && receiver instanceof Optional<?> option) {
            if (signature.equals("isEmpty()Z")) return option.isEmpty();
            if (signature.equals("isPresent()Z")) return option.isPresent();
            if (signature.equals("get()Ljava/lang/Object;") && option.isPresent()) return option.get();
        }
        if (call.owner.equals(TABLE) && receiver instanceof TableReference(var tableId)
                && signature.equals("getRandomItemsRaw" + RAW_DRAW) && args[0] == Symbol.CONTEXT
                && args[1] instanceof Callback callback) {
            var drops = destination(owner, callback);
            if (decisions.rawEmpty() != null || executedDraws.size() >= MAX_PATHS) throw Unsupported.INSTANCE;
            drops.draws.add(executedDraws.size());
            executedDraws.add(new Draw(tableId, LootCallSite.Kind.MODIFIER_RAW));
            return null;
        }
        if (receiver instanceof DropList drops && resolveType(owner, call.owner).isAssignableFrom(resolveType(owner, drops.type))) {
            return switch (signature) {
                case "<init>()V" -> null;
                case "<init>(I)V" -> {
                    if (!(args[0] instanceof Integer capacity) || capacity < 0) throw Unsupported.INSTANCE;
                    yield null;
                }
                case "<init>(Ljava/util/Collection;)V", "<init>(Ljava/util/List;)V", COPY_OBJECT_COLLECTION, COPY_OBJECT_LIST -> {
                    addAll(drops, args[0]);
                    yield null;
                }
                case "add(Ljava/lang/Object;)Z" -> {
                    if (drops.observed) throw Unsupported.INSTANCE;
                    Object element = args[0];
                    boolean stack = element instanceof StackObject || element instanceof ItemStack || element instanceof DefaultStack;
                    if (!drops.type.equals(ARRAY_LIST) && !stack && !opaque(element))
                        throw Unsupported.INSTANCE;
                    if (drops.type.equals(ARRAY_LIST) && !stack && protectedValue(element))
                        throw Unsupported.INSTANCE;
                    drops.items.add(element);
                    yield true;
                }
                case "addAll(Ljava/util/Collection;)Z", ADD_ALL_OBJECT_LIST -> addAll(drops, args[0]);
                case "get(I)Ljava/lang/Object;", "getFirst()Ljava/lang/Object;", "getLast()Ljava/lang/Object;" -> {
                    int index = switch (call.name) {
                        case "getFirst" -> 0;
                        case "getLast" -> drops.items.size() - 1;
                        default -> integer(args[0]);
                    };
                    if (drops.keepsInput || !drops.draws.isEmpty() || drops.unknownItems || index < 0 || index >= drops.items.size())
                        throw Unsupported.INSTANCE;
                    yield drops.items.get(index);
                }
                case "clear()V" -> {
                    drops.clear();
                    yield null;
                }
                case "removeIf(Ljava/util/function/Predicate;)Z" -> {
                    if (!(args[0] instanceof Callback callback) || !drops.keepsInput || !drops.draws.isEmpty()
                            || !drops.items.isEmpty() || drops.removedItem != null || drops.unknownItems) {
                        throw Unsupported.INSTANCE;
                    }
                    drops.removedItem = stackPredicate(owner, callback).item();
                    yield Symbol.REMOVED_ITEMS;
                }
                case "isEmpty()Z" -> drops.unknownItems ? UnknownValue.SCALAR : isEmpty(drops);
                case "iterator()Ljava/util/Iterator;" -> new ItemIterator(new Object(), null, localValues(drops), 0);
                case "stream()Ljava/util/stream/Stream;" -> drops.type.equals(ARRAY_LIST)
                        && drops.items.stream().noneMatch(LootModifierCompiler::protectedValue)
                        ? new ValueStream(null, localValues(drops)) : new DropStream(drops);
                default -> throw Unsupported.INSTANCE;
            };
        }
        return helperCall(owner, call, receiver, args);
    }

    private static List<?> localValues(DropList list) {
        if (list.keepsInput || list.unknownItems || !list.draws.isEmpty() || list.removedItem != null
                || list.items.size() > MAX_INSTRUCTIONS || list.items.stream().anyMatch(LootModifierCompiler::protectedValue)) {
            throw Unsupported.INSTANCE;
        }
        list.observed = true;
        return new ArrayList<>(list.items);
    }

    private @Nullable Object readCallback(Class<?> owner, Callback callback, @Nullable Object element)
            throws ReflectiveOperationException {
        var sandbox = new LootModifierCompiler(server, false, inputs, null, work, true);
        sandbox.decisions = decisions;
        sandbox.escapedInputs.addAll(escapedInputs);
        var target = callback.target();
        int opcode = switch (target.getTag()) {
            case Opcodes.H_INVOKESTATIC -> Opcodes.INVOKESTATIC;
            case Opcodes.H_INVOKEVIRTUAL -> Opcodes.INVOKEVIRTUAL;
            case Opcodes.H_INVOKEINTERFACE -> Opcodes.INVOKEINTERFACE;
            case Opcodes.H_INVOKESPECIAL -> Opcodes.INVOKESPECIAL;
            default -> throw Unsupported.INSTANCE;
        };
        Object[] captured = Arrays.copyOf(callback.captures(), callback.captures().length + 1);
        captured[captured.length - 1] = element;
        boolean isStatic = opcode == Opcodes.INVOKESTATIC;
        Object receiver = isStatic ? null : captured[0];
        Object[] arguments = isStatic ? captured : Arrays.copyOfRange(captured, 1, captured.length);
        if (Type.getArgumentTypes(target.getDesc()).length != arguments.length) throw Unsupported.INSTANCE;
        var invocation = new MethodInsnNode(opcode, target.getOwner(), target.getName(), target.getDesc(), target.isInterface());
        Object result = sandbox.invoke(owner, invocation, receiver, arguments);
        if (!(result instanceof Call(var targetOwner, var targetMethod, var targetArguments))) return result;
        sandbox.enter(targetOwner, targetMethod, targetArguments);
        while (work.spend()) {
            Frame frame = sandbox.frames.getLast();
            var instruction = frame.next;
            if (instruction == null) break;
            frame.next = instruction.getNext();
            try {
                if (sandbox.transfer(frame, instruction) instanceof Returned(var value)) {
                    sandbox.frames.removeLast();
                    if (sandbox.frames.isEmpty()) return value;
                    if (Type.getReturnType(frame.method.desc).getSort() != Type.VOID) sandbox.frames.getLast().stack.add(value);
                }
            } catch (OpaqueBranch branch) {
                throw Unsupported.INSTANCE;
            }
        }
        throw Unsupported.INSTANCE;
    }

    private static Call helperCall(Class<?> caller, MethodInsnNode call, @Nullable Object receiver, Object[] args)
            throws ReflectiveOperationException {
        Class<?> declaredType = resolveType(caller, call.owner);
        boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
        if (call.name.equals("<init>")) throw Unsupported.INSTANCE;
        if (!isStatic && !declaredType.isInstance(receiver)) throw Unsupported.INSTANCE;
        Class<?> declaring = implementation(declaredType, call.name, call.desc);
        if (!isStatic && call.getOpcode() != Opcodes.INVOKESPECIAL) {
            for (var candidate : declaring.getDeclaredMethods()) {
                if (!candidate.getName().equals(call.name) || !Type.getMethodDescriptor(candidate).equals(call.desc)) continue;
                int access = candidate.getModifiers();
                if (Modifier.isPublic(access) || Modifier.isProtected(access)) {
                    declaring = implementation(Objects.requireNonNull(receiver).getClass(), call.name, call.desc);
                } else if (!Modifier.isPrivate(access) && receiver.getClass() != declaring) {
                    throw Unsupported.INSTANCE;
                }
                break;
            }
        } else if (call.getOpcode() == Opcodes.INVOKESPECIAL && declaring.isInterface()) {
            throw Unsupported.INSTANCE;
        }
        var target = method(declaring, call.name, call.desc, isStatic);
        if (isStatic) return new Call(declaring, target, args);
        var parameters = new Object[args.length + 1];
        parameters[0] = receiver;
        System.arraycopy(args, 0, parameters, 1, args.length);
        return new Call(declaring, target, parameters);
    }

    private Object addAll(DropList target, Object source) {
        if (target.observed) throw Unsupported.INSTANCE;
        if (source instanceof DropList list) {
            if (list.removedItem != null || target.removedItem != null || list.keepsInput && target.keepsInput)
                throw Unsupported.INSTANCE;
            Object changed = !list.items.isEmpty() ? true : list.unknownItems || list.keepsInput || !list.draws.isEmpty()
                    ? UnknownValue.SCALAR : false;
            target.keepsInput |= list.keepsInput;
            target.unknownItems |= list.unknownItems;
            target.draws.addAll(list.draws);
            target.items.addAll(list.items);
            return changed;
        }
        if (source instanceof Collection<?> values && !escapedInputs.contains(values) && knownCollection(values)) {
            var contents = inspectCollection(values);
            if (contents.stream().anyMatch(value -> !(value instanceof ItemStack))) throw Unsupported.INSTANCE;
            target.items.addAll(contents);
            return !contents.isEmpty();
        }
        if (protectedValue(source)) throw Unsupported.INSTANCE;
        target.unknownItems = true;
        return UnknownValue.SCALAR;
    }

    private @Nullable ItemStack snapshot(Object element) {
        return switch (element) {
            case StackObject item -> item.state == null ? null : item.state.snapshot();
            case ItemStack stack -> inputs.stack(stack);
            default -> null;
        };
    }

    private @Nullable Object stackCall(String signature, Object receiver, Object[] args)
            throws ReflectiveOperationException {
        if (signature.startsWith("<init>") && receiver instanceof StackObject item) {
            item.state = stackConstructor(signature, args);
            return null;
        }
        if (receiver instanceof StackObject item) {
            StackState state = item.state;
            if (state == null) throw Unsupported.INSTANCE;
            switch (signature) {
                case "setCount(I)V", "grow(I)V", "shrink(I)V" -> {
                    int amount = integer(args[0]);
                    int count = switch (signature) {
                        case "grow(I)V" -> state.visibleCount() + amount;
                        case "shrink(I)V" -> state.visibleCount() - amount;
                        default -> amount;
                    };
                    item.state = new StackState(state.prototype(), count);
                    return null;
                }
                case "copy()Lnet/minecraft/world/item/ItemStack;" -> {
                    return state.empty() ? ItemStack.EMPTY : new StackObject(new Object(), state);
                }
                case "copyWithCount(I)Lnet/minecraft/world/item/ItemStack;" -> {
                    return state.empty() ? ItemStack.EMPTY
                            : new StackObject(new Object(), new StackState(state.prototype(), integer(args[0])));
                }
                case "getCount()I" -> { return state.visibleCount(); }
                case "isEmpty()Z" -> { return state.empty(); }
                case "is(Lnet/minecraft/world/item/Item;)Z" -> {
                    return (state.empty() ? Items.AIR : state.prototype().value().getItem()) == args[0];
                }
                default -> throw Unsupported.INSTANCE;
            }
        }
        var stack = inputs.stack((ItemStack) receiver);
        return switch (signature) {
            case "copy()Lnet/minecraft/world/item/ItemStack;" -> stack.isEmpty() ? ItemStack.EMPTY
                    : new StackObject(new Object(), new StackState(new StackValue(stack.copyWithCount(1)), stack.getCount()));
            case "copyWithCount(I)Lnet/minecraft/world/item/ItemStack;" -> stack.isEmpty() ? ItemStack.EMPTY
                    : new StackObject(new Object(), new StackState(new StackValue(stack.copyWithCount(1)), integer(args[0])));
            case "getCount()I" -> stack.getCount();
            case "isEmpty()Z" -> stack.isEmpty();
            case "is(Lnet/minecraft/world/item/Item;)Z" -> stack.getItem() == args[0];
            default -> throw Unsupported.INSTANCE;
        };
    }

    private static StackState stackConstructor(String signature, Object[] args) throws ReflectiveOperationException {
        if (signature.equals("<init>(" + Type.getDescriptor(ItemLike.class) + ")V")
                || signature.equals("<init>(" + Type.getDescriptor(ItemLike.class) + "I)V")) {
            if (!(args[0] instanceof Item value) || value.getClass().getMethod("asItem").getDeclaringClass() != Item.class)
                throw Unsupported.INSTANCE;
            return new StackState(new StackValue(new ItemStack(value)), args.length == 1 ? 1 : integer(args[1]));
        }
        if (signature.equals("<init>(Lnet/minecraft/core/Holder;ILnet/minecraft/core/component/DataComponentPatch;)V")
                && args[0] instanceof Holder<?> holder && args[2] instanceof DataComponentPatch patch) {
            return new StackState(new StackValue(stack(holder, patch)), integer(args[1]));
        }
        throw Unsupported.INSTANCE;
    }

    @SuppressWarnings("unchecked")
    private static ItemStack stack(Holder<?> holder, DataComponentPatch patch) {
        if ((holder.getClass() != Holder.Reference.class && holder.getClass() != Holder.Direct.class)
                || !(holder.value() instanceof Item)) throw Unsupported.INSTANCE;
        return new ItemStack((Holder<Item>) holder, 1, patch);
    }

    private static boolean knownCollection(Collection<?> values) {
        Class<?> type = values.getClass();
        return type == ArrayList.class || type == List.of().getClass() || type == List.of(1).getClass()
                || type == HashSet.class || type == LinkedHashSet.class || type == Set.of().getClass()
                || type == Set.of(1).getClass() || type == ObjectArrayList.class
                || values instanceof ImmutableList<?> && type.getModule() == ImmutableList.class.getModule()
                || values instanceof ImmutableSet<?> && type.getModule() == ImmutableSet.class.getModule();
    }

    private List<?> inspectCollection(Collection<?> values) {
        return inputs.collection(values, MAX_INSTRUCTIONS).orElseThrow(() -> Unsupported.INSTANCE);
    }

    private Object conditionCall(MethodInsnNode call, Object receiver, Object[] args)
            throws ReflectiveOperationException {
        String signature = call.name + call.desc;
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getRandom()" + Type.getDescriptor(RandomSource.class))) return Symbol.RANDOM;
        if (call.owner.equals(RANDOM) && receiver == Symbol.RANDOM) {
            if (signature.equals("nextFloat()F")) return new RandomDraw(randomDraws++, FLOAT_RANDOM_STEPS);
            if (signature.equals("nextDouble()D")) return new RandomDraw(randomDraws++, DOUBLE_RANDOM_STEPS);
        }
        if (receiver instanceof Boolean && signature.equals("booleanValue()Z") && call.owner.equals("java/lang/Boolean")) {
            return receiver;
        }
        if (receiver instanceof Double && signature.equals("doubleValue()D") && call.owner.equals("java/lang/Double")) {
            return receiver;
        }
        if (receiver instanceof Float && signature.equals("floatValue()F") && call.owner.equals("java/lang/Float")) {
            return receiver;
        }
        if (receiver instanceof Integer && signature.equals("intValue()I") && call.owner.equals("java/lang/Integer")) {
            return receiver;
        }
        if (receiver == null || receiver instanceof Symbol || args.length != 0
                || Type.getReturnType(call.desc).getSort() != Type.OBJECT
                || (call.getOpcode() != Opcodes.INVOKEVIRTUAL && call.getOpcode() != Opcodes.INVOKEINTERFACE)) {
            throw Unsupported.INSTANCE;
        }
        Class<?> target = receiver.getClass().getMethod(call.name).getDeclaringClass();
        FieldInsnNode field = simpleGetterField(method(target, call.name, call.desc, false));
        Object value = readField(field, receiver);
        if (value instanceof Boolean || value instanceof Double || value instanceof Float || value instanceof Integer) {
            return value;
        }
        throw Unsupported.INSTANCE;
    }

    private static FieldInsnNode simpleGetterField(MethodNode getter) {
        List<AbstractInsnNode> instructions = new ArrayList<>(4);
        for (AbstractInsnNode node = getter.instructions.getFirst(); node != null; node = node.getNext()) {
            if (node.getOpcode() >= 0) {
                instructions.add(node);
                if (instructions.size() > 3) throw Unsupported.INSTANCE;
            }
        }
        if (instructions.size() != 3 || !(instructions.get(0) instanceof VarInsnNode load)
                || load.getOpcode() != Opcodes.ALOAD || load.var != 0
                || !(instructions.get(1) instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETFIELD
                || instructions.get(2).getOpcode() != Opcodes.ARETURN) throw Unsupported.INSTANCE;
        return field;
    }

    private @Nullable TableReference table(Object value) {
        if (!(value instanceof ResourceKey<?> key) || !key.isFor(Registries.LOOT_TABLE)) throw Unsupported.INSTANCE;
        var table = Objects.requireNonNull(server).reloadableRegistries().lookup().lookupOrThrow(Registries.LOOT_TABLE)
                .get(ResourceKey.create(Registries.LOOT_TABLE, key.location()));
        return table.isPresent() ? new TableReference(key.location()) : null;
    }

    private Call accept(Class<?> owner, Callback callback, Object argument) {
        Handle target = callback.target();
        if (target.getTag() != Opcodes.H_INVOKESTATIC || !target.getOwner().equals(Type.getInternalName(owner))) {
            throw Unsupported.INSTANCE;
        }
        MethodNode method = method(owner, target.getName(), target.getDesc(), true);
        var captures = callback.captures();
        if (Type.getArgumentTypes(target.getDesc()).length != captures.length + 1 || !target.getDesc().endsWith(")V")) {
            throw Unsupported.INSTANCE;
        }
        var values = new Object[captures.length + 1];
        System.arraycopy(captures, 0, values, 0, captures.length);
        values[captures.length] = argument;
        return new Call(owner, method, values);
    }

    private static DropList destination(Class<?> owner, Callback callback) throws ClassNotFoundException {
        var target = callback.target();
        if ((target.getTag() == Opcodes.H_INVOKEVIRTUAL || target.getTag() == Opcodes.H_INVOKEINTERFACE)
                && target.getName().equals("add")
                && target.getDesc().equals("(Ljava/lang/Object;)Z") && callback.captures().length == 1
                && callback.captures()[0] instanceof DropList drops
                && resolveType(owner, target.getOwner()).isAssignableFrom(resolveType(owner, drops.type))) return drops;
        throw Unsupported.INSTANCE;
    }

    private boolean isEmpty(DropList drops) {
        if (drops.removedItem != null || drops.unknownItems) throw Unsupported.INSTANCE;
        if (!drops.items.isEmpty()) return false;
        if (drops.keepsInput) {
            if (!drops.draws.isEmpty()) throw Unsupported.INSTANCE;
            return !observesInput(new InputTest(null, true));
        }
        if (drops.draws.isEmpty()) return true;
        if (drops.draws.size() != 1 || executedDraws.size() != 1) throw Unsupported.INSTANCE;
        if (decisions.rawEmpty() == null) throw ObserveRaw.INSTANCE;
        return decisions.rawEmpty();
    }

    private InputTest stackPredicate(Class<?> owner, Callback callback) throws ReflectiveOperationException {
        var target = callback.target();
        var captures = callback.captures();
        boolean staticTarget = target.getTag() == Opcodes.H_INVOKESTATIC;
        boolean instanceTarget = (target.getTag() == Opcodes.H_INVOKEVIRTUAL
                || target.getTag() == Opcodes.H_INVOKEINTERFACE
                || target.getTag() == Opcodes.H_INVOKESPECIAL)
                && captures.length > 0 && owner.isInstance(captures[0]);
        if ((!staticTarget && !instanceTarget) || !target.getOwner().equals(Type.getInternalName(owner))
                || Type.getArgumentTypes(target.getDesc()).length != captures.length + (staticTarget ? 1 : 0)
                || !target.getDesc().endsWith(")Z")) {
            throw Unsupported.INSTANCE;
        }
        var values = new Object[captures.length + 1];
        System.arraycopy(captures, 0, values, 0, captures.length);
        values[captures.length] = Symbol.INPUT_STACK;
        var predicate = new LootModifierCompiler(server, false, inputs);
        predicate.enter(owner, method(owner, target.getName(), target.getDesc(), staticTarget), values);
        Frame frame = predicate.frames.getLast();
        int remaining = MAX_INSTRUCTIONS;
        for (var instruction = frame.next; instruction != null && remaining-- > 0; instruction = instruction.getNext()) {
            if (instruction instanceof JumpInsnNode || instruction instanceof InvokeDynamicInsnNode) throw Unsupported.INSTANCE;
            if (instruction instanceof MethodInsnNode call && !(call.owner.equals(ITEM_STACK)
                    && call.name.equals("is") && call.desc.equals("(" + Type.getDescriptor(Item.class) + ")Z"))) {
                throw Unsupported.INSTANCE;
            }
            Object result = predicate.transfer(frame, instruction);
            if (result instanceof Returned(var value) && value instanceof InputTest test) return test;
        }
        throw Unsupported.INSTANCE;
    }

    private boolean observesInput(InputTest test) {
        for (InputTest assigned : decisions.inputs()) {
            if (assigned.item() == test.item()) return assigned.present();
            if (!assigned.present() && assigned.item() == null) return false;
            if (assigned.present() && test.item() == null) return true;
        }
        throw new ObserveInput(test.item());
    }

    private static Class<?> resolveType(Class<?> owner, String type) throws ClassNotFoundException {
        return Class.forName(type.replace('/', '.'), false, owner.getClassLoader());
    }

    private boolean observesParameter(LootContextParam<?> parameter, @Nullable Class<?> type) {
        Boolean known = knownParameter(parameter, type);
        if (known != null) return known;
        throw new ObserveParameter(parameter, type);
    }

    private @Nullable Boolean knownParameter(LootContextParam<?> parameter, @Nullable Class<?> type) {
        for (var test : decisions.parameters()) {
            if (test.parameter() != parameter) continue;
            if (test.type() == type) return test.matches();
            if (test.type() == null && !test.matches()) return false;
            if (test.type() != null && type == null && test.matches()) return true;
            if (test.type() != null && type != null) {
                if (test.matches() && type.isAssignableFrom(test.type())) return true;
                if (!test.matches() && test.type().isAssignableFrom(type)) return false;
            }
        }
        return null;
    }

    private boolean observesTableId(String literal) {
        var id = ResourceLocation.tryParse(literal);
        return id != null && id.toString().equals(literal) && observesTable(new TableIds(Set.of(id)));
    }

    private boolean observesTable(TableTarget target) {
        if (target instanceof TableIds(var ids) && ids.isEmpty()) return false;
        if (target instanceof TablePrefix(var prefix) && prefix.isEmpty()) return true;
        for (var test : decisions.tables()) {
            if (test.matches() && contains(target, test.target())) return true;
            if (test.matches() && disjoint(target, test.target())) return false;
            if (!test.matches() && contains(test.target(), target)) return false;
        }
        if (target instanceof TableIds(var ids) && ids.stream().noneMatch(id ->
                decisions.tables().stream().allMatch(test -> test.passes(id)))) return false;
        throw new ObserveTable(target);
    }

    private static boolean contains(TableTarget outer, TableTarget inner) {
        return switch (inner) {
            case TableIds(var ids) -> ids.stream().allMatch(outer::includes);
            case TablePrefix(var prefix) -> outer instanceof TablePrefix(var parent) && prefix.startsWith(parent);
        };
    }

    private static boolean disjoint(TableTarget first, TableTarget second) {
        if (first instanceof TableIds(var ids)) return ids.stream().noneMatch(second::includes);
        if (second instanceof TableIds(var ids)) return ids.stream().noneMatch(first::includes);
        return !contains(first, second) && !contains(second, first);
    }

    private record Decisions(List<InputTest> inputs, List<ParameterTest> parameters,
                             List<TableTest> tables, Map<RandomDraw, RandomRange> random,
                             Map<ConditionIdentity, Boolean> locations, @Nullable Boolean rawEmpty) {
        static final Decisions EMPTY = new Decisions(List.of(), List.of(), List.of(), Map.of(), Map.of(), null);

        Decisions with(InputTest test) {
            var next = new ArrayList<>(inputs);
            next.add(test);
            return new Decisions(next, parameters, tables, random, locations, rawEmpty);
        }

        Decisions with(ParameterTest test) {
            var next = new ArrayList<>(parameters);
            next.add(test);
            return new Decisions(inputs, next, tables, random, locations, rawEmpty);
        }

        Decisions with(TableTest test) {
            var next = new ArrayList<>(tables);
            next.add(test);
            return new Decisions(inputs, parameters, next, random, locations, rawEmpty);
        }

        Decisions with(RandomDraw draw, RandomRange range) {
            var next = new LinkedHashMap<>(random);
            next.put(draw, range);
            return new Decisions(inputs, parameters, tables, next, locations, rawEmpty);
        }

        Decisions with(ConditionIdentity identity, boolean matches) {
            var next = new LinkedHashMap<>(locations);
            next.put(identity, matches);
            return new Decisions(inputs, parameters, tables, random, next, rawEmpty);
        }

        Decisions raw(@Nullable Boolean empty) {
            return new Decisions(inputs, parameters, tables, random, locations, empty);
        }

        double chance() {
            double chance = 1;
            for (var entry : random.entrySet()) {
                var range = entry.getValue();
                chance *= (range.end() - range.start()) / (double) entry.getKey().steps();
            }
            return chance;
        }
    }

    private record StructureLookup(LocationCheck condition) {}
    private record RandomDraw(int index, long steps) {}
    private record RandomRange(long start, long end) {}
    private record ScaledDraw(RandomDraw draw, double scale, List<Double> weights) {
        long firstRank(double threshold, boolean includeEqual) {
            long first = 0;
            long end = draw.steps();
            while (first < end) {
                long rank = first + (end - first) / 2;
                double sample = rank / (double) draw.steps() * scale;
                for (double weight : weights) sample -= weight;
                if (sample < threshold || includeEqual && sample == threshold) first = rank + 1;
                else end = rank;
            }
            return first;
        }
    }
    private record RandomComparison(RandomDraw draw, long below, long atMost, boolean reversed) {}
    private record ParameterKey(LootContextParam<?> id, Class<?> type) {}
    private record ParameterValue(ParameterKey key) {
        LootContextParam<?> id() {
            return key.id();
        }
    }
    private record TableReference(ResourceLocation id) {}
    private record Callback(Handle target, Object[] captures) {}
    private record CallbackKey(Handle target, List<Object> captures) {}
    private record DropStream(DropList list) {}
    private record ValueStream(@Nullable Collection<?> source, List<?> values) {}
    private record DoubleValues(double[] values) {}
    private record DefaultStack(Item item) {}
    private record StreamKey(ListKey list) {}
    private record Call(Class<?> owner, MethodNode method, Object[] arguments) {}
    private record Returned(@Nullable Object value) {}
    private record HeapValue(Object identity, Object content) {}
    private record IdentityValue(Object value) {
        @Override
        public boolean equals(Object other) {
            return other instanceof IdentityValue(var reference) && reference == value;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(value);
        }
    }
    private record ListKey(Object identity, boolean keepsInput, List<Object> items, List<Integer> draws,
                           @Nullable Item removedItem, boolean unknownItems, boolean observed) {}
    private record FrameKey(@Nullable AbstractInsnNode instruction, List<Object> locals, List<Object> stack) {}
    private record StateKey(List<FrameKey> frames, Decisions decisions, int randomDraws, List<Draw> draws, Set<IdentityValue> escaped,
                            List<LootItemCondition> conditions, boolean opaqueTrigger, boolean opaqueRandom) {}
    private record Region(Decisions decisions, List<LootItemCondition> gates) {}
    private record RegionPath(Region region, @Nullable Path path, boolean incomplete) {}

    private enum Symbol { CONTEXT, SERVER_LEVEL, STRUCTURE_MANAGER, REGISTRY_ACCESS, STRUCTURE_REGISTRY, ORIGIN_BLOCK_POS,
        QUERIED_TABLE, QUERIED_PATH, QUERIED_ID, RESOLVER, LOOKUP, RANDOM, INPUT_STACK, REMOVED_ITEMS }
    private enum UnknownValue { REFERENCE, FRESH, SCALAR, WIDE }

    private static final class Work {
        private int remaining = MAX_WORK;

        boolean spend() {
            return remaining-- > 0;
        }
    }

    private static final class Analysis {
        private final List<RegionPath> finished = new ArrayList<>();
        private @Nullable String diagnostic;
        private double conditionChance;

        void incomplete(LootModifierCompiler compiler, String cause) {
            if (diagnostic == null) diagnostic = cause;
            if (!compiler.conditionMode) finished.add(new RegionPath(compiler.region(), compiler.residual(), true));
        }

        void complete(LootModifierCompiler compiler, @Nullable Object value) {
            if (compiler.conditionMode) {
                if (compiler.opaqueTrigger) incomplete(compiler, "opaque condition");
                else if (truth(value)) conditionChance += compiler.decisions.chance();
                return;
            }
            finished.add(new RegionPath(compiler.region(), compiler.result(value), false));
        }

        List<Path> paths(LootModifierOutputUsage.Effect residual) {
            var raw = new LinkedHashMap<Region, List<RegionPath>>();
            List<Path> result = new ArrayList<>();
            Set<RegionEffect> seen = new HashSet<>();
            for (var terminal : finished) {
                var region = terminal.region();
                if (region.decisions().rawEmpty() != null) {
                    var key = new Region(region.decisions().raw(null), region.gates());
                    raw.computeIfAbsent(key, ignored -> new ArrayList<>()).add(terminal);
                } else {
                    var path = terminal.path();
                    if (path == null) continue;
                    if (terminal.incomplete()) {
                        if (residual == LootModifierOutputUsage.Effect.UNCHANGED) continue;
                        if (residual == LootModifierOutputUsage.Effect.APPENDS) {
                            path = new Path(path.tests(), path.conditions(), Operation.UNKNOWN_APPEND, path.chance(),
                                    path.items(), path.removedItem(), path.parameters(), path.tables(), path.trigger(),
                                    path.notes(), path.draws(), path.possibleItems());
                        }
                    }
                    if (seen.add(new RegionEffect(region, path.operation(), path.chance(), path.trigger(),
                            path.items().stream().map(StackValue::new).toList(), path.draws(), path.removedItem(),
                            path.possibleItems()))) result.add(path);
                }
            }
            for (var entry : raw.entrySet()) {
                var region = entry.getKey();
                var terminals = entry.getValue();
                if (terminals.size() == 2) {
                    var empty = Boolean.TRUE.equals(terminals.getFirst().region().decisions().rawEmpty())
                            ? terminals.getFirst() : terminals.getLast();
                    var drawn = empty == terminals.getFirst() ? terminals.getLast() : terminals.getFirst();
                    var path = drawn.path();
                    if (Boolean.TRUE.equals(empty.region().decisions().rawEmpty())
                            && Boolean.FALSE.equals(drawn.region().decisions().rawEmpty())
                            && !empty.incomplete() && empty.path() == null && path != null && path.operation() == Operation.REPLACE
                            && path.draws().size() == 1 && path.items().isEmpty() && path.trigger() == Trigger.INDEPENDENT) {
                        result.add(new Path(path.tests(), path.conditions(), Operation.REPLACE_NONEMPTY_RAW_TABLE, path.chance(),
                                List.of(), null, path.parameters(), path.tables(), path.trigger(), path.notes(), path.draws()));
                        continue;
                    }
                }
                var decisions = region.decisions();
                result.add(new Path(decisions.inputs(), region.gates(), Operation.UNKNOWN, decisions.chance(),
                        List.of(), null, null, decisions.parameters(), decisions.tables(), Trigger.WORLD_FACT, PathNotes.DEFAULT));
            }
            return List.copyOf(result);
        }
    }

    private Region region() {
        return new Region(decisions, List.copyOf(repeatedConditions));
    }

    private record RegionEffect(Region region, Operation operation, double chance, Trigger trigger, List<StackValue> items,
                                List<Draw> draws, @Nullable Item removed, List<ResourceLocation> possibleItems) {}

    private record StackValue(ItemStack value) {
        @Override
        public boolean equals(Object other) {
            return other instanceof StackValue(var stack) && ItemStack.matches(value, stack);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(value);
        }
    }

    private static final class Frame {
        private final Class<?> owner;
        private final MethodNode method;
        private final Object[] locals;
        private final ArrayList<Object> stack;
        private @Nullable AbstractInsnNode next;

        Frame(Class<?> owner, MethodNode method, Object[] arguments) {
            this(owner, method, new Object[method.maxLocals], new ArrayList<>(method.maxStack), method.instructions.getFirst());
            int slot = 0;
            int argument = 0;
            if ((method.access & Opcodes.ACC_STATIC) == 0) locals[slot++] = arguments[argument++];
            for (Type parameter : Type.getArgumentTypes(method.desc)) {
                locals[slot] = arguments[argument++];
                slot += parameter.getSize();
            }
        }

        private Frame(Class<?> owner, MethodNode method, Object[] locals, ArrayList<Object> stack, @Nullable AbstractInsnNode next) {
            this.owner = owner;
            this.method = method;
            this.locals = locals;
            this.stack = stack;
            this.next = next;
        }

        Frame copy(IdentityHashMap<Object, Object> copies) {
            ArrayList<Object> copied = new ArrayList<>(stack.size());
            for (var value : stack) copied.add(copyValue(value, copies));
            return new Frame(owner, method, Arrays.stream(locals).map(value -> copyValue(value, copies)).toArray(), copied, next);
        }
    }

    private abstract static class Observe extends RuntimeException {
        Observe() {
            super(null, null, false, false);
        }

        abstract List<Decisions> choices(Decisions decisions);
    }

    private static final class ObserveLocation extends Observe {
        private final ConditionIdentity location;

        ObserveLocation(ConditionIdentity location) {
            this.location = location;
        }

        @Override
        List<Decisions> choices(Decisions decisions) {
            return List.of(decisions.with(location, true), decisions.with(location, false));
        }
    }

    private static final class ObserveTable extends Observe {
        private final TableTarget table;

        ObserveTable(TableTarget table) {
            this.table = table;
        }

        @Override
        List<Decisions> choices(Decisions decisions) {
            return List.of(decisions.with(new TableTest(table, true)), decisions.with(new TableTest(table, false)));
        }
    }

    private static final class ObserveRandom extends Observe {
        private final RandomDraw draw;
        private final List<RandomRange> partitions;

        ObserveRandom(RandomDraw draw, List<RandomRange> partitions) {
            this.draw = draw;
            this.partitions = partitions;
        }

        @Override
        List<Decisions> choices(Decisions decisions) {
            return partitions.stream().map(range -> decisions.with(draw, range)).toList();
        }
    }

    private static final class ObserveParameter extends Observe {
        private final LootContextParam<?> parameter;
        private final @Nullable Class<?> type;

        ObserveParameter(LootContextParam<?> parameter, @Nullable Class<?> type) {
            this.parameter = parameter;
            this.type = type;
        }

        @Override
        List<Decisions> choices(Decisions decisions) {
            return List.of(decisions.with(new ParameterTest(parameter, type, true)),
                    decisions.with(new ParameterTest(parameter, type, false)));
        }
    }

    private static final class ObserveInput extends Observe {
        private final @Nullable Item item;

        ObserveInput(@Nullable Item item) {
            this.item = item;
        }

        @Override
        List<Decisions> choices(Decisions decisions) {
            return List.of(decisions.with(new InputTest(item, true)), decisions.with(new InputTest(item, false)));
        }
    }

    private static final class ObserveRaw extends Observe {
        private static final ObserveRaw INSTANCE = new ObserveRaw();

        @Override
        List<Decisions> choices(Decisions decisions) {
            return List.of(decisions.raw(false), decisions.raw(true));
        }
    }

    private static final class OpaqueBranch extends RuntimeException {
        private final LabelNode target;

        OpaqueBranch(LabelNode target) {
            super(null, null, false, false);
            this.target = target;
        }
    }

    private static final class SeededRandom extends Random {
        private static final long MULTIPLIER = 0x5DEECE66DL;
        private static final long ADDEND = 0xBL;
        private static final long MASK = (1L << 48) - 1;
        private final Object identity;
        private long seed;
        private boolean unknown;

        SeededRandom() {
            super(0);
            identity = new Object();
        }

        SeededRandom(SeededRandom source) {
            super(0);
            identity = source.identity;
            seed = source.seed;
            unknown = source.unknown;
        }

        @Override
        public synchronized void setSeed(long seed) {
            this.seed = (seed ^ MULTIPLIER) & MASK;
        }

        @Override
        protected int next(int bits) {
            seed = (seed * MULTIPLIER + ADDEND) & MASK;
            return (int) (seed >>> (48 - bits));
        }
    }

    private static final class ItemIterator {
        private final Object identity;
        private final @Nullable Collection<?> liveSource;
        private final List<?> values;
        private int index;

        ItemIterator(Object identity, @Nullable Collection<?> liveSource, List<?> values, int index) {
            this.identity = identity;
            this.liveSource = liveSource;
            this.values = values;
            this.index = index;
        }
    }

    private record StackState(StackValue prototype, int count) {
        boolean empty() {
            return count <= 0 || prototype.value().isEmpty();
        }

        int visibleCount() {
            return empty() ? 0 : count;
        }

        ItemStack snapshot() {
            return prototype.value().copyWithCount(count);
        }
    }

    private static final class StackObject {
        private final Object identity;
        private @Nullable StackState state;

        StackObject() {
            this(new Object(), null);
        }

        StackObject(Object identity, @Nullable StackState state) {
            this.identity = identity;
            this.state = state;
        }
    }

    private static final class DropList {
        private final Object identity;
        private final String type;
        private boolean keepsInput;
        private final List<Object> items = new ArrayList<>();
        private final List<Integer> draws = new ArrayList<>();
        private @Nullable Item removedItem;
        private boolean unknownItems;
        private boolean observed;

        private DropList(String type, boolean keepsInput) {
            this(new Object(), type, keepsInput);
        }

        private DropList(Object identity, String type, boolean keepsInput) {
            this.identity = identity;
            this.type = type;
            this.keepsInput = keepsInput;
        }

        private DropList copy(IdentityHashMap<Object, Object> copies) {
            var copy = new DropList(identity, type, keepsInput);
            for (Object item : items) copy.items.add(copyValue(item, copies));
            copy.draws.addAll(draws);
            copy.removedItem = removedItem;
            copy.unknownItems = unknownItems;
            copy.observed = observed;
            return copy;
        }

        private ListKey key() {
            return new ListKey(identity, keepsInput, items.stream().map(LootModifierCompiler::valueKey).toList(),
                    List.copyOf(draws), removedItem, unknownItems, observed);
        }

        private boolean unchanged() {
            return keepsInput && items.isEmpty() && draws.isEmpty() && removedItem == null && !unknownItems;
        }

        private void clear() {
            if (observed) throw Unsupported.INSTANCE;
            keepsInput = false;
            items.clear();
            draws.clear();
            removedItem = null;
            unknownItems = false;
        }
    }

    private static final class Unsupported extends RuntimeException {
        private static final Unsupported INSTANCE = new Unsupported();

        private Unsupported() {
            super(null, null, false, false);
        }
    }
}
