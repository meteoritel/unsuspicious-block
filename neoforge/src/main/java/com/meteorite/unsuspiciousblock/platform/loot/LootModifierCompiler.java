package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.common.collect.ImmutableList;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.mojang.serialization.JsonOps;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.InputTest;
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
import net.minecraft.core.HolderGetter;
import net.minecraft.core.component.DataComponentPatch;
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
import java.util.Iterator;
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
import java.util.stream.Stream;

/**
 * 将实际入口中的列表行为和抽取调用编译为已有的有序规则。
 */
final class LootModifierCompiler {
    private static final Set<String> REPORTED_FALLBACKS = ConcurrentHashMap.newKeySet();
    private static final int MAX_INSTRUCTIONS = 512;
    private static final int MAX_CALL_DEPTH = 8;
    private static final int MAX_PATHS = 32;
    private static final int MAX_SCOPE_ATTEMPTS = 8;
    private static final String LIST = Type.getInternalName(ObjectArrayList.class);
    private static final String CONTEXT = Type.getInternalName(LootContext.class);
    private static final String RANDOM = Type.getInternalName(RandomSource.class);
    private static final String JAVA_RANDOM = Type.getInternalName(Random.class);
    private static final long FLOAT_RANDOM_STEPS = 1L << 24;
    private static final long DOUBLE_RANDOM_STEPS = 1L << 53;
    private static final String TABLE = Type.getInternalName(LootTable.class);
    private static final String ITEM_STACK = Type.getInternalName(ItemStack.class);
    private static final String ITEM = Type.getInternalName(Item.class);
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

    private final @Nullable MinecraftServer server;
    private final Decisions decisions;
    private final List<LootItemCondition> repeatedConditions = new ArrayList<>();
    private final boolean independentAppend;
    private int remaining = MAX_INSTRUCTIONS;
    private int randomDraws;
    private @Nullable ResourceLocation testedDraw;
    private @Nullable ResourceLocation executedDraw;
    private @Nullable DropList input;
    private @Nullable GuardedAppend guardedAppend;
    private @Nullable Float itemChance;
    private int independentItems;
    private @Nullable Object pendingFloat;
    private boolean conditionMode;
    private String instructionLocation = "";
    private @Nullable ScopeChoices scopeChoices;

    private LootModifierCompiler(@Nullable MinecraftServer server) {
        this(server, Decisions.EMPTY, false);
    }

    private LootModifierCompiler(@Nullable MinecraftServer server, Decisions decisions, boolean independentAppend) {
        this.server = server;
        this.decisions = decisions;
        this.independentAppend = independentAppend;
    }

    /**
     * 保留可证明的路径。只有完整入口已证明对列表无影响时返回空值。
     */
    static Optional<LootModifierRule> compile(MinecraftServer server, ResourceLocation id, IGlobalLootModifier modifier) {
        var compiler = new LootModifierCompiler(server);
        List<LootItemCondition> conditions = List.of();
        ClassNode code = null;
        MethodNode entry = null;
        try {
            boolean baseConditions = modifier.getClass().getMethod("apply", ObjectArrayList.class, LootContext.class)
                    .getDeclaringClass() == LootModifier.class;
            if (baseConditions) {
                conditions = List.of(((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions());
            }
            String entryName = baseConditions ? "doApply" : "apply";
            Class<?> owner = implementation(modifier.getClass(), entryName);
            code = LootModifierCode.require(owner);
            entry = method(code, entryName, ENTRY, false);
            List<Path> paths;
            try {
                paths = compiler.paths(owner, entry, modifier);
            } catch (PathLimit limit) {
                compiler = new LootModifierCompiler(server, Decisions.EMPTY, true);
                paths = compiler.paths(owner, entry, modifier);
            }
            if (paths.isEmpty()) return Optional.empty();
            return Optional.of(new LootModifierRule(id, conditions, paths, paths.stream().anyMatch(path -> path.operation().opaque())
                    ? "bytecode: unsupported path" : "bytecode"));
        } catch (ReflectiveOperationException | LinkageError | Unsupported | PathLimit | LootModifierCode.Unavailable exception) {
            String reason = exception instanceof LootModifierCode.Unavailable unavailable
                    ? unavailable.reason().name() : exception.getClass().getSimpleName();
            if (REPORTED_FALLBACKS.add(reason)) {
                Constants.LOG.warn("{}GLM 分析降级 {}：{} {}", Constants.LOG_TAG, id, reason, compiler.instructionLocation);
            }
            var effect = entry == null ? LootModifierWriteEffects.Effect.DESTRUCTIVE
                    : LootModifierWriteEffects.analyze(code, entry);
            return switch (effect) {
                case NONE -> Optional.empty();
                case APPEND, DESTRUCTIVE -> {
                    Operation operation = effect == LootModifierWriteEffects.Effect.APPEND
                            ? Operation.UNKNOWN_APPEND : Operation.UNKNOWN;
                    var unknown = new Path(List.of(), List.of(), operation, 1, List.of(), null, null,
                            List.of(), List.of(), Trigger.INDEPENDENT, PathNotes.DEFAULT);
                    yield Optional.of(new LootModifierRule(id, conditions, List.of(unknown), reason));
                }
            };
        }
    }

    private List<Path> paths(Class<?> owner, MethodNode entry, IGlobalLootModifier modifier) {
        var pending = new ArrayDeque<Decisions>();
        pending.add(Decisions.EMPTY);
        var paths = new ArrayList<Path>();
        int explored = 0;
        var writeEffect = LootModifierWriteEffects.analyze(LootModifierCode.require(owner), entry);
        while (!pending.isEmpty()) {
            if (++explored > 2 * MAX_PATHS - 1) throw new PathLimit();
            var decisions = pending.removeFirst();
            var compiler = new LootModifierCompiler(server, decisions, independentAppend);
            try {
                Path path = compiler.pathOrUnknown(owner, entry, modifier, writeEffect);
                if (path != null) paths.add(path);
            } catch (ObserveInput branch) {
                pending.addFirst(decisions.with(new InputTest(branch.item, false)));
                pending.addFirst(decisions.with(new InputTest(branch.item, true)));
            } catch (ObserveParameter branch) {
                pending.addFirst(decisions.with(new ParameterTest(branch.parameter, branch.type, false)));
                pending.addFirst(decisions.with(new ParameterTest(branch.parameter, branch.type, true)));
            } catch (ObserveRandom branch) {
                for (var range : branch.partitions) pending.addLast(decisions.with(branch.draw, range));
            } catch (ObserveLocation branch) {
                pending.addFirst(decisions.with(branch.identity, false));
                pending.addFirst(decisions.with(branch.identity, true));
            } catch (ObserveTable branch) {
                pending.addFirst(decisions.with(new TableTest(branch.target, false)));
                pending.addFirst(decisions.with(new TableTest(branch.target, true)));
            } finally {
                this.instructionLocation = compiler.instructionLocation;
            }
        }
        return paths;
    }

    private @Nullable Path pathOrUnknown(Class<?> owner, MethodNode entry, IGlobalLootModifier modifier,
                                         LootModifierWriteEffects.Effect writeEffect) {
        try {
            return path(owner, entry, modifier);
        } catch (Unsupported | ReflectiveOperationException | LinkageError | LootModifierCode.Unavailable exception) {
            if (independentAppend) throw Unsupported.INSTANCE;
            if (writeEffect == LootModifierWriteEffects.Effect.NONE || preservesInput(owner, entry, modifier)) return null;
            Operation operation = writeEffect == LootModifierWriteEffects.Effect.APPEND
                    ? Operation.UNKNOWN_APPEND : Operation.UNKNOWN;
            return new Path(decisions.inputs(), repeatedConditions, operation,
                    decisions.chance(), List.of(), null, null, decisions.parameters(), decisions.tables(), Trigger.INDEPENDENT, PathNotes.DEFAULT);
        }
    }

    private boolean preservesInput(Class<?> owner, MethodNode entry, IGlobalLootModifier modifier) {
        var pending = new ArrayDeque<List<Boolean>>();
        pending.add(List.of());
        int attempts = 0;
        while (!pending.isEmpty() && attempts++ < MAX_SCOPE_ATTEMPTS) {
            List<Boolean> choices = pending.removeFirst();
            var compiler = new LootModifierCompiler(server, decisions, false);
            compiler.scopeChoices = new ScopeChoices(choices);
            try {
                if (!compiler.outcome(owner, entry, modifier, false).unchanged()) return false;
            } catch (ObserveScopeChoice ignored) {
                var yes = new ArrayList<>(choices);
                yes.add(true);
                var no = new ArrayList<>(choices);
                no.add(false);
                pending.addFirst(yes);
                pending.addFirst(no);
            } catch (Unsupported | ReflectiveOperationException | LinkageError | LootModifierCode.Unavailable | ObserveLocation exception) {
                return false;
            }
        }
        return pending.isEmpty();
    }

    private @Nullable Path path(Class<?> owner, MethodNode entry, IGlobalLootModifier modifier)
            throws ReflectiveOperationException {
        Outcome outcome = outcome(owner, entry, modifier, false);
        if (testedDraw != null) {
            Outcome empty = outcome(owner, entry, modifier, true);
            if (!empty.unchanged() || outcome.keepsInput() || !outcome.items().isEmpty()
                    || !testedDraw.equals(outcome.draw()) || outcome.removedItem() != null
                    || !sameGates(empty.gates(), outcome.gates())) throw Unsupported.INSTANCE;
            return new Path(decisions.inputs(), outcome.gates(), Operation.REPLACE_NONEMPTY_RAW_TABLE,
                    decisions.chance(), List.of(), outcome.draw(), null, decisions.parameters(), decisions.tables(), Trigger.INDEPENDENT, PathNotes.DEFAULT);
        }
        if (outcome.unchanged()) return null;
        if (outcome.removedItem() != null) {
            if (!outcome.keepsInput() || outcome.draw() != null || !outcome.items().isEmpty() || itemChance != null) {
                throw Unsupported.INSTANCE;
            }
            return new Path(decisions.inputs(), outcome.gates(), Operation.REMOVE_ITEM,
                    decisions.chance(), List.of(), null, outcome.removedItem(), decisions.parameters(), decisions.tables(), Trigger.INDEPENDENT, PathNotes.DEFAULT);
        }
        Operation operation;
        if (itemChance != null) {
            if (!outcome.keepsInput() || outcome.draw() != null || outcome.items().size() != independentItems) {
                throw Unsupported.INSTANCE;
            }
            operation = Operation.APPEND_INDEPENDENT_ITEMS;
            return Path.randomFloat(decisions.inputs(), outcome.gates(), operation, itemChance,
                    outcome.items(), null, decisions.parameters(), decisions.tables());
        } else if (outcome.keepsInput()) {
            operation = outcome.draw() == null ? Operation.APPEND : Operation.APPEND_RAW_TABLE;
        } else operation = Operation.REPLACE;
        return new Path(decisions.inputs(), outcome.gates(), operation, decisions.chance(), outcome.items(), outcome.draw(), null,
                decisions.parameters(), decisions.tables(), Trigger.INDEPENDENT, PathNotes.DEFAULT);
    }

    private static boolean sameGates(List<LootItemCondition> left, List<LootItemCondition> right) {
        if (left.size() != right.size()) return false;
        for (int index = 0; index < left.size(); index++) if (left.get(index) != right.get(index)) return false;
        return true;
    }

    /**
     * 读取始终返回生效配置值或把它与一次随机抽取比较的条件。
     */
    static @Nullable Double configurationChance(LootItemCondition condition) {
        try {
            Class<?> type = condition.getClass();
            Class<?> owner = implementation(type, "test", CONDITION_ENTRY);
            MethodNode entry = method(owner, "test", CONDITION_ENTRY, false);
            var pending = new ArrayDeque<Decisions>();
            pending.add(Decisions.EMPTY);
            double chance = 0;
            int explored = 0;
            while (!pending.isEmpty()) {
                if (++explored > 2 * MAX_PATHS - 1) throw new PathLimit();
                var decisions = pending.removeFirst();
                var compiler = new LootModifierCompiler(null, decisions, false);
                compiler.conditionMode = true;
                try {
                    if (truth(compiler.interpret(owner, entry, new Object[]{condition, Symbol.CONTEXT}, false, 0)))
                        chance += decisions.chance();
                } catch (ObserveRandom branch) {
                    for (var range : branch.partitions) pending.addLast(decisions.with(branch.draw, range));
                }
            }
            return Math.clamp(chance, 0, 1);
        } catch (ReflectiveOperationException | LinkageError | Unsupported | PathLimit | LootModifierCode.Unavailable exception) {
            return null;
        }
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

    private Outcome outcome(Class<?> owner, MethodNode entry, Object modifier, boolean emptyDraw)
            throws ReflectiveOperationException {
        executedDraw = null;
        randomDraws = 0;
        repeatedConditions.clear();
        var list = new DropList(true);
        input = list;
        Object result = interpret(owner, entry, new Object[]{modifier, list, Symbol.CONTEXT}, emptyDraw, 0);
        if (!(result instanceof DropList drops) || (!Objects.equals(drops.draw, executedDraw)
                && !(emptyDraw && Objects.equals(executedDraw, testedDraw)))) throw Unsupported.INSTANCE;
        return new Outcome(drops.keepsInput, List.copyOf(drops.items), drops.draw, drops.removedItem,
                List.copyOf(repeatedConditions));
    }

    private Object interpret(Class<?> owner, MethodNode method, Object[] arguments, boolean emptyDraw, int depth)
            throws ReflectiveOperationException {
        if (depth >= MAX_CALL_DEPTH) throw Unsupported.INSTANCE;
        var locals = new Object[method.maxLocals];
        int slot = 0;
        int argument = 0;
        if ((method.access & Opcodes.ACC_STATIC) == 0) locals[slot++] = arguments[argument++];
        for (Type parameter : Type.getArgumentTypes(method.desc)) {
            locals[slot] = arguments[argument++];
            slot += parameter.getSize();
        }
        ArrayList<Object> stack = new ArrayList<>(method.maxStack);
        for (var instruction = method.instructions.getFirst(); instruction != null; instruction = instruction.getNext()) {
            this.instructionLocation = owner.getName() + "." + method.name + "#" + method.instructions.indexOf(instruction)
                    + " opcode=" + instruction.getOpcode();
            if (--remaining < 0) throw Unsupported.INSTANCE;
            if (guardedAppend != null) verifyAppendInstruction(instruction, stack);
            switch (instruction.getOpcode()) {
                case -1, Opcodes.NOP -> {
                }
                case Opcodes.ACONST_NULL -> stack.add(null);
                case Opcodes.ALOAD, Opcodes.ILOAD, Opcodes.FLOAD, Opcodes.DLOAD, Opcodes.LLOAD ->
                        stack.add(locals[((VarInsnNode) instruction).var]);
                case Opcodes.ASTORE, Opcodes.ISTORE, Opcodes.FSTORE, Opcodes.DSTORE, Opcodes.LSTORE ->
                        locals[((VarInsnNode) instruction).var] = stack.removeLast();
                case Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2 ->
                        stack.add((float) (instruction.getOpcode() - Opcodes.FCONST_0));
                case Opcodes.DCONST_0, Opcodes.DCONST_1 ->
                        stack.add((double) (instruction.getOpcode() - Opcodes.DCONST_0));
                case Opcodes.D2F -> {
                    if (!(stack.removeLast() instanceof Double value)) throw Unsupported.INSTANCE;
                    stack.add(value.floatValue());
                }
                case Opcodes.FADD, Opcodes.FSUB, Opcodes.FMUL, Opcodes.FDIV -> {
                    if (!(stack.removeLast() instanceof Float right) || !(stack.removeLast() instanceof Float left))
                        throw Unsupported.INSTANCE;
                    float value = switch (instruction.getOpcode()) {
                        case Opcodes.FADD -> left + right;
                        case Opcodes.FSUB -> left - right;
                        case Opcodes.FMUL -> left * right;
                        case Opcodes.FDIV -> left / right;
                        default -> throw new IllegalStateException();
                    };
                    stack.add(value);
                }
                case Opcodes.LCONST_0, Opcodes.LCONST_1 ->
                        stack.add((long) (instruction.getOpcode() - Opcodes.LCONST_0));
                case Opcodes.LXOR, Opcodes.LMUL -> {
                    long right = longInteger(stack.removeLast());
                    long left = longInteger(stack.removeLast());
                    stack.add(instruction.getOpcode() == Opcodes.LXOR ? left ^ right : left * right);
                }
                case Opcodes.LDC -> stack.add(((LdcInsnNode) instruction).cst);
                case Opcodes.DUP -> stack.add(stack.getLast());
                case Opcodes.POP -> stack.removeLast();
                case Opcodes.ICONST_M1, Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2,
                     Opcodes.ICONST_3, Opcodes.ICONST_4, Opcodes.ICONST_5 ->
                        stack.add(instruction.getOpcode() - Opcodes.ICONST_0);
                case Opcodes.NEW -> {
                    String type = ((TypeInsnNode) instruction).desc;
                    if (type.equals(LIST)) stack.add(new DropList(false));
                    else if (type.equals(ITEM_STACK)) stack.add(new StackBuilder());
                    else if (type.equals(JAVA_RANDOM)) stack.add(new SeededRandom());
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
                    } else if (!validCast(type, value)) {
                        throw Unsupported.INSTANCE;
                    }
                }
                case Opcodes.INSTANCEOF -> {
                    Object value = stack.removeLast();
                    Class<?> type = resolveType(owner, ((TypeInsnNode) instruction).desc);
                    if (value instanceof ScopeChoices) {
                        stack.add(value);
                        break;
                    }
                    if (!(value instanceof ParameterValue parameter)) throw Unsupported.INSTANCE;
                    stack.add(observesParameter(parameter.id(), type));
                }
                case Opcodes.GETSTATIC -> stack.add(platformConstant(owner, (FieldInsnNode) instruction));
                case Opcodes.GETFIELD -> {
                    Object receiver = stack.removeLast();
                    stack.add(receiver instanceof ScopeChoices ? receiver : field((FieldInsnNode) instruction, receiver, !conditionMode));
                }
                case Opcodes.INVOKEDYNAMIC -> stack.add(lambda((InvokeDynamicInsnNode) instruction, stack));
                case Opcodes.INVOKEINTERFACE, Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC -> {
                    var call = (MethodInsnNode) instruction;
                    Object[] values = arguments(stack, Type.getArgumentTypes(call.desc).length);
                    Object receiver = call.getOpcode() == Opcodes.INVOKESTATIC ? null : stack.removeLast();
                    Object value = scopeChoices == null ? invoke(owner, call, receiver, values, emptyDraw, depth)
                            : invokeForScope(owner, call, receiver, values, depth, scopeChoices);
                    if (Type.getReturnType(call.desc).getSort() != Type.VOID) stack.add(value);
                }
                case Opcodes.DCMPG, Opcodes.DCMPL -> {
                    Object right = stack.removeLast();
                    Object left = stack.removeLast();
                    stack.add(compareForPath(left, right, instruction.getOpcode()));
                }
                case Opcodes.FCMPG, Opcodes.FCMPL -> {
                    Object right = stack.removeLast();
                    Object left = stack.removeLast();
                    if (!independentAppend) {
                        stack.add(compareForPath(left, right, instruction.getOpcode()));
                        break;
                    }
                    if (pendingFloat == null || left != pendingFloat || !(right instanceof Float threshold)
                            || !Float.isFinite(threshold)) throw Unsupported.INSTANCE;
                    stack.add(new FloatComparison(pendingFloat, Math.clamp(threshold, 0, 1)));
                }
                case Opcodes.ARRAYLENGTH -> {
                    if (!(stack.removeLast() instanceof LootItemCondition[] values)) throw Unsupported.INSTANCE;
                    stack.add(values.length);
                }
                case Opcodes.AALOAD -> {
                    int index = integer(stack.removeLast());
                    if (!(stack.removeLast() instanceof LootItemCondition[] values)
                            || index < 0 || index >= values.length) throw Unsupported.INSTANCE;
                    stack.add(values[index]);
                }
                case Opcodes.IINC -> {
                    var increment = (IincInsnNode) instruction;
                    locals[increment.var] = integer(locals[increment.var]) + increment.incr;
                }
                case Opcodes.IF_ICMPGE, Opcodes.IF_ICMPLT -> {
                    int right = integer(stack.removeLast());
                    int left = integer(stack.removeLast());
                    if ((left >= right) == (instruction.getOpcode() == Opcodes.IF_ICMPGE)) {
                        instruction = ((JumpInsnNode) instruction).label;
                    }
                }
                case Opcodes.IFNULL, Opcodes.IFNONNULL -> {
                    Object value = stack.removeLast();
                    boolean present = switch (value) {
                        case ScopeChoices choices -> choices.choose();
                        case ParameterValue parameter -> observesParameter(parameter.id(), null);
                        case null -> false;
                        default -> true;
                    };
                    if (present == (instruction.getOpcode() == Opcodes.IFNONNULL))
                        instruction = ((JumpInsnNode) instruction).label;
                }
                case Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE -> {
                    Object right = stack.removeLast();
                    Object left = stack.removeLast();
                    Object opaque = left instanceof ScopeChoices ? left : right;
                    if (!(opaque instanceof ScopeChoices choices)) throw Unsupported.INSTANCE;
                    if (choices.choose() == (instruction.getOpcode() == Opcodes.IF_ACMPEQ))
                        instruction = ((JumpInsnNode) instruction).label;
                }
                case Opcodes.IFEQ, Opcodes.IFNE -> {
                    Object value = stack.removeLast();
                    boolean jumpOnTrue = instruction.getOpcode() == Opcodes.IFNE;
                    var label = ((JumpInsnNode) instruction).label;
                    if (value instanceof StructureLookup(var location)) {
                        if (observesLocation(location) == jumpOnTrue) instruction = label;
                    } else if (value instanceof LootItemCondition condition) {
                        verifyGuard(jumpOnTrue ? instruction.getNext() : label, locals, depth);
                        repeatedConditions.add(condition);
                        if (jumpOnTrue) instruction = label;
                    } else if (value instanceof RandomComparison comparison) {
                        if (randomBranch(comparison, instruction.getOpcode())) instruction = label;
                    } else if (value instanceof ScopeChoices choices) {
                        if (choices.choose()) instruction = label;
                    } else if (truth(value) == jumpOnTrue) instruction = label;
                }
                case Opcodes.IFGE, Opcodes.IFLT, Opcodes.IFLE, Opcodes.IFGT -> {
                    Object value = stack.removeLast();
                    if (value instanceof ScopeChoices choices) {
                        if (choices.choose()) instruction = ((JumpInsnNode) instruction).label;
                        break;
                    }
                    if (value instanceof RandomComparison comparison) {
                        if (randomBranch(comparison, instruction.getOpcode())) instruction = ((JumpInsnNode) instruction).label;
                        break;
                    }
                    if (value instanceof Integer order) {
                        if (branchMatches(order, instruction.getOpcode())) instruction = ((JumpInsnNode) instruction).label;
                        break;
                    }
                    if (value instanceof FloatComparison(var draw, float threshold)
                            && draw == pendingFloat && instruction.getOpcode() == Opcodes.IFGE) {
                        openAppend(((JumpInsnNode) instruction).label, stack, threshold, depth);
                        break;
                    }
                    throw Unsupported.INSTANCE;
                }
                case Opcodes.GOTO -> instruction = ((JumpInsnNode) instruction).label;
                case Opcodes.ARETURN, Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN, Opcodes.DRETURN -> {
                    if (pendingFloat != null) throw Unsupported.INSTANCE;
                    Object result = stack.removeLast();
                    return result instanceof StackBuilder builder ? builder.stack : result;
                }
                case Opcodes.RETURN -> {
                    return null;
                }
                default -> throw Unsupported.INSTANCE;
            }
        }
        throw Unsupported.INSTANCE;
    }

    private boolean observesLocation(LocationCheck location) {
        if (server == null) throw Unsupported.INSTANCE;
        var identity = ConditionIdentity.ofRaw(location, RegistryOps.create(JsonOps.INSTANCE, server.registryAccess()));
        if (!identity.semantic()) throw Unsupported.INSTANCE;
        Boolean value = decisions.locations().get(identity);
        if (value == null) throw new ObserveLocation(identity);
        LootItemCondition gate = value ? location : new InvertedLootItemCondition(location);
        if (!repeatedConditions.contains(gate)) repeatedConditions.add(gate);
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
            return LoadedLootLocation.structurePieceCondition(registry.getTag(tag).orElseThrow(() -> Unsupported.INSTANCE));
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

    private static boolean validCast(String name, Object value) {
        if (value == null || value instanceof ScopeChoices) return true;
        return switch (name) {
            case "java/lang/Boolean" -> value instanceof Boolean;
            case "java/lang/Double" -> value instanceof Double;
            case "java/lang/Float" -> value instanceof Float;
            case "java/lang/Integer" -> value instanceof Integer;
            default ->
                    name.equals(TABLE) && value instanceof TableReference || name.equals(ITEM) && value instanceof Item
                            || name.equals(ITEM_STACK) && value == Symbol.INPUT_STACK;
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

    private static long longInteger(Object value) {
        if (value instanceof Long number) return number;
        throw Unsupported.INSTANCE;
    }

    private void verifyGuard(AbstractInsnNode failure, Object[] locals, int depth) {
        if (depth != 0 || executedDraw != null || input == null || !input.keepsInput
                || !input.items.isEmpty() || input.removedItem != null) {
            throw Unsupported.INSTANCE;
        }
        while (failure != null && failure.getOpcode() == -1) failure = failure.getNext();
        if (!(failure instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ALOAD
                || locals[load.var] != input || failure.getNext() == null
                || failure.getNext().getOpcode() != Opcodes.ARETURN) throw Unsupported.INSTANCE;
    }

    private void openAppend(LabelNode end, List<Object> stack, float threshold, int depth) {
        if (depth != 0 || input == null || !input.keepsInput || executedDraw != null
                || itemChance != null && itemChance != threshold) throw Unsupported.INSTANCE;
        guardedAppend = new GuardedAppend(end, new ArrayList<>(stack), input.items.size());
        itemChance = threshold;
        pendingFloat = null;
    }

    private void verifyAppendInstruction(AbstractInsnNode instruction, List<Object> stack) {
        var append = Objects.requireNonNull(guardedAppend);
        if (instruction == append.end()) {
            if (input == null || input.items.size() != append.before() + 1 || stack.size() != append.stack().size()) {
                throw Unsupported.INSTANCE;
            }
            for (int index = 0; index < stack.size(); index++) {
                if (stack.get(index) != append.stack().get(index)) throw Unsupported.INSTANCE;
            }
            guardedAppend = null;
            independentItems++;
            return;
        }
        switch (instruction.getOpcode()) {
            case -1, Opcodes.NOP, Opcodes.ALOAD, Opcodes.DUP, Opcodes.POP -> {
            }
            case Opcodes.NEW -> {
                if (!((TypeInsnNode) instruction).desc.equals(ITEM_STACK)) throw Unsupported.INSTANCE;
            }
            case Opcodes.INVOKESPECIAL, Opcodes.INVOKEVIRTUAL -> {
                var call = (MethodInsnNode) instruction;
                if (!(call.owner.equals(ITEM_STACK) && call.name.equals("<init>"))
                        && !(call.owner.equals(LIST) && call.name.equals("add")
                        && stack.size() >= 2 && stack.get(stack.size() - 2) == input)) throw Unsupported.INSTANCE;
            }
            default -> throw Unsupported.INSTANCE;
        }
    }

    private static Object compareNumbers(Object left, Object right, int opcode) {
        int nanOrder = opcode == Opcodes.FCMPG || opcode == Opcodes.DCMPG ? 1 : -1;
        if (left instanceof RandomDraw draw && right instanceof Number threshold)
            return Double.isNaN(threshold.doubleValue()) ? nanOrder : new RandomComparison(draw, threshold.doubleValue(), false);
        if (right instanceof RandomDraw draw && left instanceof Number threshold)
            return Double.isNaN(threshold.doubleValue()) ? nanOrder : new RandomComparison(draw, threshold.doubleValue(), true);
        if (left instanceof Number first && right instanceof Number second) {
            double a = first.doubleValue();
            double b = second.doubleValue();
            if (Double.isNaN(a) || Double.isNaN(b)) return nanOrder;
            if (a == b) return 0;
            return Double.compare(a, b);
        }
        throw Unsupported.INSTANCE;
    }

    private boolean randomBranch(RandomComparison comparison, int opcode) {
        var draw = comparison.draw();
        double scaled = comparison.threshold() * draw.steps();
        long below = (long) Math.clamp(Math.ceil(scaled), 0, draw.steps());
        long atMost = (long) Math.clamp(Math.floor(scaled) + 1, 0, draw.steps());
        if (comparison.threshold() >= 1) atMost = draw.steps();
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

    private static Object field(FieldInsnNode field, Object receiver, boolean requireFinal)
            throws ReflectiveOperationException {
        if (receiver == null) throw Unsupported.INSTANCE;
        // 字段引用可以使用继承者作所有者，沿真实的声明链解析，值来自本代生效实例。
        Class<?> declaring = receiver.getClass();
        while (declaring != null && !Type.getInternalName(declaring).equals(field.owner))
            declaring = declaring.getSuperclass();
        for (; declaring != null; declaring = declaring.getSuperclass()) {
            for (var candidate : declaring.getDeclaredFields()) {
                if (candidate.getName().equals(field.name) && Type.getDescriptor(candidate.getType()).equals(field.desc)
                        && !Modifier.isStatic(candidate.getModifiers()) && (!requireFinal || Modifier.isFinal(candidate.getModifiers()))
                        && candidate.trySetAccessible()) {
                    return candidate.get(receiver);
                }
            }
        }
        throw Unsupported.INSTANCE;
    }

    private Object platformConstant(Class<?> owner, FieldInsnNode field) throws ReflectiveOperationException {
        if (field.owner.equals(REGISTRIES) && field.name.equals("LOOT_TABLE") && field.desc.equals(KEY)) {
            return Registries.LOOT_TABLE;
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
        if (scopeChoices != null) return scopeChoices;
        throw Unsupported.INSTANCE;
    }

    private static Object compareForPath(Object left, Object right, int opcode) {
        if (left instanceof ScopeChoices) return left;
        if (right instanceof ScopeChoices) return right;
        return compareNumbers(left, right, opcode);
    }

    private static Object[] arguments(ArrayList<Object> stack, int count) {
        var result = new Object[count];
        for (int i = count - 1; i >= 0; i--) result[i] = stack.removeLast();
        return result;
    }

    private static Callback lambda(InvokeDynamicInsnNode instruction, ArrayList<Object> stack) {
        boolean consumer = instruction.name.equals("accept") && Type.getReturnType(instruction.desc).equals(Type.getType(Consumer.class));
        boolean predicate = instruction.name.equals("test") && Type.getReturnType(instruction.desc).equals(Type.getType(Predicate.class));
        if (instruction.bsm.getTag() != Opcodes.H_INVOKESTATIC || !instruction.bsm.getOwner().equals(METAFACTORY)
                || !instruction.bsm.getName().equals("metafactory") || !(consumer || predicate)
                || !(instruction.bsmArgs[1] instanceof Handle target)) throw Unsupported.INSTANCE;
        return new Callback(target, arguments(stack, Type.getArgumentTypes(instruction.desc).length));
    }

    private Object invoke(Class<?> owner, MethodInsnNode call, Object receiver, Object[] args, boolean emptyDraw, int depth)
            throws ReflectiveOperationException {
        String signature = call.name + call.desc;
        if (conditionMode) return conditionCall(call, receiver, args);
        if (call.owner.equals(ITEM_STACK) && receiver == Symbol.INPUT_STACK
                && signature.equals("is(" + Type.getDescriptor(Item.class) + ")Z") && args[0] instanceof Item item) {
            return new InputTest(item, true);
        }
        if (receiver instanceof DropStream(var drops) && call.owner.equals(Type.getInternalName(Stream.class))
                && call.desc.equals("(Ljava/util/function/Predicate;)Z")
                && (call.name.equals("anyMatch") || call.name.equals("noneMatch")) && args[0] instanceof Callback callback) {
            InputTest test = stackPredicate(owner, callback, depth);
            if (drops.draw != null || drops.removedItem != null || itemChance != null) throw Unsupported.INSTANCE;
            boolean found = drops.items.stream().anyMatch(test::observes) || drops.keepsInput && observesInput(test);
            return found == call.name.equals("anyMatch");
        }
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getRandom()" + Type.getDescriptor(RandomSource.class))) return Symbol.RANDOM;
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getQueriedLootTableId()" + Type.getDescriptor(ResourceLocation.class)))
            return Symbol.QUERIED_TABLE;
        if (call.owner.equals(LOCATION) && signature.equals("equals(Ljava/lang/Object;)Z")) {
            if (receiver == Symbol.QUERIED_TABLE && args[0] instanceof ResourceLocation table)
                return observesTable(new TableIds(Set.of(table)));
            if (args[0] == Symbol.QUERIED_TABLE && receiver instanceof ResourceLocation table)
                return observesTable(new TableIds(Set.of(table)));
        }
        if (call.owner.equals(LOCATION) && receiver == Symbol.QUERIED_TABLE && signature.equals("getPath()Ljava/lang/String;"))
            return Symbol.QUERIED_PATH;
        if (call.owner.equals(Type.getInternalName(String.class)) && receiver == Symbol.QUERIED_PATH
                && signature.equals("startsWith(Ljava/lang/String;)Z") && args[0] instanceof String prefix)
            return observesTable(new TablePrefix(prefix));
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
        if (call.owner.equals(RANDOM) && receiver == Symbol.RANDOM && signature.equals("nextFloat()F")) {
            if (!independentAppend) return new RandomDraw(randomDraws++, FLOAT_RANDOM_STEPS);
            if (pendingFloat != null) throw Unsupported.INSTANCE;
            pendingFloat = new Object();
            return pendingFloat;
        }
        if (call.owner.equals(RANDOM) && receiver == Symbol.RANDOM && signature.equals("nextDouble()D")
                && !independentAppend) return new RandomDraw(randomDraws++, DOUBLE_RANDOM_STEPS);
        if (call.owner.equals(RANDOM) && receiver == Symbol.RANDOM && signature.equals("nextInt(I)I")
                && !independentAppend) {
            int bound = integer(args[0]);
            if (bound <= 0 || bound > MAX_PATHS) throw Unsupported.INSTANCE;
            var draw = new RandomDraw(randomDraws++, bound);
            var range = decisions.random().get(draw);
            if (range != null) return (int) range.start();
            if (bound == 1) return 0;
            var choices = new ArrayList<RandomRange>(bound);
            for (int index = 0; index < bound; index++) choices.add(new RandomRange(index, index + 1));
            throw new ObserveRandom(draw, choices);
        }
        if (receiver instanceof SeededRandom random && call.owner.equals(JAVA_RANDOM)) {
            if (signature.equals("<init>(J)V")) {
                random.source = new Random(longInteger(args[0]));
                return null;
            }
            if (random.source == null) throw Unsupported.INSTANCE;
            return switch (signature) {
                case "nextFloat()F" -> random.source.nextFloat();
                case "nextDouble()D" -> random.source.nextDouble();
                case "nextInt(I)I" -> {
                    int bound = integer(args[0]);
                    if (bound <= 0) throw Unsupported.INSTANCE;
                    yield random.source.nextInt(bound);
                }
                default -> throw Unsupported.INSTANCE;
            };
        }
        if (call.owner.equals("java/util/List") && receiver instanceof List<?> items && knownList(items)) {
            switch (signature) {
                case "size()I" -> { return items.size(); }
                case "isEmpty()Z" -> { return items.isEmpty(); }
                case "get(I)Ljava/lang/Object;" -> {
                    int index = integer(args[0]);
                    if (index < 0 || index >= items.size()) throw Unsupported.INSTANCE;
                    return items.get(index);
                }
                case "contains(Ljava/lang/Object;)Z" -> {
                    if (args[0] != Symbol.QUERIED_TABLE || items.size() > MAX_INSTRUCTIONS) throw Unsupported.INSTANCE;
                    Set<ResourceLocation> ids = new LinkedHashSet<>();
                    for (Object item : items) {
                        if (!(item instanceof ResourceLocation id)) throw Unsupported.INSTANCE;
                        ids.add(id);
                    }
                    return observesTable(new TableIds(ids));
                }
            }
        }
        if (call.owner.equals("java/util/List") && signature.equals("iterator()Ljava/util/Iterator;")
                && receiver instanceof List<?> items && knownList(items))
            return new ItemIterator(List.copyOf(items).iterator());
        if (call.owner.equals("java/util/Iterator") && receiver instanceof ItemIterator(var iterator)) {
            if (signature.equals("hasNext()Z")) return iterator.hasNext();
            if (signature.equals("next()Ljava/lang/Object;") && iterator.hasNext()) return iterator.next();
        }
        if (call.owner.equals(CONDITION) && receiver instanceof LootItemCondition && args.length == 1
                && args[0] == Symbol.CONTEXT && signature.equals("test(Ljava/lang/Object;)Z")) return receiver;
        if (call.owner.equals(ITEM_STACK) && receiver instanceof StackBuilder item
                && signature.equals("<init>(Lnet/minecraft/core/Holder;ILnet/minecraft/core/component/DataComponentPatch;)V")
                && args[0] instanceof Holder<?> holder
                && args[2] instanceof DataComponentPatch patch) {
            item.stack = stack(holder, integer(args[1]), patch);
            return null;
        }
        if (call.owner.equals(ITEM_STACK) && receiver instanceof StackBuilder item
                && signature.equals("<init>(" + Type.getDescriptor(ItemLike.class) + ")V") && args[0] instanceof Item value) {
            if (value.getClass().getMethod("asItem").getDeclaringClass() != Item.class) throw Unsupported.INSTANCE;
            item.stack = new ItemStack(value);
            return null;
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
            if (option.isPresent()) accept(owner, callback, option.get(), emptyDraw, depth);
            return null;
        }
        if (call.owner.equals(TABLE) && receiver instanceof TableReference(var tableId)
                && signature.equals("getRandomItemsRaw" + RAW_DRAW) && args[0] == Symbol.CONTEXT
                && args[1] instanceof Callback callback) {
            var drops = destination(callback);
            if (executedDraw != null) throw Unsupported.INSTANCE;
            executedDraw = tableId;
            drops.draw = tableId;
            return null;
        }
        if (call.owner.equals(LIST) && receiver instanceof DropList drops) {
            return switch (signature) {
                case "<init>()V" -> null;
                case "<init>(I)V" -> {
                    if (!(args[0] instanceof Integer capacity) || capacity < 0) throw Unsupported.INSTANCE;
                    yield null;
                }
                case "add(Ljava/lang/Object;)Z" -> {
                    ItemStack item = args[0] instanceof StackBuilder builder ? builder.stack :
                            args[0] instanceof ItemStack value ? value : null;
                    if (item == null) throw Unsupported.INSTANCE;
                    drops.items.add(item.copy());
                    yield true;
                }
                case "clear()V" -> {
                    drops.clear();
                    yield null;
                }
                case "removeIf(Ljava/util/function/Predicate;)Z" -> {
                    if (!(args[0] instanceof Callback callback) || !drops.keepsInput || drops.draw != null
                            || !drops.items.isEmpty() || drops.removedItem != null || itemChance != null) {
                        throw Unsupported.INSTANCE;
                    }
                    drops.removedItem = stackPredicate(owner, callback, depth).item();
                    yield Symbol.REMOVED_ITEMS;
                }
                case "isEmpty()Z" -> isEmpty(drops, emptyDraw);
                case "stream()Ljava/util/stream/Stream;" -> new DropStream(drops);
                default -> throw Unsupported.INSTANCE;
            };
        }
        if (call.owner.equals(Type.getInternalName(owner)) && !call.name.equals("<init>")) {
            boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
            var target = method(owner, call.name, call.desc, isStatic);
            if (isStatic) return interpret(owner, target, args, emptyDraw, depth + 1);
            boolean fixedDispatch = receiver != null && (receiver.getClass() == owner
                    || owner.isInstance(receiver) && (target.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) != 0);
            if (fixedDispatch) {
                var parameters = new Object[args.length + 1];
                parameters[0] = receiver;
                System.arraycopy(args, 0, parameters, 1, args.length);
                return interpret(owner, target, parameters, emptyDraw, depth + 1);
            }
        }
        if (receiver != null && Type.getReturnType(call.desc).equals(Type.getType(ItemStack.class))
                && args.length == 0 && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
            Class<?> target = receiver.getClass().getMethod(call.name).getDeclaringClass();
            MethodNode factory = method(target, call.name, call.desc, false);
            return interpret(target, factory, new Object[]{receiver}, emptyDraw, depth + 1);
        }
        throw Unsupported.INSTANCE;
    }

    private Object invokeForScope(Class<?> owner, MethodInsnNode call, Object receiver, Object[] args, int depth,
                                  ScopeChoices choices)
            throws ReflectiveOperationException {
        try {
            if (call.getOpcode() == Opcodes.INVOKESTATIC && !call.owner.equals(Type.getInternalName(owner))
                    && Arrays.asList(args).contains(Symbol.QUERIED_TABLE)) {
                Class<?> target = resolveType(owner, call.owner);
                if (target.getModule() == owner.getModule()) {
                    return interpret(target, method(target, call.name, call.desc, true), args, false, depth + 1);
                }
            }
            return invoke(owner, call, receiver, args, false, depth);
        } catch (Unsupported exception) {
            // 只有与输入列表隔离的值可以跨过未解析的调用。两个分支都要证明返回原列表。
            if (Type.getReturnType(call.desc).getSort() != Type.VOID && scopeOperand(receiver)) {
                for (Object arg : args) if (!scopeOperand(arg)) throw exception;
                return choices;
            }
            throw exception;
        }
    }

    private static boolean scopeOperand(Object value) {
        return value == null || value instanceof ScopeChoices || value == Symbol.QUERIED_TABLE || value == Symbol.QUERIED_PATH
                || value == Symbol.SERVER_LEVEL || value == Symbol.RANDOM || value instanceof ParameterValue || value instanceof ResourceLocation
                || value instanceof String || value instanceof Number || value instanceof Boolean;
    }

    @SuppressWarnings("unchecked")
    private static ItemStack stack(Holder<?> holder, int count, DataComponentPatch patch) {
        if ((holder.getClass() != Holder.Reference.class && holder.getClass() != Holder.Direct.class)
                || !(holder.value() instanceof Item)) throw Unsupported.INSTANCE;
        return new ItemStack((Holder<Item>) holder, count, patch);
    }

    private static boolean knownList(List<?> list) {
        Class<?> type = list.getClass();
        return type == ArrayList.class || type == List.of().getClass() || type == List.of(1).getClass()
                || list instanceof ImmutableList<?> && type.getModule() == ImmutableList.class.getModule();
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
        Object value = field(field, receiver, false);
        if (value instanceof Boolean || value instanceof Double || value instanceof Float || value instanceof Integer) {
            return value;
        }
        throw Unsupported.INSTANCE;
    }

    // 跳过 ASM 附带的 LabelNode / LineNumberNode / FrameNode，只校验返回单实例字段的简单 getter
    private static FieldInsnNode simpleGetterField(MethodNode getter) {
        List<AbstractInsnNode> real = new ArrayList<>(4);
        for (AbstractInsnNode node = getter.instructions.getFirst(); node != null; node = node.getNext()) {
            if (node.getOpcode() >= 0) {
                real.add(node);
                if (real.size() > 3) throw Unsupported.INSTANCE;
            }
        }
        if (real.size() != 3 || !(real.get(0) instanceof VarInsnNode load)
                || load.getOpcode() != Opcodes.ALOAD || load.var != 0
                || !(real.get(1) instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETFIELD
                || real.get(2).getOpcode() != Opcodes.ARETURN) throw Unsupported.INSTANCE;
        return field;
    }

    private @Nullable TableReference table(Object value) {
        if (!(value instanceof ResourceKey<?> key) || !key.isFor(Registries.LOOT_TABLE)) throw Unsupported.INSTANCE;
        var table = Objects.requireNonNull(server).reloadableRegistries().lookup().lookupOrThrow(Registries.LOOT_TABLE)
                .get(ResourceKey.create(Registries.LOOT_TABLE, key.location()));
        return table.isPresent() ? new TableReference(key.location()) : null;
    }

    private void accept(Class<?> owner, Callback callback, Object argument, boolean emptyDraw, int depth)
            throws ReflectiveOperationException {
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
        interpret(owner, method, values, emptyDraw, depth + 1);
    }

    private static DropList destination(Callback callback) {
        var target = callback.target();
        if (target.getTag() == Opcodes.H_INVOKEVIRTUAL && target.getOwner().equals(LIST) && target.getName().equals("add")
                && target.getDesc().equals("(Ljava/lang/Object;)Z") && callback.captures().length == 1
                && callback.captures()[0] instanceof DropList drops) return drops;
        throw Unsupported.INSTANCE;
    }

    private boolean isEmpty(DropList drops, boolean emptyDraw) {
        if (itemChance != null || drops.removedItem != null) throw Unsupported.INSTANCE;
        if (!drops.items.isEmpty()) return false;
        if (drops.keepsInput) {
            if (drops.draw != null) throw Unsupported.INSTANCE;
            return !observesInput(new InputTest(null, true));
        }
        if (drops.draw == null) return true;
        if (testedDraw != null && !Objects.equals(testedDraw, drops.draw)) throw Unsupported.INSTANCE;
        testedDraw = drops.draw;
        return emptyDraw;
    }

    private InputTest stackPredicate(Class<?> owner, Callback callback, int depth) throws ReflectiveOperationException {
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
        Object result = interpret(owner, method(owner, target.getName(), target.getDesc(), staticTarget),
                values, false, depth + 1);
        if (result instanceof InputTest test) return test;
        throw Unsupported.INSTANCE;
    }

    private boolean observesInput(InputTest test) {
        for (InputTest assigned : decisions.inputs()) {
            if (assigned.item() == test.item()) return assigned.present();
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

    private boolean observesTable(TableTarget target) {
        if (target instanceof TableIds(var ids) && ids.isEmpty()) return false;
        if (target instanceof TablePrefix(var prefix) && prefix.isEmpty()) return true;
        for (var test : decisions.tables()) {
            if (test.matches() && contains(target, test.target())) return true;
            if (test.matches() && disjoint(target, test.target())) return false;
            if (!test.matches() && contains(test.target(), target)) return false;
        }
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
                             Map<ConditionIdentity, Boolean> locations) {
        static final Decisions EMPTY = new Decisions(List.of(), List.of(), List.of(), Map.of(), Map.of());

        Decisions with(InputTest test) {
            var next = new ArrayList<>(inputs);
            next.add(test);
            return new Decisions(next, parameters, tables, random, locations);
        }

        Decisions with(ParameterTest test) {
            var next = new ArrayList<>(parameters);
            next.add(test);
            return new Decisions(inputs, next, tables, random, locations);
        }

        Decisions with(TableTest test) {
            var next = new ArrayList<>(tables);
            next.add(test);
            return new Decisions(inputs, parameters, next, random, locations);
        }

        Decisions with(RandomDraw draw, RandomRange range) {
            var next = new LinkedHashMap<>(random);
            next.put(draw, range);
            return new Decisions(inputs, parameters, tables, next, locations);
        }

        Decisions with(ConditionIdentity identity, boolean matches) {
            var next = new LinkedHashMap<>(locations);
            next.put(identity, matches);
            return new Decisions(inputs, parameters, tables, random, next);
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

    private static final class ObserveLocation extends RuntimeException {
        private final ConditionIdentity identity;

        private ObserveLocation(ConditionIdentity identity) {
            super(null, null, false, false);
            this.identity = identity;
        }
    }

    private static final class ObserveTable extends RuntimeException {
        private final TableTarget target;

        private ObserveTable(TableTarget target) {
            super(null, null, false, false);
            this.target = target;
        }
    }

    private record RandomDraw(int index, long steps) {}

    private record RandomRange(long start, long end) {}

    private record RandomComparison(RandomDraw draw, double threshold, boolean reversed) {}

    private record ParameterKey(LootContextParam<?> id, Class<?> type) {}

    private record ParameterValue(ParameterKey key) {
        LootContextParam<?> id() {
            return key.id();
        }
    }

    private static final class ScopeChoices {
        private final List<Boolean> decisions;
        private int index;

        private ScopeChoices(List<Boolean> decisions) {
            this.decisions = decisions;
        }

        boolean choose() {
            if (index == decisions.size()) throw ObserveScopeChoice.INSTANCE;
            return decisions.get(index++);
        }
    }

    private static final class ObserveScopeChoice extends RuntimeException {
        private static final ObserveScopeChoice INSTANCE = new ObserveScopeChoice();

        private ObserveScopeChoice() {
            super(null, null, false, false);
        }
    }

    private static final class SeededRandom {
        private @Nullable Random source;
    }

    private static final class ObserveRandom extends RuntimeException {
        private final RandomDraw draw;
        private final List<RandomRange> partitions;

        private ObserveRandom(RandomDraw draw, List<RandomRange> partitions) {
            super(null, null, false, false);
            this.draw = draw;
            this.partitions = partitions;
        }
    }

    private static final class PathLimit extends RuntimeException {}

    private static final class ObserveParameter extends RuntimeException {
        private final LootContextParam<?> parameter;
        private final @Nullable Class<?> type;

        private ObserveParameter(LootContextParam<?> parameter, @Nullable Class<?> type) {
            super(null, null, false, false);
            this.parameter = parameter;
            this.type = type;
        }
    }

    private static final class ObserveInput extends RuntimeException {
        private final @Nullable Item item;

        private ObserveInput(@Nullable Item item) {
            super(null, null, false, false);
            this.item = item;
        }
    }

    private enum Symbol {CONTEXT, SERVER_LEVEL, STRUCTURE_MANAGER, ORIGIN_BLOCK_POS, QUERIED_TABLE, QUERIED_PATH, RESOLVER, LOOKUP, RANDOM, INPUT_STACK, REMOVED_ITEMS}

    private record TableReference(ResourceLocation id) {
    }

    private record Callback(Handle target, Object[] captures) {
    }

    private record FloatComparison(Object draw, float threshold) {
    }

    private record GuardedAppend(LabelNode end, List<Object> stack, int before) {
    }

    private record ItemIterator(Iterator<?> values) {
    }

    private record DropStream(DropList list) {
    }

    private static final class StackBuilder {
        private @Nullable ItemStack stack;
    }

    private record Outcome(boolean keepsInput, List<ItemStack> items, @Nullable ResourceLocation draw,
                           @Nullable Item removedItem,
                           List<LootItemCondition> gates) {
        boolean unchanged() {
            return keepsInput && items.isEmpty() && draw == null && removedItem == null;
        }
    }

    private static final class DropList {
        private boolean keepsInput;
        private final List<ItemStack> items = new ArrayList<>();
        private @Nullable ResourceLocation draw;
        private @Nullable Item removedItem;

        private DropList(boolean keepsInput) {
            this.keepsInput = keepsInput;
        }

        private void clear() {
            keepsInput = false;
            items.clear();
            draw = null;
            removedItem = null;
        }
    }

    private static final class Unsupported extends RuntimeException {
        private static final Unsupported INSTANCE = new Unsupported();

        private Unsupported() {
            super(null, null, false, false);
        }
    }
}
