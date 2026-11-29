package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.common.collect.ImmutableList;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Path;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Scope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableIds;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TablePrefix;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTest;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.lang.reflect.Modifier;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * 将实际入口中的列表行为和抽取调用编译为已有的有序规则。
 */
final class LootModifierCompiler {
    private static final int MAX_INSTRUCTIONS = 512;
    private static final int MAX_CALL_DEPTH = 8;
    private static final int MAX_PATHS = 32;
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
    private @Nullable Double randomThreshold;
    private boolean conditionMode;
    private boolean highRandom;
    private boolean drewRandom;
    private String instructionLocation = "";

    private LootModifierCompiler(@Nullable MinecraftServer server) {
        this(server, Decisions.EMPTY, false);
    }

    private LootModifierCompiler(@Nullable MinecraftServer server, Decisions decisions, boolean independentAppend) {
        this.server = server;
        this.decisions = decisions;
        this.independentAppend = independentAppend;
    }

    static boolean usesBaseConditions(IGlobalLootModifier modifier) {
        try {
            return modifier.getClass().getMethod("apply", ObjectArrayList.class, LootContext.class)
                    .getDeclaringClass() == LootModifier.class;
        } catch (NoSuchMethodException exception) {
            return false;
        }
    }

    /**
     * null 表示当前求值模型无法证明该入口的效果。
     */
    static @Nullable List<LootModifierRule> compile(MinecraftServer server, ResourceLocation id,
                                                    IGlobalLootModifier modifier, boolean baseConditions, List<LootItemCondition> conditions) {
        var compiler = new LootModifierCompiler(server);
        try {
            Class<?> owner = implementation(modifier.getClass(), baseConditions ? "doApply" : "apply");
            MethodNode entry = method(owner, baseConditions ? "doApply" : "apply", ENTRY, false);
            List<Path> paths;
            try {
                paths = compiler.paths(owner, entry, modifier);
            } catch (PathLimit limit) {
                compiler = new LootModifierCompiler(server, Decisions.EMPTY, true);
                paths = compiler.paths(owner, entry, modifier);
            }
            if (paths.isEmpty()) return List.of();
            if (paths.stream().allMatch(path -> path.operation() == Operation.UNKNOWN)) return null;
            return List.of(new LootModifierRule(id, conditions, Scope.ALL, paths));
        } catch (ReflectiveOperationException | LinkageError | Unsupported | PathLimit exception) {
            Constants.LOG.warn("{}通用 GLM 解释未覆盖 {}：{} {}", Constants.LOG_TAG, id,
                    exception.getClass().getSimpleName(), compiler.instructionLocation);
            return null;
        }
    }

    private List<Path> paths(Class<?> owner, MethodNode entry, IGlobalLootModifier modifier)
            throws ReflectiveOperationException {
        var pending = new ArrayDeque<Decisions>();
        pending.add(Decisions.EMPTY);
        var paths = new ArrayList<Path>();
        int explored = 0;
        while (!pending.isEmpty()) {
            if (++explored > 2 * MAX_PATHS - 1) throw new PathLimit();
            var decisions = pending.removeFirst();
            var compiler = new LootModifierCompiler(server, decisions, independentAppend);
            try {
                Path path = compiler.path(owner, entry, modifier);
                if (path != null) paths.add(path);
            } catch (ObserveInput branch) {
                pending.addFirst(decisions.with(new InputTest(branch.item, false)));
                pending.addFirst(decisions.with(new InputTest(branch.item, true)));
            } catch (ObserveParameter branch) {
                pending.addFirst(decisions.with(new ParameterTest(branch.parameter, branch.type, false)));
                pending.addFirst(decisions.with(new ParameterTest(branch.parameter, branch.type, true)));
            } catch (ObserveRandom branch) {
                for (var range : branch.partitions) pending.addLast(decisions.with(branch.draw, range));
            } catch (ObserveTable branch) {
                pending.addFirst(decisions.with(new TableTest(branch.target, false)));
                pending.addFirst(decisions.with(new TableTest(branch.target, true)));
            } catch (Unsupported exception) {
                if (independentAppend) throw exception;
                paths.add(new Path(decisions.inputs(), List.copyOf(compiler.repeatedConditions), Operation.UNKNOWN,
                        decisions.chance(), List.of(), null, null, decisions.parameters(), decisions.tables()));
            } finally {
                this.instructionLocation = compiler.instructionLocation;
            }
        }
        return paths;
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
                    decisions.chance(), List.of(), outcome.draw(), null, decisions.parameters(), decisions.tables());
        }
        if (outcome.unchanged()) return null;
        if (outcome.removedItem() != null) {
            if (!outcome.keepsInput() || outcome.draw() != null || !outcome.items().isEmpty() || itemChance != null) {
                throw Unsupported.INSTANCE;
            }
            return new Path(decisions.inputs(), outcome.gates(), Operation.REMOVE_ITEM,
                    decisions.chance(), List.of(), null, outcome.removedItem(), decisions.parameters(), decisions.tables());
        }
        Operation operation;
        if (itemChance != null) {
            if (!outcome.keepsInput() || outcome.draw() != null || outcome.items().size() != independentItems) {
                throw Unsupported.INSTANCE;
            }
            operation = Operation.APPEND_INDEPENDENT_ITEMS;
            return new Path(decisions.inputs(), outcome.gates(), operation, itemChance,
                    outcome.items(), outcome.draw(), null, decisions.parameters(), decisions.tables());
        } else if (outcome.keepsInput()) {
            operation = outcome.draw() == null ? Operation.APPEND : Operation.APPEND_RAW_TABLE;
        } else operation = Operation.REPLACE;
        return new Path(decisions.inputs(), outcome.gates(), operation, decisions.chance(), outcome.items(), outcome.draw(), null,
                decisions.parameters(), decisions.tables());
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
            var compiler = new LootModifierCompiler(null);
            compiler.conditionMode = true;
            Class<?> type = condition.getClass();
            Class<?> owner = implementation(type, "test", CONDITION_ENTRY);
            MethodNode entry = method(owner, "test", CONDITION_ENTRY, false);
            Object[] arguments = {condition, Symbol.CONTEXT};
            boolean low = truth(compiler.interpret(owner, entry, arguments, false, 0));
            Double threshold = compiler.randomThreshold;
            if (threshold == null) {
                if (compiler.drewRandom) throw Unsupported.INSTANCE;
                return low ? 1.0 : 0.0;
            }
            compiler.highRandom = true;
            compiler.drewRandom = false;
            boolean high = truth(compiler.interpret(owner, entry, arguments, false, 0));
            if (high == low) return low ? 1.0 : 0.0;
            double outcomes = 0x1.0p53;
            double below = Math.ceil(threshold * outcomes) / outcomes;
            return low ? below : 1 - below;
        } catch (ReflectiveOperationException | LinkageError | Unsupported exception) {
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
        var code = LootModifierCode.find(owner);
        if (code == null) throw Unsupported.INSTANCE;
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
                        if (!Boolean.TRUE.equals(knownParameter(parameter.id(), expected))
                                && !Boolean.FALSE.equals(knownParameter(parameter.id(), null))) throw Unsupported.INSTANCE;
                    } else if (!validCast(type, value)) {
                        throw Unsupported.INSTANCE;
                    }
                }
                case Opcodes.INSTANCEOF -> {
                    Object value = stack.removeLast();
                    Class<?> type = resolveType(owner, ((TypeInsnNode) instruction).desc);
                    if (!(value instanceof ParameterValue parameter)) throw Unsupported.INSTANCE;
                    stack.add(observesParameter(parameter.id(), type));
                }
                case Opcodes.GETSTATIC -> {
                    var field = (FieldInsnNode) instruction;
                    stack.add(platformConstant(field));
                }
                case Opcodes.GETFIELD -> stack.add(field((FieldInsnNode) instruction, stack.removeLast(), true));
                case Opcodes.INVOKEDYNAMIC -> stack.add(lambda((InvokeDynamicInsnNode) instruction, stack));
                case Opcodes.INVOKEINTERFACE, Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC -> {
                    var call = (MethodInsnNode) instruction;
                    Object[] values = arguments(stack, Type.getArgumentTypes(call.desc).length);
                    Object receiver = call.getOpcode() == Opcodes.INVOKESTATIC ? null : stack.removeLast();
                    Object value = invoke(owner, call, receiver, values, emptyDraw, depth);
                    if (Type.getReturnType(call.desc).getSort() != Type.VOID) stack.add(value);
                }
                case Opcodes.DCMPG, Opcodes.DCMPL -> {
                    Object right = stack.removeLast();
                    Object left = stack.removeLast();
                    stack.add(conditionMode ? compare(left, right) : compareNumbers(left, right, instruction.getOpcode()));
                }
                case Opcodes.FCMPG, Opcodes.FCMPL -> {
                    Object right = stack.removeLast();
                    Object left = stack.removeLast();
                    if (!independentAppend) {
                        stack.add(compareNumbers(left, right, instruction.getOpcode()));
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
                    boolean present = value instanceof ParameterValue parameter
                            ? observesParameter(parameter.id(), null) : value != null;
                    if (present == (instruction.getOpcode() == Opcodes.IFNONNULL))
                        instruction = ((JumpInsnNode) instruction).label;
                }
                case Opcodes.IFEQ, Opcodes.IFNE -> {
                    Object value = stack.removeLast();
                    boolean jumpOnTrue = instruction.getOpcode() == Opcodes.IFNE;
                    var label = ((JumpInsnNode) instruction).label;
                    if (value instanceof LootItemCondition condition) {
                        verifyGuard(jumpOnTrue ? instruction.getNext() : label, locals, depth);
                        repeatedConditions.add(condition);
                        if (jumpOnTrue) instruction = label;
                    } else if (value instanceof RandomComparison comparison) {
                        if (randomBranch(comparison, instruction.getOpcode())) instruction = label;
                    } else if (truth(value) == jumpOnTrue) instruction = label;
                }
                case Opcodes.IFGE, Opcodes.IFLT, Opcodes.IFLE, Opcodes.IFGT -> {
                    Object value = stack.removeLast();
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
                    if (instruction.getOpcode() != Opcodes.IFGE && instruction.getOpcode() != Opcodes.IFLT
                            || value != Symbol.BELOW && value != Symbol.AT_LEAST) throw Unsupported.INSTANCE;
                    if ((value == Symbol.AT_LEAST) == (instruction.getOpcode() == Opcodes.IFGE)) {
                        instruction = ((JumpInsnNode) instruction).label;
                    }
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

    private static boolean validCast(String name, Object value) {
        if (value == null) return true;
        return switch (name) {
            case "java/lang/Boolean" -> value instanceof Boolean;
            case "java/lang/Double" -> value instanceof Double;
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

    private Symbol compare(Object left, Object right) {
        if (left != Symbol.NEXT_DOUBLE || !(right instanceof Double threshold) || !Double.isFinite(threshold)) {
            throw Unsupported.INSTANCE;
        }
        double bounded = Math.clamp(threshold, 0, 1);
        if (randomThreshold != null && !randomThreshold.equals(bounded)) throw Unsupported.INSTANCE;
        randomThreshold = bounded;
        return highRandom ? Symbol.AT_LEAST : Symbol.BELOW;
    }

    private static Object compareNumbers(Object left, Object right, int opcode) {
        if (left instanceof RandomDraw draw && right instanceof Number threshold && !Double.isNaN(threshold.doubleValue()))
            return new RandomComparison(draw, threshold.doubleValue(), false);
        if (right instanceof RandomDraw draw && left instanceof Number threshold && !Double.isNaN(threshold.doubleValue()))
            return new RandomComparison(draw, threshold.doubleValue(), true);
        if (left instanceof Number first && right instanceof Number second) {
            double a = first.doubleValue();
            double b = second.doubleValue();
            if (Double.isNaN(a) || Double.isNaN(b)) return opcode == Opcodes.FCMPG || opcode == Opcodes.DCMPG ? 1 : -1;
            return a < b ? -1 : a > b ? 1 : 0;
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

    private static Object platformConstant(FieldInsnNode field) throws ReflectiveOperationException {
        if (field.owner.equals(REGISTRIES) && field.name.equals("LOOT_TABLE") && field.desc.equals(KEY)) {
            return Registries.LOOT_TABLE;
        }
        if (field.owner.equals(Type.getInternalName(LootContextParams.class)) && field.desc.equals(PARAMETER)) {
            var constant = LootContextParams.class.getField(field.name);
            if (constant.getType() == LootContextParam.class && Modifier.isStatic(constant.getModifiers())
                    && Modifier.isFinal(constant.getModifiers())) return constant.get(null);
        }
        throw Unsupported.INSTANCE;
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
                && args.length == 1 && args[0] instanceof LootContextParam<?> parameter) {
            if (signature.equals("hasParam(" + PARAMETER + ")Z")) return observesParameter(parameter, null);
            if (signature.equals("getParamOrNull(" + PARAMETER + ")Ljava/lang/Object;")) return new ParameterValue(parameter);
        }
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
        if (call.owner.equals(RANDOM) && receiver == Symbol.RANDOM && signature.equals("nextDouble()D")) {
            if (drewRandom) throw Unsupported.INSTANCE;
            drewRandom = true;
            return Symbol.NEXT_DOUBLE;
        }
        if (receiver instanceof Boolean && signature.equals("booleanValue()Z") && call.owner.equals("java/lang/Boolean")) {
            return receiver;
        }
        if (receiver instanceof Double && signature.equals("doubleValue()D") && call.owner.equals("java/lang/Double")) {
            return receiver;
        }
        if (receiver == null || receiver instanceof Symbol || args.length != 0
                || Type.getReturnType(call.desc).getSort() != Type.OBJECT
                || (call.getOpcode() != Opcodes.INVOKEVIRTUAL && call.getOpcode() != Opcodes.INVOKEINTERFACE)) {
            throw Unsupported.INSTANCE;
        }
        Class<?> target = receiver.getClass().getMethod(call.name).getDeclaringClass();
        MethodNode getter = method(target, call.name, call.desc, false);
        var instructions = getter.instructions.iterator();
        if (getter.instructions.size() != 3 || !(instructions.next() instanceof VarInsnNode load)
                || load.getOpcode() != Opcodes.ALOAD || load.var != 0
                || !(instructions.next() instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETFIELD
                || instructions.next().getOpcode() != Opcodes.ARETURN) throw Unsupported.INSTANCE;
        Object value = field(field, receiver, false);
        if (value instanceof Boolean || value instanceof Double) return value;
        throw Unsupported.INSTANCE;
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
        if (target instanceof TableIds ids && ids.ids().isEmpty()) return false;
        if (target instanceof TablePrefix prefix && prefix.prefix().isEmpty()) return true;
        for (var test : decisions.tables()) {
            if (test.matches() && contains(target, test.target())) return true;
            if (test.matches() && disjoint(target, test.target())) return false;
            if (!test.matches() && contains(test.target(), target)) return false;
        }
        throw new ObserveTable(target);
    }

    private static boolean contains(TableTarget outer, TableTarget inner) {
        return switch (inner) {
            case TableIds ids -> ids.ids().stream().allMatch(outer::includes);
            case TablePrefix prefix -> outer instanceof TablePrefix parent && prefix.prefix().startsWith(parent.prefix());
        };
    }

    private static boolean disjoint(TableTarget first, TableTarget second) {
        if (first instanceof TableIds ids) return ids.ids().stream().noneMatch(second::includes);
        if (second instanceof TableIds ids) return ids.ids().stream().noneMatch(first::includes);
        return !contains(first, second) && !contains(second, first);
    }

    private record Decisions(List<InputTest> inputs, List<ParameterTest> parameters,
                             List<TableTest> tables, Map<RandomDraw, RandomRange> random) {
        static final Decisions EMPTY = new Decisions(List.of(), List.of(), List.of(), Map.of());

        Decisions with(InputTest test) {
            var next = new ArrayList<>(inputs);
            next.add(test);
            return new Decisions(next, parameters, tables, random);
        }

        Decisions with(ParameterTest test) {
            var next = new ArrayList<>(parameters);
            next.add(test);
            return new Decisions(inputs, next, tables, random);
        }

        Decisions with(TableTest test) {
            var next = new ArrayList<>(tables);
            next.add(test);
            return new Decisions(inputs, parameters, next, random);
        }

        Decisions with(RandomDraw draw, RandomRange range) {
            var next = new LinkedHashMap<>(random);
            next.put(draw, range);
            return new Decisions(inputs, parameters, tables, next);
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

    private record ParameterValue(LootContextParam<?> id) {}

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

    private enum Symbol {CONTEXT, QUERIED_TABLE, QUERIED_PATH, RESOLVER, LOOKUP, RANDOM, NEXT_DOUBLE, BELOW, AT_LEAST, INPUT_STACK, REMOVED_ITEMS}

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
