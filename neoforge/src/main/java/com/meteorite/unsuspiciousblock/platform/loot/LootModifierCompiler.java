package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Diagnostic;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.mojang.serialization.JsonOps;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Arm;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Partition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.RandomSpan;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Terminal;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.WeightedChoice;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.WeightedDraw;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.IndexedDraw;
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
import net.minecraft.advancements.critereon.BlockPredicate;
import net.minecraft.advancements.critereon.EntityEquipmentPredicate;
import net.minecraft.advancements.critereon.EntityPredicate;
import net.minecraft.advancements.critereon.ItemPredicate;
import net.minecraft.advancements.critereon.LocationPredicate;
import net.minecraft.advancements.critereon.StatePropertiesPredicate;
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
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.storage.loot.IntRange;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemEntityPropertyCondition;
import net.minecraft.world.level.storage.loot.predicates.MatchTool;
import net.minecraft.world.level.storage.loot.predicates.TimeCheck;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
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
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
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
import java.util.Spliterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.DoubleStream;
import java.util.stream.Stream;
import java.util.stream.Collectors;

/**
 * 将实际入口中的列表行为和抽取调用编译为已有的有序规则。
 */
final class LootModifierCompiler {
    private enum AnalysisMode { MODIFIER, CONDITION, READ_ONLY_CALLBACK }

    private static final Set<String> REPORTED_FALLBACKS = ConcurrentHashMap.newKeySet();
    private static final int MAX_INSTRUCTIONS = 512;
    private static final int MAX_CALL_DEPTH = 8;
    private static final int MAX_PATHS = 32;
    private static final int MAX_PATH_WORK = MAX_INSTRUCTIONS * MAX_PATHS;
    private static final int MAX_ANALYSIS_WORK = MAX_PATH_WORK * MAX_PATHS;
    private static final long MAX_WEIGHT_RANK_WORK = 64L * MAX_ANALYSIS_WORK;
    private static final int MAX_PENDING = 2 * MAX_PATHS;
    private static final List<Class<?>> CONSTANT_OWNERS = List.of(StructureTags.class, BiomeTags.class,
            BlockTags.class, ItemTags.class, Blocks.class, BlockStateProperties.class, EquipmentSlot.class,
            EntityType.class, Level.class);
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
    private final AnalysisMode mode;
    private final LootModifierInputs inputs;
    private final @Nullable Class<?> initializedType;
    private final Work work;
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private final List<LootItemCondition> repeatedConditions = new ArrayList<>();
    private final Set<Object> escapedInputs = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<FieldAddress, Object> fieldValues = new LinkedHashMap<>();
    private final Set<Field> unknownFields = new HashSet<>();
    private Decisions decisions = Decisions.EMPTY;
    private int randomDraws;
    private final List<Draw> executedDraws = new ArrayList<>();
    private boolean opaqueTrigger;
    private boolean opaqueRandom;

    private LootModifierCompiler(@Nullable MinecraftServer server, AnalysisMode mode, LootModifierInputs inputs) {
        this(server, mode, inputs, null, new Work());
    }

    private LootModifierCompiler(@Nullable MinecraftServer server, AnalysisMode mode, LootModifierInputs inputs,
                                 @Nullable Class<?> initializedType, Work work) {
        this.server = server;
        this.mode = mode;
        this.inputs = inputs;
        this.initializedType = initializedType;
        this.work = work;
    }

    /** 仅当完整入口已证明对列表无影响时返回 {@link Optional#empty()}。 */
    static Optional<LootModifierRule> compile(MinecraftServer server, ResourceLocation id, IGlobalLootModifier modifier,
                                              LootModifierInputs inputs, @Nullable Set<ResourceLocation> tableScope) {
        List<LootItemCondition> conditions = List.of();
        try {
            boolean base = modifier.getClass().getMethod("apply", ObjectArrayList.class, LootContext.class)
                    .getDeclaringClass() == LootModifier.class;
            if (base) conditions = List.of(((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions());
            String name = base ? "doApply" : "apply";
            Class<?> owner = implementation(modifier.getClass(), name);
            var entry = method(owner, name, ENTRY, false);
            var work = tableScope == null ? new Work() : new Work(new TableIds(tableScope));
            var compiler = new LootModifierCompiler(server, AnalysisMode.MODIFIER, inputs, modifier.getClass(), work);
            compiler.enter(owner, entry,
                    new Object[]{modifier, new DropList(LIST, true), Symbol.CONTEXT});
            Analysis analysis = analyze(compiler);
            var residual = analysis.diagnostics.isEmpty() || entry.instructions.size() > MAX_PATH_WORK
                    ? LootModifierOutputUsage.Effect.UNKNOWN : LootModifierOutputUsage.analyze(owner, entry);
            List<Path> paths = analysis.paths(residual, compiler.work.wheels);
            if (paths.isEmpty()) return Optional.empty();
            analysis.diagnostics.forEach(diagnostic -> report(id, diagnostic.message()));
            return Optional.of(new LootModifierRule(id, conditions, paths,
                    analysis.converged ? "bytecode: loop fixed point" : "bytecode",
                    List.of(), analysis.partition(), List.copyOf(analysis.diagnostics)));
        } catch (ReflectiveOperationException | LinkageError | Unsupported | LootModifierCode.Unavailable exception) {
            String diagnostic = reason(exception);
            report(id, diagnostic);
            return Optional.of(new LootModifierRule(id, conditions, List.of(
                    new LootModifierCompiler(server, AnalysisMode.MODIFIER, inputs).residual()), "bytecode",
                    List.of(), LootModifierRule.Partition.UNPROVED,
                    List.of(new Diagnostic("bytecode", diagnostic, "", List.of()))));
        }
    }

    private static void report(ResourceLocation id, String diagnostic) {
        if (REPORTED_FALLBACKS.add(id + "|" + diagnostic)) {
            Constants.LOG.warn("{}GLM analysis is incomplete for {}: {}", Constants.LOG_TAG, id, diagnostic);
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
            var compiler = new LootModifierCompiler(null, AnalysisMode.CONDITION, new LootModifierInputs());
            compiler.enter(owner, method(owner, "test", CONDITION_ENTRY, false), new Object[]{condition, Symbol.CONTEXT});
            Analysis analysis = analyze(compiler);
            return analysis.diagnostics.isEmpty() ? Math.clamp(analysis.conditionChance, 0, 1) : null;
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
            int quantum = MAX_PATH_WORK;
            while (!current.frames.isEmpty()) {
                if (quantum-- == 0) {
                    pending.addLast(current);
                    break;
                }
                Frame frame = current.frames.getLast();
                var instruction = frame.next;
                if (!current.spendInstruction()) {
                    analysis.incomplete(current, "instruction budget", instruction);
                    break;
                }
                if (instruction == null) {
                    analysis.incomplete(current, "missing return", null);
                    break;
                }
                if (instruction instanceof LabelNode label && !frame.opaqueLoops.isEmpty()
                        && frame.opaqueLoops.stream().anyMatch(loop -> loop.head() == label)) {
                    widenOpaqueLoopCounters(frame, label);
                }
                // 在块入口去重，避免循环反复传播同一符号状态。
                if ((instruction instanceof LabelNode || instruction == frame.method.instructions.getFirst())
                        && !visited.add(current.key())) {
                    if (frame.opaqueLoops.stream().anyMatch(loop -> loop.contains(frame.method, instruction))) {
                        analysis.converged = true;
                    } else {
                        analysis.incomplete(current, "revisited control flow", instruction);
                    }
                    break;
                }
                List<Object> operands = instruction instanceof MethodInsnNode || instruction instanceof JumpInsnNode
                        || instruction instanceof TableSwitchInsnNode || instruction instanceof LookupSwitchInsnNode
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
                    var choices = observation.choices(current.decisions);
                    if (observation instanceof ObserveRandom random && instruction instanceof JumpInsnNode
                            && current.mode == AnalysisMode.MODIFIER && !current.opaqueTrigger
                            && current.frames.size() == 1 && current.work.wheels.contains(random.draw)
                            && choices.size() == 2) {
                        var selected = current.fork(choices.getFirst());
                        if (selected.finishWheelArm(analysis)) {
                            current.decisions = choices.getLast();
                            continue;
                        }
                    }
                    for (var choice : choices.reversed()) {
                        var branch = current.fork(choice);
                        if (pending.size() < MAX_PENDING) pending.addFirst(branch);
                        else analysis.incomplete(branch, "state budget", instruction);
                    }
                    break;
                } catch (OpaqueBranch branch) {
                    current.opaqueTrigger = true;
                    var alternative = current.fork(current.decisions);
                    alternative.frames.getLast().next = branch.target;
                    recordOpaqueLoops(current.work, frame, alternative.frames.getLast(), instruction, frame.next, branch.target);
                    enqueue(pending, analysis, alternative, instruction);
                } catch (SwitchBranches branch) {
                    current.opaqueTrigger = true;
                    frame.next = branch.targets.getFirst();
                    for (var target : branch.targets.subList(1, branch.targets.size())) {
                        var alternative = current.fork(current.decisions);
                        alternative.frames.getLast().next = target;
                        recordOpaqueLoops(current.work, frame, alternative.frames.getLast(), instruction, frame.next, target);
                        enqueue(pending, analysis, alternative, instruction);
                    }
                } catch (InstructionExit exit) {
                    LabelNode handler = exit.arithmetic ? arithmeticHandler(frame, instruction) : null;
                    if (exit.mayContinue) current.opaqueTrigger = true;
                    if (handler == null) {
                        analysis.incomplete(current, exit.getMessage(), instruction);
                        if (!exit.mayContinue) break;
                    } else if (exit.mayContinue) {
                        var alternative = current.fork(current.decisions);
                        alternative.frames.getLast().catchException(handler);
                        enqueue(pending, analysis, alternative, instruction);
                    } else {
                        frame.catchException(handler);
                    }
                } catch (ReflectiveOperationException | LinkageError | Unsupported | LootModifierCode.Unavailable failure) {
                    analysis.incomplete(current, reason(failure), instruction);
                    break;
                }
            }
        }
        return analysis;
    }

    private boolean finishWheelArm(Analysis analysis) {
        var region = region();
        var frame = frames.getLast();
        var comparison = frame.next;
        int draws = randomDraws;
        boolean unknownRandom = opaqueRandom;
        try {
            frame.next = Objects.requireNonNull(comparison).getNext();
            transfer(frame, comparison);
            while (spendInstruction() && frame.next != null) {
                var instruction = frame.next;
                if (instruction instanceof JumpInsnNode jump && (jump.getOpcode() != Opcodes.GOTO
                        || frame.method.instructions.indexOf(jump.label) <= frame.method.instructions.indexOf(jump))) return false;
                if (instruction instanceof TableSwitchInsnNode || instruction instanceof LookupSwitchInsnNode) return false;
                frame.next = instruction.getNext();
                if (transfer(frame, instruction) instanceof Returned(var value)) {
                    if (frames.size() != 1 || randomDraws != draws || opaqueRandom != unknownRandom || !region.equals(region()))
                        return false;
                    Path path = result(value);
                    if (path != null && (path.operation() != Operation.APPEND || !path.draws().isEmpty()
                            || !path.indexedDraws().isEmpty())) return false;
                    analysis.finished.add(new RegionPath(region, path, false, false));
                    return true;
                }
                if (frames.size() != 1) return false;
            }
        } catch (ReflectiveOperationException | LinkageError | Unsupported | LootModifierCode.Unavailable
                 | Observe | OpaqueBranch | SwitchBranches | InstructionExit failure) {
            // 不能证明为直接退出时，交回普通控制流解释。
        }
        return false;
    }

    private static void enqueue(ArrayDeque<LootModifierCompiler> pending, Analysis analysis,
                                LootModifierCompiler branch, AbstractInsnNode instruction) {
        if (pending.size() < MAX_PENDING) pending.addLast(branch);
        else analysis.incomplete(branch, "state budget", instruction);
    }

    private static void recordOpaqueLoops(Work work, Frame fallThroughFrame, Frame jumpFrame,
                                          AbstractInsnNode branchInstruction,
                                          @Nullable AbstractInsnNode fallThroughTarget,
                                          LabelNode jumpTarget) {
        // 不透明条件一边留在循环体内、一边离开循环体时，该循环的迭代次数在静态下不可定界。
        for (var loop : work.loops.computeIfAbsent(fallThroughFrame.method, LootModifierCompiler::backEdges)) {
            if (!loop.contains(fallThroughFrame.method, branchInstruction)) continue;
            boolean fallInLoop = loop.contains(fallThroughFrame.method, fallThroughTarget);
            boolean targetInLoop = loop.contains(fallThroughFrame.method, jumpTarget);
            if (fallInLoop == targetInLoop) continue;
            if (fallInLoop) fallThroughFrame.opaqueLoops.add(loop);
            else jumpFrame.opaqueLoops.add(loop);
        }
    }

    private static void widenOpaqueLoopCounters(Frame frame, LabelNode head) {
        Object[] previous = frame.loopHeadLocals.get(head);
        if (previous == null) {
            frame.loopHeadLocals.put(head, Arrays.copyOf(frame.locals, frame.locals.length));
            return;
        }
        int slots = Math.min(previous.length, frame.locals.length);
        for (int index = 0; index < slots; index++) {
            Object current = frame.locals[index];
            if (Objects.equals(previous[index], current)) continue;
            if (current instanceof Integer || current instanceof Float) {
                frame.locals[index] = UnknownValue.SCALAR;
            } else if (current instanceof Long || current instanceof Double) {
                frame.locals[index] = UnknownValue.WIDE;
            }
        }
        frame.loopHeadLocals.put(head, Arrays.copyOf(frame.locals, frame.locals.length));
    }

    private void enter(Class<?> owner, MethodNode method, Object[] arguments) {
        if (frames.size() >= MAX_CALL_DEPTH || method.instructions.size() > MAX_PATH_WORK) throw Unsupported.INSTANCE;
        frames.addLast(new Frame(owner, method, arguments));
    }

    private LootModifierCompiler fork(Decisions choice) {
        var next = new LootModifierCompiler(server, mode, inputs, initializedType, work);
        next.decisions = choice;
        next.randomDraws = randomDraws;
        next.executedDraws.addAll(executedDraws);
        next.opaqueTrigger = opaqueTrigger;
        next.opaqueRandom = opaqueRandom;
        next.repeatedConditions.addAll(repeatedConditions);
        next.escapedInputs.addAll(escapedInputs);
        IdentityHashMap<Object, Object> copies = new IdentityHashMap<>();
        for (Frame frame : frames) next.frames.addLast(frame.copy(copies));
        fieldValues.forEach((address, value) -> next.fieldValues.put(address, copyValue(value, copies)));
        next.unknownFields.addAll(unknownFields);
        return next;
    }

    private boolean spendInstruction() {
        return work.spendInstruction();
    }

    private StateKey key() {
        List<FrameKey> points = new ArrayList<>(frames.size());
        for (Frame frame : frames) {
            Map<LabelNode, List<Object>> loopInputs = new LinkedHashMap<>();
            frame.loopHeadLocals.forEach((head, values) -> loopInputs.put(head, stateValues(values)));
            points.add(new FrameKey(frame.next, Arrays.stream(frame.locals).map(LootModifierCompiler::valueKey).toList(),
                    frame.stack.stream().map(LootModifierCompiler::valueKey).toList(), Set.copyOf(frame.opaqueLoops),
                    Map.copyOf(loopInputs)));
        }
        var escaped = escapedInputs.stream().map(IdentityValue::new).collect(Collectors.toUnmodifiableSet());
        Map<FieldAddress, Object> fields = new LinkedHashMap<>();
        fieldValues.forEach((address, value) -> fields.put(address, valueKey(value)));
        return new StateKey(points, decisions, randomDraws, List.copyOf(executedDraws), escaped,
                Collections.unmodifiableMap(fields), Set.copyOf(unknownFields),
                List.copyOf(repeatedConditions), opaqueTrigger, opaqueRandom);
    }

    private static List<Object> stateValues(Object[] values) {
        return Arrays.stream(values).map(LootModifierCompiler::valueKey).toList();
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
            case IndexedStack ignored -> value;
            case DeferredIndex ignored -> value;
            case ParameterValue ignored -> value;
            case WorldValue ignored -> value;
            case WorldRead ignored -> value;
            case ReadId ignored -> value;
            case OriginAxis ignored -> value;
            case PositionAxis ignored -> value;
            case TimeComparison ignored -> value;
            case ActorType ignored -> value;
            case WorldBlock ignored -> value;
            case BlockValue ignored -> value;
            case OriginPosition ignored -> value;
            case WorldTime ignored -> value;
            case ActorItem ignored -> value;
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

    private Path path(Operation operation, List<ItemStack> items, List<Draw> draws, @Nullable Item removed,
                      List<ResourceLocation> identityItems, List<IndexedDraw> indexedDraws) {
        double chance = decisions.chance();
        Trigger trigger = opaqueTrigger ? (chance == 1 ? Trigger.WORLD_FACT : Trigger.UPPER_BOUND) : Trigger.INDEPENDENT;
        return new Path(decisions.inputs(), guards(), operation, chance, items, removed,
                decisions.parameters(), decisions.tables(), trigger, PathNotes.DEFAULT, draws, List.of(), identityItems, indexedDraws);
    }

    private Path residual() {
        return path(Operation.UNKNOWN, List.of(), List.of(), null, List.of(), List.of());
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
        Set<ResourceLocation> identityItems = new LinkedHashSet<>();
        List<IndexedDraw> indexed = new ArrayList<>();
        boolean unknownItems = drops.unknownItems;
        for (Object element : drops.items) {
            if (element instanceof IndexedStack(var draw)) {
                indexed.add(draw);
                continue;
            }
            if (element instanceof DefaultStack(var item)) {
                if (escapedInputs.contains(item)) unknownItems = true;
                else identityItems.add(BuiltInRegistries.ITEM.getKey(item));
                continue;
            }
            ItemStack stack = snapshot(element);
            if (stack == null) unknownItems = true;
            else items.add(stack);
        }
        if (drops.removedItem != null) {
            if (!drops.keepsInput || unknownItems || !indexed.isEmpty()) throw Unsupported.INSTANCE;
            return path(Operation.REMOVE_ITEM, items, draws, drops.removedItem, List.copyOf(identityItems), List.of());
        }
        if (unknownItems) {
            if (!draws.isEmpty() || !indexed.isEmpty()) throw Unsupported.INSTANCE;
            return path(drops.keepsInput ? Operation.UNKNOWN_APPEND : Operation.UNKNOWN_REPLACE,
                    items, List.of(), null, List.copyOf(identityItems), List.of());
        }
        if (drops.keepsInput && draws.isEmpty() && items.isEmpty() && identityItems.isEmpty() && indexed.isEmpty()) return null;
        if (!indexed.isEmpty() && (!draws.isEmpty() || opaqueRandom)) throw Unsupported.INSTANCE;
        Operation operation = drops.keepsInput ? (draws.isEmpty() ? Operation.APPEND : Operation.APPEND_RAW_TABLE) : Operation.REPLACE;
        return path(operation, items, draws, null, List.copyOf(identityItems), indexed);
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
                    && (candidate.access & (Opcodes.ACC_SYNCHRONIZED | Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) == 0) {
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
        if (frame.protectedInstructions.contains(instruction) && !modeledInExceptionRegion(opcode))
            throw Unsupported.INSTANCE;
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
                    case OriginAxis axis when opcode == Opcodes.D2I -> new PositionAxis(axis.axis(), true);
                    case Integer number when opcode == Opcodes.I2D -> number.doubleValue();
                    case null, default -> opcode == Opcodes.I2D ? UnknownValue.WIDE : UnknownValue.SCALAR;
                });
            }
            case Opcodes.IADD, Opcodes.ISUB, Opcodes.IMUL, Opcodes.IDIV, Opcodes.IREM -> transferInteger(stack, opcode);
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
                    work.wheels.add(draw);
                    stack.add(new ScaledDraw(draw, scale, List.of()));
                } else if (opcode == Opcodes.DSUB && right instanceof Double weight && Double.isFinite(weight)
                        && weight > 0 && left instanceof ScaledDraw(var draw, var scale, var prior)) {
                    work.spendWeight(prior.size() + 1L);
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
                String type = ((TypeInsnNode) instruction).desc;
                if (type.equals(Type.getInternalName(BlockPos.class))) {
                    stack.add(new UninitializedPosition());
                    break;
                }
                if (mode == AnalysisMode.READ_ONLY_CALLBACK) throw Unsupported.INSTANCE;
                if (type.equals(LIST) || type.equals(ARRAY_LIST)) stack.add(new DropList(type, false));
                else if (type.equals(ITEM_STACK)) stack.add(new StackObject());
                else if (type.equals(JAVA_RANDOM)) stack.add(new SeededRandom());
                else if (mode == AnalysisMode.MODIFIER) stack.add(UnknownValue.FRESH);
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
            case Opcodes.GETSTATIC, Opcodes.GETFIELD -> {
                var field = (FieldInsnNode) instruction;
                Object receiver = opcode == Opcodes.GETSTATIC ? null : stack.removeLast();
                if (!fieldValues.isEmpty() || !unknownFields.isEmpty()) {
                    Field member = resolveField(owner, field);
                    var address = new FieldAddress(member, new IdentityValue(receiver));
                    if (fieldValues.containsKey(address) && !escapedInputs.contains(receiver)) {
                        stack.add(fieldValues.get(address));
                        break;
                    }
                    if (unknownFields.contains(member)) {
                        stack.add(unknown(Type.getType(field.desc)));
                        break;
                    }
                }
                if (opcode == Opcodes.GETSTATIC) {
                    stack.add(platformConstant(owner, field));
                    break;
                }
                if (receiver instanceof ParameterValue parameter && parameter.id() == LootContextParams.ORIGIN
                        && field.owner.equals(Type.getInternalName(Vec3.class)) && field.desc.equals("D")) {
                    stack.add(new OriginAxis(axis(field.name)));
                    break;
                }
                try {
                    stack.add(readField(field, receiver));
                } catch (Unsupported failure) {
                    if (mode != AnalysisMode.MODIFIER || protectedValue(receiver)) throw failure;
                    stack.add(unknown(Type.getType(field.desc)));
                }
            }
            case Opcodes.PUTSTATIC, Opcodes.PUTFIELD -> {
                var field = (FieldInsnNode) instruction;
                Object value = stack.removeLast();
                Object receiver = opcode == Opcodes.PUTSTATIC ? null : stack.removeLast();
                writeField(owner, field, receiver, value);
            }
            case Opcodes.INVOKEDYNAMIC -> transferDynamic(frame, (InvokeDynamicInsnNode) instruction);
            case Opcodes.INVOKEINTERFACE, Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC ->
                    transferInvocation(frame, (MethodInsnNode) instruction);
            case Opcodes.DCMPG, Opcodes.DCMPL, Opcodes.FCMPG, Opcodes.FCMPL -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                stack.add(opaque(left) || opaque(right) ? UnknownValue.SCALAR : compareNumbers(left, right, opcode));
            }
            case Opcodes.LREM -> {
                Object modulus = stack.removeLast();
                Object value = stack.removeLast();
                if (value instanceof Long number && modulus instanceof Long period && period != 0) stack.add(number % period);
                else if (value instanceof WorldTime(var world, long current) && current == 0 && modulus instanceof Long period
                        && period > 0 && period <= Integer.MAX_VALUE) stack.add(new WorldTime(world, period));
                else stack.add(UnknownValue.WIDE);
            }
            case Opcodes.LCMP -> {
                Object right = stack.removeLast();
                Object left = stack.removeLast();
                if (left instanceof Long first && right instanceof Long second) stack.add(Long.compare(first, second));
                else if (left instanceof WorldTime time && right instanceof Long threshold) stack.add(new TimeComparison(time, threshold, false));
                else if (right instanceof WorldTime time && left instanceof Long threshold) stack.add(new TimeComparison(time, threshold, true));
                else if (opaque(left) || opaque(right)) stack.add(UnknownValue.SCALAR);
                else throw Unsupported.INSTANCE;
            }
            case Opcodes.ARRAYLENGTH, Opcodes.AALOAD, Opcodes.IALOAD, Opcodes.LALOAD, Opcodes.FALOAD,
                 Opcodes.DALOAD, Opcodes.BALOAD, Opcodes.CALOAD, Opcodes.SALOAD ->
                    transferArrayOperation(frame, instruction);
            case Opcodes.IINC -> {
                var increment = (IincInsnNode) instruction;
                Object value = locals[increment.var];
                locals[increment.var] = value instanceof Integer integer ? integer + increment.incr : UnknownValue.SCALAR;
            }
            case Opcodes.TABLESWITCH, Opcodes.LOOKUPSWITCH -> transferSwitch(frame, instruction);
            case Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPGE, Opcodes.IF_ICMPLT,
                 Opcodes.IF_ICMPGT, Opcodes.IF_ICMPLE, Opcodes.IFNULL, Opcodes.IFNONNULL,
                 Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE, Opcodes.IFEQ, Opcodes.IFNE, Opcodes.IFGE,
                 Opcodes.IFLT, Opcodes.IFLE, Opcodes.IFGT, Opcodes.GOTO, Opcodes.ARETURN,
                 Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN, Opcodes.DRETURN, Opcodes.RETURN ->
                    { return transferControlFlow(frame, instruction); }
            default -> throw Unsupported.INSTANCE;
        }
        return null;
    }

    private static void transferInteger(ArrayList<Object> stack, int opcode) {
        Object right = stack.removeLast();
        Object left = stack.removeLast();
        Integer divisor = integerConstant(right);
        if (opcode == Opcodes.IDIV || opcode == Opcodes.IREM) {
            if (divisor == null) {
                stack.add(UnknownValue.SCALAR);
                throw new InstructionExit("possible integer division by zero", true, true);
            }
            if (divisor == 0) throw new InstructionExit("integer division by zero", false, true);
        }
        Integer operand = integerConstant(left);
        if (operand == null || divisor == null) {
            stack.add(opcode == Opcodes.IMUL && (Integer.valueOf(0).equals(operand) || Integer.valueOf(0).equals(divisor))
                    ? 0 : UnknownValue.SCALAR);
            return;
        }
        stack.add(switch (opcode) {
            case Opcodes.IADD -> operand + divisor;
            case Opcodes.ISUB -> operand - divisor;
            case Opcodes.IMUL -> operand * divisor;
            case Opcodes.IDIV -> operand / divisor;
            default -> operand % divisor;
        });
    }

    private static @Nullable Integer integerConstant(@Nullable Object value) {
        return switch (value) {
            case Integer number -> number;
            case Byte number -> number.intValue();
            case Short number -> number.intValue();
            case Character character -> (int) character;
            case Boolean flag -> flag ? 1 : 0;
            case null, default -> null;
        };
    }

    private static boolean modeledInExceptionRegion(int opcode) {
        return switch (opcode) {
            case -1, Opcodes.NOP, Opcodes.ACONST_NULL,
                 Opcodes.ICONST_M1, Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2,
                 Opcodes.ICONST_3, Opcodes.ICONST_4, Opcodes.ICONST_5, Opcodes.BIPUSH, Opcodes.SIPUSH,
                 Opcodes.ILOAD, Opcodes.ISTORE, Opcodes.ALOAD, Opcodes.ASTORE, Opcodes.IINC,
                 Opcodes.IADD, Opcodes.ISUB, Opcodes.IMUL, Opcodes.IDIV, Opcodes.IREM,
                 Opcodes.GOTO, Opcodes.TABLESWITCH, Opcodes.LOOKUPSWITCH,
                 Opcodes.IFEQ, Opcodes.IFNE, Opcodes.IFGE, Opcodes.IFLT, Opcodes.IFLE, Opcodes.IFGT,
                 Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPGE, Opcodes.IF_ICMPLT,
                 Opcodes.IF_ICMPGT, Opcodes.IF_ICMPLE, Opcodes.IFNULL, Opcodes.IFNONNULL,
                 Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE, Opcodes.ARETURN, Opcodes.IRETURN, Opcodes.RETURN -> true;
            default -> false;
        };
    }

    private static @Nullable LabelNode arithmeticHandler(Frame frame, AbstractInsnNode instruction) {
        int position = frame.method.instructions.indexOf(instruction);
        for (var handler : frame.method.tryCatchBlocks) {
            if (position < frame.method.instructions.indexOf(handler.start)
                    || position >= frame.method.instructions.indexOf(handler.end)) continue;
            for (Class<?> type = ArithmeticException.class; type != Object.class; type = type.getSuperclass()) {
                if (handler.type == null || handler.type.equals(Type.getInternalName(type))) return handler.handler;
            }
        }
        return null;
    }

    private void transferSwitch(Frame frame, AbstractInsnNode instruction) {
        Object selector = frame.stack.removeLast();
        if (selector instanceof DeferredIndex index) {
            frame.next = randomSwitch(index, instruction);
            return;
        }
        Integer exact = integerConstant(selector);
        var targets = new LinkedHashSet<LabelNode>();
        LabelNode fallback;
        if (instruction instanceof TableSwitchInsnNode table) {
            if (exact != null) {
                frame.next = exact >= table.min && exact <= table.max ? table.labels.get(exact - table.min) : table.dflt;
                return;
            }
            fallback = table.dflt;
            targets.addAll(table.labels);
            targets.add(fallback);
        } else {
            var lookup = (LookupSwitchInsnNode) instruction;
            fallback = lookup.dflt;
            if (exact != null) {
                int index = Collections.binarySearch(lookup.keys, exact);
                frame.next = index >= 0 ? lookup.labels.get(index) : fallback;
                return;
            }
            targets.addAll(lookup.labels);
            targets.add(fallback);
        }
        if (targets.size() > 1) throw new SwitchBranches(List.copyOf(targets));
        frame.next = targets.getFirst();
    }

    private LabelNode randomSwitch(DeferredIndex index, AbstractInsnNode instruction) {
        var draw = index.draw();
        var ranks = indexRange(index);
        var regions = new ArrayList<SwitchRegion>();
        if (instruction instanceof TableSwitchInsnNode table) {
            long start = Math.clamp(table.min, ranks.start(), ranks.end());
            long end = Math.clamp(table.max + 1L, start, ranks.end());
            appendSwitchRegion(regions, table.dflt, ranks.start(), start);
            for (long rank = start; rank < end; rank++)
                appendSwitchRegion(regions, table.labels.get((int) (rank - table.min)), rank, rank + 1);
            appendSwitchRegion(regions, table.dflt, end, ranks.end());
        } else {
            var lookup = (LookupSwitchInsnNode) instruction;
            int slot = Collections.binarySearch(lookup.keys, (int) ranks.start());
            if (slot < 0) slot = -slot - 1;
            long start = ranks.start();
            for (; slot < lookup.keys.size(); slot++) {
                long rank = lookup.keys.get(slot);
                if (rank >= ranks.end()) break;
                appendSwitchRegion(regions, lookup.dflt, start, rank);
                appendSwitchRegion(regions, lookup.labels.get(slot), rank, rank + 1);
                start = rank + 1;
            }
            appendSwitchRegion(regions, lookup.dflt, start, ranks.end());
        }
        if (regions.size() == 1) return regions.getFirst().target();
        work.wheels.add(draw);
        throw new ObserveRandom(draw, regions.stream().map(SwitchRegion::ranks).toList());
    }

    private static void appendSwitchRegion(List<SwitchRegion> regions, LabelNode target, long start, long end) {
        if (start == end) return;
        if (!regions.isEmpty() && regions.getLast().target() == target) {
            var previous = regions.removeLast();
            start = previous.ranks().start();
        }
        regions.add(new SwitchRegion(target, new RandomRange(start, end)));
    }

    private RandomRange indexRange(DeferredIndex index) {
        return decisions.random().getOrDefault(index.draw(), new RandomRange(0, index.bound()));
    }

    private void transferDynamic(Frame frame, InvokeDynamicInsnNode dynamic) {
        if (dynamic.bsm.getTag() != Opcodes.H_INVOKESTATIC || !dynamic.bsm.getOwner().equals(METAFACTORY)
                || !dynamic.bsm.getName().equals("metafactory")
                || !(dynamic.bsmArgs[1] instanceof Handle target)) throw Unsupported.INSTANCE;
        frame.stack.add(new Callback(target, arguments(frame.stack, Type.getArgumentTypes(dynamic.desc).length)));
    }

    private void transferInvocation(Frame frame, MethodInsnNode call) throws ReflectiveOperationException {
        ArrayList<Object> stack = frame.stack;
        Object[] values = arguments(stack, Type.getArgumentTypes(call.desc).length);
        Object receiver = call.getOpcode() == Opcodes.INVOKESTATIC ? null : stack.removeLast();
        if (receiver instanceof UninitializedPosition && call.owner.equals(Type.getInternalName(BlockPos.class))
                && call.name.equals("<init>") && call.desc.equals("(III)V")) {
            var position = axisPosition(values);
            stack.replaceAll(value -> value == receiver ? position : value);
            for (int index = 0; index < frame.locals.length; index++) {
                if (frame.locals[index] == receiver) frame.locals[index] = position;
            }
            return;
        }
        Object value;
        try {
            value = invoke(frame.owner, call, receiver, values);
        } catch (Unsupported | ReflectiveOperationException | LinkageError | LootModifierCode.Unavailable failure) {
            if (mode != AnalysisMode.MODIFIER) throw failure;
            value = opaqueCall(call, receiver, values);
        }
        Type returnType = Type.getReturnType(call.desc);
        if (value instanceof Call(var targetOwner, var targetMethod, var targetArguments)) {
            enter(targetOwner, targetMethod, targetArguments);
        } else if (returnType.getSort() != Type.VOID) {
            stack.add(value);
        }
    }

    private void transferArrayOperation(Frame frame, AbstractInsnNode instruction) throws NoSuchMethodException {
        ArrayList<Object> stack = frame.stack;
        if (instruction.getOpcode() == Opcodes.ARRAYLENGTH) {
            Object value = stack.removeLast();
            if (value != null && value.getClass().isArray() && !escapedInputs.contains(value))
                stack.add(Array.getLength(value));
            else if (opaque(value)) stack.add(UnknownValue.SCALAR);
            else throw Unsupported.INSTANCE;
            return;
        }
        Object index = stack.removeLast();
        Object array = stack.removeLast();
        if (opaque(array) && mode == AnalysisMode.MODIFIER) {
            stack.add(switch (instruction.getOpcode()) {
                case Opcodes.AALOAD -> UnknownValue.REFERENCE;
                case Opcodes.LALOAD, Opcodes.DALOAD -> UnknownValue.WIDE;
                default -> UnknownValue.SCALAR;
            });
            return;
        }
        if (array == null || !array.getClass().isArray() || escapedInputs.contains(array)
                || Array.getLength(array) > MAX_INSTRUCTIONS) throw Unsupported.INSTANCE;
        Object frozen = inputs.array(array);
        if (index instanceof DeferredIndex deferred && frozen instanceof Object[] values) {
            stack.add(indexedItem(deferred, Arrays.asList(values)));
            return;
        }
        int slot = integer(index);
        if (slot < 0 || slot >= Array.getLength(frozen)) throw Unsupported.INSTANCE;
        Object value = Array.get(frozen, slot);
        stack.add(switch (value) {
            case Byte number -> number.intValue();
            case Short number -> number.intValue();
            case Character character -> (int) character;
            case null, default -> value;
        });
    }

    private @Nullable Object transferControlFlow(Frame frame, AbstractInsnNode instruction) {
        ArrayList<Object> stack = frame.stack;
        Object[] locals = frame.locals;
        int opcode = instruction.getOpcode();
        if (opcode == Opcodes.IF_ICMPEQ || opcode == Opcodes.IF_ICMPNE || opcode == Opcodes.IF_ICMPGE
                || opcode == Opcodes.IF_ICMPLT || opcode == Opcodes.IF_ICMPGT || opcode == Opcodes.IF_ICMPLE) {
            Object right = stack.removeLast();
            Object left = stack.removeLast();
            var target = ((JumpInsnNode) instruction).label;
            if (opaque(left) || opaque(right)) throw new OpaqueBranch(target);
            int branch = opcode - Opcodes.IF_ICMPEQ + Opcodes.IFEQ;
            if (left instanceof BlockValue && right instanceof Integer
                    || right instanceof BlockValue && left instanceof Integer) {
                var state = left instanceof BlockValue block ? block : (BlockValue) right;
                int constant = integer(left instanceof BlockValue ? right : left);
                if (branch != Opcodes.IFEQ && branch != Opcodes.IFNE) throw Unsupported.INSTANCE;
                if (observesBlockValue(state, Integer.toString(constant)) == (branch == Opcodes.IFEQ)) frame.next = target;
            } else if (branchMatches(Integer.compare(integer(left), integer(right)), branch)) {
                frame.next = target;
            }
            return null;
        }
        if (opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL) {
            Object value = stack.removeLast();
            var target = ((JumpInsnNode) instruction).label;
            boolean present = switch (value) {
                case UnknownValue.REFERENCE -> throw new OpaqueBranch(target);
                case ParameterValue parameter -> observesParameter(parameter.id(), null);
                case null -> false;
                default -> true;
            };
            if (present == (opcode == Opcodes.IFNONNULL)) frame.next = target;
            return null;
        }
        if (opcode == Opcodes.IF_ACMPEQ || opcode == Opcodes.IF_ACMPNE) {
            Object right = stack.removeLast();
            Object left = stack.removeLast();
            var target = ((JumpInsnNode) instruction).label;
            if (opaque(left) || opaque(right) || left instanceof ParameterValue || right instanceof ParameterValue
                    || left instanceof Symbol || right instanceof Symbol) {
                throw new OpaqueBranch(target);
            }
            Boolean observed = contextualEquality(left, right);
            if (observed == null) observed = contextualEquality(right, left);
            if ((observed == null ? left == right : observed) == (opcode == Opcodes.IF_ACMPEQ)) frame.next = target;
            return null;
        }
        if (opcode == Opcodes.IFEQ || opcode == Opcodes.IFNE || opcode == Opcodes.IFGE || opcode == Opcodes.IFLT
                || opcode == Opcodes.IFLE || opcode == Opcodes.IFGT) {
            Object value = stack.removeLast();
            var target = ((JumpInsnNode) instruction).label;
            boolean jump;
            if (value instanceof WorldTest(var condition)) {
                jump = branchMatches(observesCondition(condition) ? 1 : 0, opcode);
            } else if (value instanceof BlockValue property) {
                if (opcode != Opcodes.IFEQ && opcode != Opcodes.IFNE) throw Unsupported.INSTANCE;
                boolean matches = observesBlockValue(property, "0");
                jump = (opcode == Opcodes.IFEQ) == matches;
            } else if (value instanceof LootItemCondition condition && (opcode == Opcodes.IFEQ || opcode == Opcodes.IFNE)) {
                if (mode == AnalysisMode.READ_ONLY_CALLBACK) throw Unsupported.INSTANCE;
                jump = opcode == Opcodes.IFNE;
                verifyGuard(jump ? instruction.getNext() : target, locals);
                repeatedConditions.add(condition);
            } else if (value instanceof TimeComparison comparison) {
                jump = timeBranch(comparison, opcode);
            } else if (value instanceof RandomComparison comparison) {
                jump = randomBranch(comparison, opcode);
            } else if (opaque(value) || value == Symbol.REMOVED_ITEMS) {
                throw new OpaqueBranch(target);
            } else {
                jump = branchMatches(value instanceof Boolean bool ? (bool ? 1 : 0) : integer(value), opcode);
            }
            if (jump) frame.next = target;
            return null;
        }
        if (opcode == Opcodes.GOTO) {
            frame.next = ((JumpInsnNode) instruction).label;
            return null;
        }
        if (opcode == Opcodes.RETURN) return new Returned(null);
        return new Returned(stack.removeLast());
    }

    private boolean insideOpaqueLoop() {
        return frames.stream().anyMatch(frame -> frame.opaqueLoops.stream()
                .anyMatch(loop -> loop.contains(frame.method, frame.next)));
    }

    private static List<Loop> backEdges(MethodNode method) {
        var loops = new ArrayList<Loop>();
        for (var instruction : method.instructions) {
            if (instruction instanceof JumpInsnNode jump
                    && method.instructions.indexOf(jump.label) < method.instructions.indexOf(instruction)) {
                loops.add(new Loop(jump.label, instruction));
            }
        }
        return List.copyOf(loops);
    }

    private record Loop(LabelNode head, AbstractInsnNode backEdge) {
        boolean contains(MethodNode method, @Nullable AbstractInsnNode instruction) {
            if (instruction == null) return false;
            int index = method.instructions.indexOf(instruction);
            return index >= method.instructions.indexOf(head) && index <= method.instructions.indexOf(backEdge);
        }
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
            case IndexedStack ignored -> true;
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
        for (var entry : fieldValues.entrySet()) {
            Object value = entry.getValue();
            if (protectedValue(value)) throw Unsupported.INSTANCE;
            opaqueRandom |= accessesRandom(value);
            unknownFields.add(entry.getKey().member());
        }
        fieldValues.clear();
        forgetMutations(receiver);
        for (Object argument : arguments) forgetMutations(argument);
        opaqueRandom |= accessesRandom(receiver) || Arrays.stream(arguments).anyMatch(LootModifierCompiler::accessesRandom);
        if (opaque(receiver) && call.name.equals("hasNext") && call.desc.equals("()Z")) {
            var frame = frames.getLast();
            for (var loop : work.loops.computeIfAbsent(frame.method, LootModifierCompiler::backEdges)) {
                if (loop.contains(frame.method, call)) frame.opaqueLoops.add(loop);
            }
        }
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

    private boolean observesCondition(LootItemCondition condition) {
        var identity = conditionIdentity(condition);
        Boolean value = decisions.locations().get(identity);
        if (value == null) throw new ObserveLocation(identity);
        return value;
    }

    private ConditionIdentity conditionIdentity(LootItemCondition condition) {
        if (server == null) throw Unsupported.INSTANCE;
        return work.identities.computeIfAbsent(condition, value -> {
            var identity = ConditionIdentity.ofRaw(value, RegistryOps.create(JsonOps.INSTANCE, server.registryAccess()));
            if (!identity.semantic()) throw Unsupported.INSTANCE;
            work.conditions.putIfAbsent(identity, value);
            return identity;
        });
    }

    private List<LootItemCondition> guards() {
        var gates = new ArrayList<>(repeatedConditions);
        decisions.locations().forEach((identity, matches) -> {
            var guard = work.conditions.get(identity);
            gates.add(matches ? guard : new InvertedLootItemCondition(guard));
        });
        return gates;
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
            return LoadedLootLocation.structurePieceCondition(List.of(holder));
        }
        if (parameters[1].equals(Type.getType(TagKey.class))
                && argument instanceof TagKey<?>(ResourceKey<?> registryKey, ResourceLocation location)
                && registryKey.equals(Registries.STRUCTURE)) {
            var tag = TagKey.create(Registries.STRUCTURE, location);
            var holders = registry.getTag(tag).orElseThrow(() -> Unsupported.INSTANCE);
            return LoadedLootLocation.structurePieceCondition(holders.stream().toList());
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
            return LoadedLootLocation.structurePieceCondition(resolved);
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
                case IndexedStack ignored -> name.equals(ITEM_STACK);
                case IndexedItem ignored -> name.equals(Type.getInternalName(Item.class));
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

    private Object compareNumbers(Object left, Object right, int opcode) {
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

    private RandomComparison randomComparison(Object sample, double threshold, boolean reversed) {
        if (sample instanceof ScaledDraw draw) {
            long rankSteps = 1L + Long.numberOfTrailingZeros(draw.draw().steps());
            work.spendWeight(2 * rankSteps * (draw.weights().size() + 1L));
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

    private void writeField(Class<?> owner, FieldInsnNode field, @Nullable Object receiver, @Nullable Object value)
            throws ClassNotFoundException, NoSuchFieldException {
        if (mode != AnalysisMode.MODIFIER) throw Unsupported.INSTANCE;
        Field member = resolveField(owner, field);
        if (field.getOpcode() == Opcodes.PUTSTATIC) {
            Class<?> declaring = member.getDeclaringClass();
            if (initializedType == null || !(declaring.isAssignableFrom(initializedType)
                    || LootStaticReads.readable(owner, declaring))) throw Unsupported.INSTANCE;
        } else {
            if (receiver == null) throw new InstructionExit("field write on a null receiver", false, false);
            if (protectedValue(receiver)) throw Unsupported.INSTANCE;
            if (opaque(receiver) || receiver instanceof ParameterValue || receiver instanceof Symbol) {
                if (protectedValue(value) || accessesRandom(value)) throw Unsupported.INSTANCE;
                fieldValues.keySet().removeIf(address -> address.member().equals(member));
                unknownFields.add(member);
                if (receiver == UnknownValue.REFERENCE || receiver instanceof ParameterValue)
                    throw new InstructionExit("field write on a possibly null receiver", true, false);
                return;
            }
        }
        Integer integer = integerConstant(value);
        Object stored = integer == null ? value : switch (Type.getType(field.desc).getSort()) {
            case Type.BOOLEAN -> integer & 1;
            case Type.BYTE -> (int) (byte) integer.intValue();
            case Type.SHORT -> (int) (short) integer.intValue();
            case Type.CHAR -> (int) (char) integer.intValue();
            default -> value;
        };
        fieldValues.put(new FieldAddress(member, new IdentityValue(receiver)), stored);
    }

    private static Field resolveField(Class<?> owner, FieldInsnNode field)
            throws ClassNotFoundException, NoSuchFieldException {
        var member = findField(resolveType(owner, field.owner), field);
        if (member == null) throw new NoSuchFieldException(field.owner + "." + field.name);
        return member;
    }

    private static @Nullable Field findField(@Nullable Class<?> owner, FieldInsnNode field) {
        if (owner == null) return null;
        for (var member : owner.getDeclaredFields()) {
            if (member.getName().equals(field.name) && Type.getDescriptor(member.getType()).equals(field.desc)) return member;
        }
        for (var parent : owner.getInterfaces()) {
            Field member = findField(parent, field);
            if (member != null) return member;
        }
        return findField(owner.getSuperclass(), field);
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
        for (Class<?> ownerType : CONSTANT_OWNERS) {
            if (!field.owner.equals(Type.getInternalName(ownerType))) continue;
            var constant = ownerType.getField(field.name);
            if (Modifier.isFinal(constant.getModifiers()) && Modifier.isStatic(constant.getModifiers())
                    && Type.getDescriptor(constant.getType()).equals(field.desc)) return constant.get(null);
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
        if (mode == AnalysisMode.CONDITION) {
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
        if (initializedType != null && mode != AnalysisMode.READ_ONLY_CALLBACK) {
            Class<?> declaring = resolveType(owner, field.owner);
            if (declaring.isAssignableFrom(initializedType) || LootStaticReads.readable(owner, declaring)) {
                var member = declaring.getDeclaredField(field.name);
                if (Modifier.isStatic(member.getModifiers()) && field.desc.equals(Type.getDescriptor(member.getType()))
                        && member.trySetAccessible()) return inputs.read(member, null);
            }
        }
        if (mode == AnalysisMode.MODIFIER) return unknown(Type.getType(field.desc));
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
        if (mode == AnalysisMode.CONDITION) return conditionCall(call, receiver, args);
        if (mode == AnalysisMode.READ_ONLY_CALLBACK && (protectedValue(receiver) || accessesRandom(receiver)
                || Arrays.stream(args).anyMatch(value -> protectedValue(value) || accessesRandom(value)))) {
            throw Unsupported.INSTANCE;
        }
        if (call.owner.equals(ITEM_STACK) && receiver == Symbol.INPUT_STACK
                && signature.equals("is(" + Type.getDescriptor(Item.class) + ")Z") && args[0] instanceof Item item) {
            return new InputTest(item, true);
        }
        Object streamResult = invokeStream(owner, call, signature, receiver, args);
        if (streamResult != null) return streamResult;
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getRandom()" + Type.getDescriptor(RandomSource.class))) return Symbol.RANDOM;
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getQueriedLootTableId()" + Type.getDescriptor(ResourceLocation.class)))
            return Symbol.QUERIED_TABLE;
        if ((call.owner.equals(LOCATION) && signature.equals("equals(Ljava/lang/Object;)Z"))
                || (call.owner.equals(Type.getInternalName(ResourceKey.class)) && signature.equals("equals(Ljava/lang/Object;)Z"))
                || (call.owner.equals(Type.getInternalName(Objects.class))
                && signature.equals("equals(Ljava/lang/Object;Ljava/lang/Object;)Z"))) {
            Object first = call.getOpcode() == Opcodes.INVOKESTATIC ? args[1] : receiver;
            if (first == Symbol.QUERIED_TABLE && args[0] instanceof ResourceLocation table)
                return observesTable(new TableIds(Set.of(table)));
            if (args[0] == Symbol.QUERIED_TABLE && first instanceof ResourceLocation table)
                return observesTable(new TableIds(Set.of(table)));
            if (first instanceof ResourceLocation id && args[0] instanceof ResourceLocation other) return id.equals(other);
            Boolean compared = contextualEquality(first, args[0]);
            if (compared == null) compared = contextualEquality(args[0], first);
            if (compared != null) return compared;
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
        if (call.owner.equals(Type.getInternalName(Pattern.class)) && receiver instanceof Pattern pattern
                && signature.equals("matcher(Ljava/lang/CharSequence;)" + Type.getDescriptor(Matcher.class))) {
            return new PatternInput(pattern, args[0]);
        }
        if (call.owner.equals(Type.getInternalName(Matcher.class)) && receiver instanceof PatternInput(var pattern, var subject)
                && signature.equals("matches()Z")) return matches(pattern, subject);
        if (call.owner.equals(Type.getInternalName(String.class)) && signature.equals("equals(Ljava/lang/Object;)Z")) {
            if (receiver instanceof String literal) return matchesText(args[0], literal);
            if (args[0] instanceof String literal) return matchesText(receiver, literal);
        }
        if (call.owner.equals(Type.getInternalName(String.class)) && receiver == Symbol.QUERIED_PATH
                && signature.equals("startsWith(Ljava/lang/String;)Z") && args[0] instanceof String prefix)
            return observesTable(new TablePrefix(prefix));
        if (call.owner.equals(Type.getInternalName(String.class)) && signature.equals("startsWith(Ljava/lang/String;)Z")
                && args[0] instanceof String prefix) {
            if (receiver instanceof String string) return string.startsWith(prefix);
            if (receiver == Symbol.QUERIED_ID) return tableText(receiver, new TextPrefix(prefix), value -> value.startsWith(prefix));
            if (receiver instanceof ReadId(var read, boolean pathOnly))
                return worldText(read, pathOnly, new TextPrefix(prefix), value -> value.startsWith(prefix));
        }
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && args.length == 1 && args[0] instanceof ParameterKey parameter) {
            if (signature.equals("hasParam(" + PARAMETER + ")Z")) return observesParameter(parameter.id(), null);
            if (signature.equals("getParamOrNull(" + PARAMETER + ")Ljava/lang/Object;")
                    || signature.equals("getParam(" + PARAMETER + ")Ljava/lang/Object;")
                    && Boolean.TRUE.equals(knownParameter(parameter.id(), null))) return new ParameterValue(parameter);
        }
        if (call.owner.equals(CONTEXT) && receiver == Symbol.CONTEXT
                && signature.equals("getLevel()" + Type.getDescriptor(ServerLevel.class))) return WorldValue.CONTEXT;
        if (call.owner.equals(Type.getInternalName(ServerLevel.class)) && WorldValue.CONTEXT.equals(receiver)
                && signature.equals("structureManager()" + Type.getDescriptor(StructureManager.class))) return Symbol.STRUCTURE_MANAGER;
        if (call.owner.equals(Type.getInternalName(ServerLevel.class)) && WorldValue.CONTEXT.equals(receiver)
                && signature.equals("registryAccess()" + Type.getDescriptor(RegistryAccess.class))) return Symbol.REGISTRY_ACCESS;
        if (call.owner.equals(Type.getInternalName(RegistryAccess.class)) && receiver == Symbol.REGISTRY_ACCESS
                && signature.equals("registryOrThrow(" + KEY + ")" + Type.getDescriptor(Registry.class))
                && args[0] == Registries.STRUCTURE) return Symbol.STRUCTURE_REGISTRY;
        if (call.owner.equals(Type.getInternalName(Registry.class)) && receiver == Symbol.STRUCTURE_REGISTRY
                && signature.equals("get(" + Type.getDescriptor(ResourceLocation.class) + ")Ljava/lang/Object;")
                && args[0] instanceof ResourceLocation id) {
            return Objects.requireNonNull(server).registryAccess().registryOrThrow(Registries.STRUCTURE).get(id);
        }
        if (call.owner.equals(Type.getInternalName(StructureManager.class)) && receiver == Symbol.STRUCTURE_MANAGER
                && call.name.equals("getStructureWithPieceAt") && args.length == 2 && args[0] instanceof OriginPosition position) {
            return new WorldTest(position.truncate()
                    ? worldCondition(WorldValue.CONTEXT, position, structureCondition(call.desc, args[1]))
                    : structureCondition(call.desc, args[1]));
        }
        if (call.owner.equals(Type.getInternalName(StructureStart.class)) && receiver instanceof WorldTest(var condition)
                && signature.equals("isValid()Z")) return observesCondition(condition);
        Object contextual = contextCall(owner, call, signature, receiver, args);
        if (contextual != null) return contextual;
        if (call.owner.equals(RANDOM) && receiver == Symbol.RANDOM) {
            if (opaqueRandom || insideOpaqueLoop()) return unknown(Type.getReturnType(call.desc));
            switch (signature) {
                case "nextFloat()F" -> { return new RandomDraw(randomDraws++, FLOAT_RANDOM_STEPS); }
                case "nextDouble()D" -> { return new RandomDraw(randomDraws++, DOUBLE_RANDOM_STEPS); }
                case "nextInt(I)I" -> {
                    int bound = integer(args[0]);
                    if (bound <= 0) throw Unsupported.INSTANCE;
                    if (bound > MAX_PATHS) return new DeferredIndex(randomDraws++, bound);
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
        if (call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals(Type.getInternalName(List.class))
                && call.name.equals("of") && Arrays.stream(args).allMatch(value -> value != null && !opaque(value)
                && !protectedValue(value) && !value.getClass().isArray())) {
            return List.of(args);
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
                case "get(I)Ljava/lang/Object;", "getFirst()Ljava/lang/Object;", "getLast()Ljava/lang/Object;" -> {
                    if (!(values instanceof List<?>)) break;
                    var contents = inspectCollection(values);
                    if (args.length == 1 && args[0] instanceof DeferredIndex index) return indexedItem(index, contents);
                    int index = switch (call.name) {
                        case "getFirst" -> 0;
                        case "getLast" -> contents.size() - 1;
                        default -> integer(args[0]);
                    };
                    if (index < 0 || index >= contents.size()) throw Unsupported.INSTANCE;
                    return contents.get(index);
                }
                case "iterator()Ljava/util/Iterator;" -> {
                    return new ItemIterator(new Object(), values, inspectSequence(values), 0);
                }
                case "stream()Ljava/util/stream/Stream;" -> { return new ValueStream(values, inspectSequence(values)); }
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
        if (receiver instanceof IndexedItem(var draw) && signature.equals("getDefaultInstance()" + Type.getDescriptor(ItemStack.class))
                && Item.class.isAssignableFrom(resolveType(owner, call.owner))) return new IndexedStack(draw);
        if (receiver instanceof Item item && signature.equals("getDefaultInstance()" + Type.getDescriptor(ItemStack.class))
                && Item.class.isAssignableFrom(resolveType(owner, call.owner))
                && defaultItem(item)) {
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
                    boolean stack = element instanceof StackObject || element instanceof ItemStack || element instanceof DefaultStack
                            || element instanceof IndexedStack;
                    if (!drops.type.equals(ARRAY_LIST) && !stack && !opaque(element))
                        throw Unsupported.INSTANCE;
                    if (drops.type.equals(ARRAY_LIST) && !stack && protectedValue(element))
                        throw Unsupported.INSTANCE;
                    drops.items.add(element);
                    yield true;
                }
                case "addAll(Ljava/util/Collection;)Z", ADD_ALL_OBJECT_LIST -> addAll(drops, args[0]);
                case "get(I)Ljava/lang/Object;", "getFirst()Ljava/lang/Object;", "getLast()Ljava/lang/Object;" -> {
                    if (call.name.equals("get") && args[0] instanceof DeferredIndex index)
                        yield indexedItem(index, localValues(drops));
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
                    if (!(args[0] instanceof Callback callback) || !drops.draws.isEmpty() || drops.unknownItems)
                        throw Unsupported.INSTANCE;
                    Item item = stackPredicate(owner, callback).item();
                    if (drops.removedItem != null && drops.removedItem != item) throw Unsupported.INSTANCE;
                    boolean removed = drops.items.removeIf(element -> {
                        if (element instanceof DefaultStack(var identity)) return identity == item;
                        ItemStack stack = snapshot(element);
                        if (stack == null) throw Unsupported.INSTANCE;
                        return stack.is(item);
                    });
                    if (!drops.keepsInput || drops.removedItem == item) yield removed;
                    drops.removedItem = item;
                    yield removed ? Boolean.TRUE : Symbol.REMOVED_ITEMS;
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

    private @Nullable Object invokeStream(Class<?> owner, MethodInsnNode call, String signature,
                                          Object receiver, Object[] args) throws ReflectiveOperationException {
        if (receiver instanceof DropStream(var drops) && call.owner.equals(Type.getInternalName(Stream.class))
                && call.desc.equals("(Ljava/util/function/Predicate;)Z")
                && (call.name.equals("anyMatch") || call.name.equals("noneMatch")) && args[0] instanceof Callback callback) {
            InputTest test = stackPredicate(owner, callback);
            if (!drops.draws.isEmpty() || drops.unknownItems) throw Unsupported.INSTANCE;
            boolean unresolved = false;
            for (Object element : drops.items) {
                if (element instanceof DefaultStack(var item)) {
                    if (item == test.item()) return call.name.equals("anyMatch");
                    continue;
                }
                var stack = snapshot(element);
                if (stack == null) unresolved = true;
                else if (test.observes(stack)) return call.name.equals("anyMatch");
            }
            boolean found = drops.keepsInput && drops.removedItem != test.item() && observesInput(test);
            if (!found && unresolved) return UnknownValue.SCALAR;
            return found == call.name.equals("anyMatch");
        }
        if (receiver instanceof ValueStream(var source, var values)) {
            if (escapedInputs.contains(source)) throw Unsupported.INSTANCE;
            if (call.owner.equals(Type.getInternalName(Stream.class))
                    && call.desc.equals("(" + Type.getDescriptor(Predicate.class) + ")Z")
                    && args[0] instanceof Callback callback
                    && (call.name.equals("anyMatch") || call.name.equals("noneMatch") || call.name.equals("allMatch"))) {
                boolean all = call.name.equals("allMatch");
                for (Object element : values) {
                    if (truth(readCallback(owner, callback, element)) != all) return call.name.equals("anyMatch");
                }
                return !call.name.equals("anyMatch");
            }
            if (call.owner.equals(Type.getInternalName(Stream.class)) && signature.equals("filter(" + Type.getDescriptor(Predicate.class)
                    + ")" + Type.getDescriptor(Stream.class)) && args[0] instanceof Callback callback) {
                var matches = new ArrayList<>();
                for (Object element : values) {
                    if (truth(readCallback(owner, callback, element))) matches.add(element);
                }
                return new ValueStream(source, matches);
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
        return null;
    }

    private @Nullable Boolean contextualEquality(@Nullable Object first, @Nullable Object second) {
        if (first instanceof BlockValue value && second instanceof StringRepresentable token)
            return observesBlockValue(value, token.getSerializedName());
        if (first instanceof ActorType(var target) && second instanceof EntityType<?> type)
            return observesCondition(entityCondition(target, EntityPredicate.Builder.entity().of(type)));
        if (first instanceof WorldRead read && second instanceof ResourceKey<?> key
                && key.isFor(read.biome() ? Registries.BIOME : Registries.DIMENSION))
            return observesWorldIds(read, Set.of(key.location()));
        if (first instanceof ReadId(var read, boolean pathOnly) && !pathOnly && second instanceof ResourceLocation id)
            return observesWorldIds(read, Set.of(id));
        return null;
    }

    private @Nullable Object contextCall(Class<?> owner, MethodInsnNode call, String signature,
                                         @Nullable Object receiver, Object[] args) throws ClassNotFoundException {
        if (call.owner.equals(Type.getInternalName(Vec3.class)) && receiver instanceof ParameterValue parameter
                && parameter.id() == LootContextParams.ORIGIN && call.desc.equals("()D")
                && (call.name.equals("x") || call.name.equals("y") || call.name.equals("z"))) {
            return new OriginAxis(axis(call.name));
        }
        if (call.owner.equals(Type.getInternalName(Mth.class)) && signature.equals("floor(D)I")
                && args[0] instanceof OriginAxis(int axis)) return new PositionAxis(axis, false);
        if (call.owner.equals(Type.getInternalName(BlockPos.class)) && call.name.equals("containing")) {
            if (signature.equals("containing(" + Type.getDescriptor(Position.class) + ")" + Type.getDescriptor(BlockPos.class))
                    && args[0] instanceof ParameterValue parameter && parameter.id() == LootContextParams.ORIGIN)
                return new OriginPosition(false);
            if (signature.equals("containing(DDD)" + Type.getDescriptor(BlockPos.class))
                    && new OriginAxis(0).equals(args[0]) && new OriginAxis(1).equals(args[1]) && new OriginAxis(2).equals(args[2]))
                return new OriginPosition(false);
        }
        if (receiver instanceof ParameterValue parameter && Entity.class.isAssignableFrom(parameter.key().type())) {
            var target = actor(parameter);
            if (target != null) {
                if (signature.equals("level()" + Type.getDescriptor(Level.class))
                        || signature.equals("serverLevel()" + Type.getDescriptor(ServerLevel.class)))
                    return new WorldValue(Optional.of(target));
                if (signature.equals("getType()" + Type.getDescriptor(EntityType.class))) return new ActorType(target);
                if (LivingEntity.class.isAssignableFrom(resolveType(owner, call.owner))) {
                    if (signature.equals("getItemBySlot(" + Type.getDescriptor(EquipmentSlot.class) + ")" + Type.getDescriptor(ItemStack.class))
                            && args[0] instanceof EquipmentSlot slot) return new ActorItem(target, slot);
                    if (signature.equals("getMainHandItem()" + Type.getDescriptor(ItemStack.class))) return new ActorItem(target, EquipmentSlot.MAINHAND);
                    if (signature.equals("getOffhandItem()" + Type.getDescriptor(ItemStack.class))) return new ActorItem(target, EquipmentSlot.OFFHAND);
                }
            }
        }
        if (receiver instanceof WorldValue world) {
            if (signature.equals("dimension()" + KEY)) return new WorldRead(world, null);
            if (signature.equals("getBiome(" + Type.getDescriptor(BlockPos.class) + ")" + Type.getDescriptor(Holder.class))
                    && args[0] instanceof OriginPosition position) return new WorldRead(world, position);
            if (signature.equals("getBlockState(" + Type.getDescriptor(BlockPos.class) + ")" + Type.getDescriptor(BlockState.class))
                    && args[0] instanceof OriginPosition position) return new WorldBlock(world, position);
            switch (signature) {
                case "getDayTime()J" -> { return new WorldTime(world, 0); }
                case "isRaining()Z" -> {
                    return observesCondition(worldCondition(world, null, new WeatherCheck(Optional.of(true), Optional.empty())));
                }
                case "isThundering()Z" -> {
                    return observesCondition(worldCondition(world, null, new WeatherCheck(Optional.empty(), Optional.of(true))));
                }
            }
        }
        if (receiver instanceof WorldRead read) {
            if (call.owner.equals(Type.getInternalName(ResourceKey.class))
                    && signature.equals("location()" + Type.getDescriptor(ResourceLocation.class))) return new ReadId(read, false);
            if (read.biome() && call.owner.equals(Type.getInternalName(Holder.class))) {
                if (signature.equals("getRegisteredName()Ljava/lang/String;")) return new ReadId(read, false);
                if (signature.equals("unwrapKey()Ljava/util/Optional;")) return Optional.of(read);
                if (signature.equals("is(" + KEY + ")Z") && args[0] instanceof ResourceKey<?> key
                        && key.isFor(Registries.BIOME)) return observesWorldIds(read, Set.of(key.location()));
                if (signature.equals("is(" + Type.getDescriptor(TagKey.class) + ")Z") && args[0] instanceof TagKey<?> tag
                        && tag.isFor(Registries.BIOME)) {
                    var registry = Objects.requireNonNull(server).registryAccess().registryOrThrow(Registries.BIOME);
                    var ids = registry.getTag(TagKey.create(Registries.BIOME, tag.location())).stream()
                            .flatMap(HolderSet.Named::stream).map(holder -> holder.unwrapKey().orElseThrow().location())
                            .collect(Collectors.toUnmodifiableSet());
                    return observesWorldIds(read, ids);
                }
            }
        }
        if (receiver instanceof ReadId(var read, boolean pathOnly) && call.owner.equals(LOCATION) && !pathOnly) {
            if (signature.equals("toString()Ljava/lang/String;")) return receiver;
            if (signature.equals("getPath()Ljava/lang/String;")) return new ReadId(read, true);
        }
        if (receiver instanceof ActorType(var target) && args.length == 1
                && signature.equals("is(" + Type.getDescriptor(TagKey.class) + ")Z")
                && args[0] instanceof TagKey<?> tag && tag.isFor(Registries.ENTITY_TYPE)) {
            return observesCondition(entityCondition(target, EntityPredicate.Builder.entity()
                    .of(TagKey.create(Registries.ENTITY_TYPE, tag.location()))));
        }
        if (call.owner.equals(ITEM_STACK) && args.length == 1) {
            var predicate = itemPredicate(signature, args[0]);
            if (predicate != null && receiver instanceof ParameterValue parameter && parameter.id() == LootContextParams.TOOL)
                return observesCondition(new MatchTool(Optional.of(predicate.build())));
            if (predicate != null && receiver instanceof ActorItem(var target, var slot)) {
                var equipment = EntityEquipmentPredicate.Builder.equipment();
                switch (slot) {
                    case MAINHAND -> equipment.mainhand(predicate);
                    case OFFHAND -> equipment.offhand(predicate);
                    case HEAD -> equipment.head(predicate);
                    case CHEST -> equipment.chest(predicate);
                    case LEGS -> equipment.legs(predicate);
                    case FEET -> equipment.feet(predicate);
                    case BODY -> equipment.body(predicate);
                }
                return observesCondition(entityCondition(target, EntityPredicate.Builder.entity().equipment(equipment)));
            }
        }
        if ((call.owner.equals(Type.getInternalName(BlockState.class)) || call.owner.equals(Type.getInternalName(BlockStateBase.class)))
                && args.length == 1) {
            if (signature.equals("getValue(" + Type.getDescriptor(Property.class) + ")Ljava/lang/Comparable;")
                    && receiver instanceof WorldBlock block && args[0] instanceof Property<?> property) {
                return new BlockValue(block, property);
            }
            return blockCondition(signature, receiver, args[0]);
        }
        if (receiver instanceof BlockValue property) {
            if (signature.equals("booleanValue()Z")) return observesBlockValue(property, "true");
            if (signature.equals("intValue()I")) return property;
        }
        return null;
    }

    private boolean observesBlockValue(BlockValue value, String expected) {
        var properties = StatePropertiesPredicate.Builder.properties().hasProperty(value.property(), expected);
        var builder = BlockPredicate.Builder.block().setProperties(properties);
        var test = LocationCheck.checkLocation(LocationPredicate.Builder.location().setBlock(builder)).build();
        return observesCondition(worldCondition(value.block().world(), value.block().origin(), test));
    }

    private @Nullable Boolean blockCondition(String signature, @Nullable Object receiver, @Nullable Object argument) {
        if (signature.equals("is(" + Type.getDescriptor(Block.class) + ")Z") && argument instanceof Block block) {
            if (receiver instanceof WorldBlock(var world, var position))
                return observesCondition(worldCondition(world, position, LocationCheck.checkLocation(
                        LocationPredicate.Builder.location().setBlock(BlockPredicate.Builder.block().of(block))).build()));
            if (receiver instanceof ParameterValue parameter && parameter.id() == LootContextParams.BLOCK_STATE)
                return observesCondition(LootItemBlockStatePropertyCondition.hasBlockStateProperties(block).build());
        }
        if (signature.equals("is(" + Type.getDescriptor(TagKey.class) + ")Z") && argument instanceof TagKey<?> tag
                && tag.isFor(Registries.BLOCK)) {
            var blockTag = TagKey.create(Registries.BLOCK, tag.location());
            if (receiver instanceof WorldBlock(var world, var position))
                return observesCondition(worldCondition(world, position, LocationCheck.checkLocation(
                        LocationPredicate.Builder.location().setBlock(BlockPredicate.Builder.block().of(blockTag))).build()));
            if (receiver instanceof ParameterValue parameter && parameter.id() == LootContextParams.BLOCK_STATE) {
                var terms = BuiltInRegistries.BLOCK.getTag(blockTag).stream().flatMap(HolderSet.Named::stream)
                        .sorted(Comparator.comparing(holder -> holder.unwrapKey().orElseThrow().location()))
                        .map(holder -> LootItemBlockStatePropertyCondition.hasBlockStateProperties(holder.value()))
                        .toArray(LootItemCondition.Builder[]::new);
                return terms.length != 0 && observesCondition(AnyOfCondition.anyOf(terms).build());
            }
        }
        return null;
    }

    private static int axis(String name) {
        return switch (name) {
            case "x" -> 0;
            case "y" -> 1;
            case "z" -> 2;
            default -> throw Unsupported.INSTANCE;
        };
    }

    private static OriginPosition axisPosition(Object[] values) {
        if (values[0] instanceof PositionAxis(int x, boolean truncate) && x == 0
                && new PositionAxis(1, truncate).equals(values[1]) && new PositionAxis(2, truncate).equals(values[2]))
            return new OriginPosition(truncate);
        throw Unsupported.INSTANCE;
    }

    private static @Nullable EntityTarget actor(ParameterValue parameter) {
        for (var target : EntityTarget.values()) {
            if (target.getParam() == parameter.id()) return target;
        }
        return null;
    }

    private static LootItemCondition entityCondition(EntityTarget target, EntityPredicate.Builder predicate) {
        return new LootItemEntityPropertyCondition(Optional.of(predicate.build()), target);
    }

    private static @Nullable ItemPredicate.Builder itemPredicate(String signature, @Nullable Object value) {
        if (signature.equals("is(" + Type.getDescriptor(Item.class) + ")Z") && value instanceof Item item)
            return ItemPredicate.Builder.item().of(item);
        if (signature.equals("is(" + Type.getDescriptor(TagKey.class) + ")Z") && value instanceof TagKey<?> tag && tag.isFor(Registries.ITEM))
            return ItemPredicate.Builder.item().of(TagKey.create(Registries.ITEM, tag.location()));
        return null;
    }

    private static LootItemCondition worldCondition(WorldValue world, @Nullable OriginPosition position, LootItemCondition predicate) {
        boolean truncate = position != null && position.truncate();
        return new LootWorldCondition(world.entity(), truncate, predicate);
    }

    private boolean timeBranch(TimeComparison comparison, int opcode) {
        var time = comparison.time();
        if (time.period() == 0) throw Unsupported.INSTANCE;
        long threshold = comparison.threshold();
        int operation = comparison.reversed() ? switch (opcode) {
            case Opcodes.IFLT -> Opcodes.IFGT;
            case Opcodes.IFLE -> Opcodes.IFGE;
            case Opcodes.IFGT -> Opcodes.IFLT;
            case Opcodes.IFGE -> Opcodes.IFLE;
            default -> opcode;
        } : opcode;
        if (threshold < 1 - time.period()) return branchMatches(1, operation);
        if (threshold >= time.period()) return branchMatches(-1, operation);
        int boundary = (int) threshold;
        IntRange range = switch (operation) {
            case Opcodes.IFEQ, Opcodes.IFNE -> IntRange.exact(boundary);
            case Opcodes.IFGE -> IntRange.lowerBound(boundary);
            case Opcodes.IFGT -> IntRange.lowerBound(boundary + 1);
            case Opcodes.IFLE -> IntRange.upperBound(boundary);
            case Opcodes.IFLT -> IntRange.upperBound(boundary - 1);
            default -> throw Unsupported.INSTANCE;
        };
        boolean matches = observesCondition(worldCondition(time.world(), null, new TimeCheck(Optional.of(time.period()), range)));
        return (operation == Opcodes.IFNE) != matches;
    }

    private Set<ResourceLocation> worldDomain(WorldRead read) {
        if (server == null) throw Unsupported.INSTANCE;
        return work.worldDomains.computeIfAbsent(read, key -> key.biome()
                ? Set.copyOf(server.registryAccess().registryOrThrow(Registries.BIOME).keySet())
                : server.levelKeys().stream().map(ResourceKey::location).collect(Collectors.toUnmodifiableSet()));
    }

    private boolean worldText(WorldRead read, boolean pathOnly, Object matcher, Predicate<String> predicate) {
        var matches = work.worldText.computeIfAbsent(new TextMatch(new ReadId(read, pathOnly), matcher), ignored -> {
            var ids = new LinkedHashSet<ResourceLocation>();
            for (var id : worldDomain(read)) {
                work.spendWorld(1);
                String text = pathOnly ? id.getPath() : id.toString();
                if (mayMatchText(matcher, text) && predicate.test(text)) ids.add(id);
            }
            return Set.copyOf(ids);
        });
        return observesWorldIds(read, matches);
    }

    private Map<ConditionIdentity, Boolean> relevantWorldDecisions(WorldRead read) {
        var relevant = new LinkedHashMap<ConditionIdentity, Boolean>();
        for (var tested : work.worldMatches.entrySet()) {
            if (!tested.getKey().read().equals(read)) continue;
            var required = decisions.locations().get(tested.getValue());
            if (required != null) relevant.put(tested.getValue(), required);
        }
        return Map.copyOf(relevant);
    }

    private boolean observesWorldIds(WorldRead read, Set<ResourceLocation> matches) {
        var key = new WorldSet(read, matches);
        var compatible = work.worldRegions.computeIfAbsent(new WorldRegion(read, relevantWorldDecisions(read)), region -> {
            var remaining = new LinkedHashSet<>(worldDomain(read));
            for (var tested : work.worldMatches.entrySet()) {
                if (!tested.getKey().read().equals(read)) continue;
                Boolean required = region.locations().get(tested.getValue());
                if (required != null) {
                    if (required) remaining.retainAll(tested.getKey().ids());
                    else remaining.removeAll(tested.getKey().ids());
                }
            }
            work.spendWorld(remaining.size());
            return Set.copyOf(remaining);
        });
        var sides = work.worldPartitions.computeIfAbsent(new WorldPartition(compatible, matches), partition -> {
            work.spendWorld(partition.domain().size());
            boolean positive = false;
            boolean negative = false;
            for (var id : partition.domain()) {
                if (partition.matched().contains(id)) positive = true;
                else negative = true;
                if (positive && negative) break;
            }
            return new WorldSides(positive, negative);
        });
        if (!sides.inside() || !sides.outside()) return sides.inside();
        var identity = work.worldMatches.computeIfAbsent(key, ignored -> conditionIdentity(worldIdCondition(read, matches)));
        throw new ObserveLocation(identity);
    }

    private LootItemCondition worldIdCondition(WorldRead read, Set<ResourceLocation> ids) {
        if (read.biome()) {
            var registry = Objects.requireNonNull(server).registryAccess().registryOrThrow(Registries.BIOME);
            var holders = ids.stream().sorted().<Holder<Biome>>map(id ->
                    registry.getHolder(ResourceKey.create(Registries.BIOME, id)).orElseThrow()).toList();
            var predicate = LocationPredicate.Builder.location().setBiomes(HolderSet.direct(holders));
            return worldCondition(read.world(), read.origin(), LocationCheck.checkLocation(predicate).build());
        }
        var terms = ids.stream().sorted().map(id -> (LootItemCondition.Builder) () -> worldCondition(read.world(), null,
                LocationCheck.checkLocation(LocationPredicate.Builder.location()
                        .setDimension(ResourceKey.create(Registries.DIMENSION, id))).build()))
                .toArray(LootItemCondition.Builder[]::new);
        return terms.length == 1 ? terms[0].build() : AnyOfCondition.anyOf(terms).build();
    }

    private IndexedItem indexedItem(DeferredIndex index, List<?> choices) throws NoSuchMethodException {
        var range = indexRange(index);
        if (range.end() > choices.size()) throw Unsupported.INSTANCE;
        var ids = new ArrayList<ResourceLocation>((int) (range.end() - range.start()));
        for (int slot = (int) range.start(); slot < range.end(); slot++) {
            if (!(choices.get(slot) instanceof Item item) || escapedInputs.contains(item) || !defaultItem(item))
                throw Unsupported.INSTANCE;
            ids.add(BuiltInRegistries.ITEM.getKey(item));
        }
        return new IndexedItem(new IndexedDraw(index.randomIndex(), ids));
    }

    private static boolean defaultItem(Item item) throws NoSuchMethodException {
        return item != Items.AIR && item.getClass().getMethod("getDefaultInstance").getDeclaringClass() == Item.class
                && item.getClass().getMethod("asItem").getDeclaringClass() == Item.class;
    }

    private List<?> localValues(DropList list) {
        if (list.keepsInput || list.unknownItems || !list.draws.isEmpty() || list.removedItem != null
                || list.items.stream().anyMatch(LootModifierCompiler::protectedValue)) {
            throw Unsupported.INSTANCE;
        }
        work.spendCollection(list.items.size());
        list.observed = true;
        return new ArrayList<>(list.items);
    }

    private @Nullable Object readCallback(Class<?> owner, Callback callback, @Nullable Object element)
            throws ReflectiveOperationException {
        var sandbox = new LootModifierCompiler(server, AnalysisMode.READ_ONLY_CALLBACK, inputs, null, work);
        sandbox.decisions = decisions;
        sandbox.escapedInputs.addAll(escapedInputs);
        sandbox.fieldValues.putAll(fieldValues);
        sandbox.unknownFields.addAll(unknownFields);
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
        while (spendInstruction()) {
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
            } catch (OpaqueBranch | SwitchBranches | InstructionExit branch) {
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
            var contents = inspectSequence(values);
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
        work.spendCollection(values.size());
        return inputs.collection(values, MAX_ANALYSIS_WORK).orElseThrow(() -> Unsupported.INSTANCE);
    }

    private List<?> inspectSequence(Collection<?> values) {
        var contents = inspectCollection(values);
        // 无序集合可以提供成员关系，读取其序列时则无法证明后续产物与当前枚举次序无关。
        if (contents.size() > 1 && !values.spliterator().hasCharacteristics(Spliterator.ORDERED)) {
            throw Unsupported.INSTANCE;
        }
        return contents;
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
        if (!drops.items.isEmpty()) return false;
        if (drops.removedItem != null || drops.unknownItems) throw Unsupported.INSTANCE;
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
        var predicate = new LootModifierCompiler(server, AnalysisMode.MODIFIER, inputs);
        predicate.enter(owner, method(owner, target.getName(), target.getDesc(), staticTarget), values);
        Frame frame = predicate.frames.getLast();
        int remaining = MAX_INSTRUCTIONS;
        for (var instruction = frame.next; instruction != null && remaining-- > 0; instruction = instruction.getNext()) {
            if (instruction instanceof JumpInsnNode || instruction instanceof InvokeDynamicInsnNode
                    || instruction instanceof TableSwitchInsnNode || instruction instanceof LookupSwitchInsnNode
                    || instruction.getOpcode() == Opcodes.IDIV || instruction.getOpcode() == Opcodes.IREM
                    || instruction.getOpcode() == Opcodes.PUTFIELD || instruction.getOpcode() == Opcodes.PUTSTATIC)
                throw Unsupported.INSTANCE;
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

    private boolean matchesText(@Nullable Object subject, String literal) {
        if (subject instanceof ReadId(var read, boolean pathOnly))
            return worldText(read, pathOnly, literal, literal::equals);
        if (subject == Symbol.QUERIED_ID) {
            var id = ResourceLocation.tryParse(literal);
            return id != null && id.toString().equals(literal) && observesTable(new TableIds(Set.of(id)));
        }
        if (subject == Symbol.QUERIED_PATH) return tableText(subject, literal, literal::equals);
        if (opaque(subject)) throw Unsupported.INSTANCE;
        return literal.equals(subject);
    }

    private boolean matches(Pattern pattern, @Nullable Object subject) {
        try {
            if (subject instanceof String value) return BoundedLootPattern.matches(pattern, value);
            var key = new PatternKey(pattern.pattern(), pattern.flags());
            Predicate<String> predicate = value -> BoundedLootPattern.matches(pattern, value);
            if (subject instanceof ReadId(var read, boolean pathOnly)) return worldText(read, pathOnly, key, predicate);
            return tableText(subject, key, predicate);
        } catch (BoundedLootPattern.Limit | StackOverflowError failure) {
            throw Unsupported.INSTANCE;
        }
    }

    private boolean tableText(@Nullable Object subject, Object matcher, Predicate<String> predicate) {
        if (subject != Symbol.QUERIED_ID && subject != Symbol.QUERIED_PATH) throw Unsupported.INSTANCE;
        var key = new TextMatch(subject, matcher);
        var results = work.tableMatches.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
        return observesTable(key, id -> {
            String value = subject == Symbol.QUERIED_ID ? id.toString() : id.getPath();
            return results.computeIfAbsent(value, text -> {
                if (!mayMatchText(matcher, text)) return false;
                work.spendTable(1);
                return predicate.test(text);
            });
        });
    }

    private static boolean mayMatchText(Object matcher, String text) {
        return !(matcher instanceof PatternKey pattern) || text.startsWith(pattern.prefix());
    }

    private boolean observesTable(TableTarget target) {
        if (target instanceof TableIds(var ids) && ids.isEmpty()) return false;
        if (target instanceof TablePrefix(var prefix) && prefix.isEmpty()) return true;
        return observesTable(target, target::includes);
    }

    private boolean observesTable(Object matcher, Predicate<ResourceLocation> test) {
        TableIds scope = decisions.tableScope() == null ? tableDomain() : decisions.tableScope();
        var partition = work.tablePartitions.computeIfAbsent(new TableSplit(scope, matcher), key -> {
            Set<ResourceLocation> inside = new LinkedHashSet<>();
            Set<ResourceLocation> outside = new LinkedHashSet<>();
            work.spendTable(key.scope().ids().size());
            for (var id : key.scope().ids()) (test.test(id) ? inside : outside).add(id);
            if (inside.isEmpty()) return new TablePartition(Work.EMPTY_TABLES, scope);
            if (outside.isEmpty()) return new TablePartition(scope, Work.EMPTY_TABLES);
            return new TablePartition(new TableIds(inside), new TableIds(outside));
        });
        if (partition.inside().ids().isEmpty()) return false;
        if (partition.outside().ids().isEmpty()) return true;
        throw new ObserveTable(partition);
    }

    private TableIds tableDomain() {
        if (work.tableDomain == null) {
            if (server == null) throw Unsupported.INSTANCE;
            work.tableDomain = new TableIds(Set.copyOf(server.reloadableRegistries().getKeys(Registries.LOOT_TABLE)));
        }
        return work.tableDomain;
    }

    private record Decisions(List<InputTest> inputs, List<ParameterTest> parameters,
                             @Nullable TableIds tableScope, Map<RandomDraw, RandomRange> random,
                             Map<ConditionIdentity, Boolean> locations, @Nullable Boolean rawEmpty) {
        static final Decisions EMPTY = new Decisions(List.of(), List.of(), null, Map.of(), Map.of(), null);

        List<TableTest> tables() {
            return tableScope == null ? List.of() : List.of(new TableTest(tableScope, true));
        }

        Decisions with(InputTest test) {
            var next = new ArrayList<>(inputs);
            next.add(test);
            return new Decisions(next, parameters, tableScope, random, locations, rawEmpty);
        }

        Decisions with(ParameterTest test) {
            var next = new ArrayList<>(parameters);
            next.add(test);
            return new Decisions(inputs, next, tableScope, random, locations, rawEmpty);
        }

        Decisions with(TableIds scope) {
            return new Decisions(inputs, parameters, scope, random, locations, rawEmpty);
        }

        Decisions without(RandomDraw draw) {
            var next = new LinkedHashMap<>(random);
            next.remove(draw);
            return new Decisions(inputs, parameters, tableScope, next, locations, rawEmpty);
        }

        Decisions with(RandomDraw draw, RandomRange range) {
            var next = new LinkedHashMap<>(random);
            next.put(draw, range);
            return new Decisions(inputs, parameters, tableScope, next, locations, rawEmpty);
        }

        Decisions with(ConditionIdentity identity, boolean matches) {
            var next = new LinkedHashMap<>(locations);
            next.put(identity, matches);
            return new Decisions(inputs, parameters, tableScope, random, next, rawEmpty);
        }

        Decisions raw(@Nullable Boolean empty) {
            return new Decisions(inputs, parameters, tableScope, random, locations, empty);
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

    private record WorldTest(LootItemCondition condition) {}
    private record OriginAxis(int axis) {}
    private record PositionAxis(int axis, boolean truncate) {}
    private record OriginPosition(boolean truncate) {}
    private static final class UninitializedPosition {}
    private record TimeComparison(WorldTime time, long threshold, boolean reversed) {}
    private record WorldValue(Optional<EntityTarget> entity) {
        static final WorldValue CONTEXT = new WorldValue(Optional.empty());
    }
    private record WorldRead(WorldValue world, @Nullable OriginPosition origin) {
        boolean biome() { return origin != null; }
    }
    private record ReadId(WorldRead read, boolean pathOnly) {}
    private record WorldSet(WorldRead read, Set<ResourceLocation> ids) {}
    private record WorldRegion(WorldRead read, Map<ConditionIdentity, Boolean> locations) {}
    private record WorldPartition(Set<ResourceLocation> domain, Set<ResourceLocation> matched) {}
    private record WorldSides(boolean inside, boolean outside) {}
    private record WorldTime(WorldValue world, long period) {}
    private record ActorType(EntityTarget actor) {}
    private record ActorItem(EntityTarget actor, EquipmentSlot slot) {}
    private record WorldBlock(WorldValue world, OriginPosition origin) {}
    private record BlockValue(WorldBlock block, Property<?> property) {}
    private record RandomDraw(int index, long steps) {}
    private record RandomRange(long start, long end) {}
    private record SwitchRegion(LabelNode target, RandomRange ranks) {}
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
    private record PatternInput(Pattern pattern, @Nullable Object subject) {}
    private record PatternKey(String pattern, int flags, String prefix) {
        PatternKey(String pattern, int flags) {
            this(pattern, flags, literalPrefix(pattern, flags));
        }

        private static String literalPrefix(String pattern, int flags) {
            if (flags != 0 || pattern.indexOf('|') >= 0 || pattern.contains("(?")) return "";
            int start = pattern.startsWith("^") ? 1 : 0;
            int end = start;
            while (end < pattern.length()) {
                char c = pattern.charAt(end);
                if (!(Character.isLetterOrDigit(c) || c == '/' || c == ':' || c == '_' || c == '-')) break;
                end++;
            }
            if (end > start && end < pattern.length() && "?*{".indexOf(pattern.charAt(end)) >= 0) end--;
            return pattern.substring(start, end);
        }
    }
    private record TextPrefix(String prefix) {}
    private record TextMatch(Object subject, Object matcher) {}
    private record TableSplit(TableIds scope, Object matcher) {}
    private record TablePartition(TableIds inside, TableIds outside) {}
    private record CallbackKey(Handle target, List<Object> captures) {}
    private record DropStream(DropList list) {}
    private record ValueStream(@Nullable Collection<?> source, List<?> values) {}
    private record DoubleValues(double[] values) {}
    private record DefaultStack(Item item) {}
    private record DeferredIndex(int randomIndex, int bound) {
        RandomDraw draw() { return new RandomDraw(randomIndex, bound); }
    }
    private record IndexedItem(IndexedDraw draw) {}
    private record IndexedStack(IndexedDraw draw) {}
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
    private record FieldAddress(Field member, IdentityValue receiver) {}
    private record FrameKey(@Nullable AbstractInsnNode instruction, List<Object> locals, List<Object> stack, Set<Loop> loops,
                            Map<LabelNode, List<Object>> loopInputs) {}
    private record StateKey(List<FrameKey> frames, Decisions decisions, int randomDraws, List<Draw> draws, Set<IdentityValue> escaped,
                            Map<FieldAddress, Object> fields, Set<Field> unknownFields,
                            List<LootItemCondition> conditions, boolean opaqueTrigger, boolean opaqueRandom) {}
    private record Region(Decisions decisions, List<LootItemCondition> gates) {}
    private record RegionPath(Region region, @Nullable Path path, boolean incomplete, boolean opaque) {}

    private enum Symbol { CONTEXT, STRUCTURE_MANAGER, REGISTRY_ACCESS, STRUCTURE_REGISTRY,
        QUERIED_TABLE, QUERIED_PATH, QUERIED_ID, RESOLVER, LOOKUP, RANDOM, INPUT_STACK, REMOVED_ITEMS }
    private enum UnknownValue { REFERENCE, FRESH, SCALAR, WIDE }

    private static final class Work {
        private static final TableIds EMPTY_TABLES = new TableIds(Set.of());
        private final Map<MethodNode, List<Loop>> loops = new IdentityHashMap<>();
        private final Set<RandomDraw> wheels = new HashSet<>();
        private int instructions = MAX_ANALYSIS_WORK;
        private int tableWork = MAX_ANALYSIS_WORK;
        private int worldWork = MAX_ANALYSIS_WORK;
        private long weightWork = MAX_WEIGHT_RANK_WORK;
        private @Nullable TableIds tableDomain;

        private Work() {}

        private Work(@Nullable TableIds tableDomain) {
            this.tableDomain = tableDomain;
        }
        private final Map<TextMatch, Map<String, Boolean>> tableMatches = new LinkedHashMap<>();
        private final Map<TableSplit, TablePartition> tablePartitions = new LinkedHashMap<>();
        private final Map<TextMatch, Set<ResourceLocation>> worldText = new LinkedHashMap<>();
        private final Map<WorldRead, Set<ResourceLocation>> worldDomains = new LinkedHashMap<>();
        private final Map<WorldSet, ConditionIdentity> worldMatches = new LinkedHashMap<>();
        private final Map<WorldRegion, Set<ResourceLocation>> worldRegions = new LinkedHashMap<>();
        private final Map<WorldPartition, WorldSides> worldPartitions = new LinkedHashMap<>();
        private final Map<LootItemCondition, ConditionIdentity> identities = new LinkedHashMap<>();
        private final Map<ConditionIdentity, LootItemCondition> conditions = new LinkedHashMap<>();

        boolean spendInstruction() {
            return instructions-- > 0;
        }

        void spendTable(int amount) {
            tableWork -= amount;
            if (tableWork < 0) throw Unsupported.INSTANCE;
        }

        void spendWorld(int amount) {
            worldWork -= amount;
            if (worldWork < 0) throw Unsupported.INSTANCE;
        }

        void spendWeight(long amount) {
            weightWork -= amount;
            if (weightWork < 0) throw new InstructionExit("weighted rank budget", false, false);
        }

        void spendCollection(int size) {
            instructions -= size;
            if (instructions < 0) throw new InstructionExit("collection work budget", false, false);
        }
    }

    private static final class Analysis {
        private final Set<RegionPath> finished = new LinkedHashSet<>();
        private final List<Arm> arms = new ArrayList<>();

        Partition partition() {
            var terminals = finished.stream().map(terminal -> {
                var region = terminal.region();
                var decisions = region.decisions();
                return new Terminal(decisions.inputs(), decisions.parameters(), decisions.tables(), region.gates(),
                        spans(region), terminal.path() == null,
                        terminal.incomplete() || terminal.opaque() || decisions.rawEmpty() != null);
            }).toList();
            return new Partition(terminals, arms,
                    !terminals.isEmpty() && terminals.stream().noneMatch(Terminal::incomplete));
        }

        private static List<RandomSpan> spans(Region region) {
            return region.decisions().random().entrySet().stream()
                    .map(entry -> new RandomSpan(entry.getKey().index(), entry.getKey().steps(),
                            entry.getValue().start(), entry.getValue().end())).toList();
        }

        private void add(List<Path> result, Path path, Region region) {
            result.add(path);
            arms.add(new Arm(path, spans(region)));
        }
        private final Set<Diagnostic> diagnostics = new LinkedHashSet<>();
        private double conditionChance;
        private boolean converged;

        void incomplete(LootModifierCompiler compiler, String cause, @Nullable AbstractInsnNode instruction) {
            Frame frame = compiler.frames.getLast();
            var location = frame.owner.getName() + "." + frame.method.name
                    + (instruction == null ? "" : "#" + frame.method.instructions.indexOf(instruction));
            diagnostics.add(new Diagnostic("bytecode", cause, location, compiler.decisions.tables()));
            if (compiler.mode == AnalysisMode.MODIFIER) finished.add(new RegionPath(compiler.region(), compiler.residual(), true, compiler.opaqueTrigger));
        }

        void complete(LootModifierCompiler compiler, @Nullable Object value) {
            if (compiler.mode == AnalysisMode.CONDITION) {
                if (compiler.opaqueTrigger) incomplete(compiler, "opaque condition", null);
                else if (truth(value)) conditionChance += compiler.decisions.chance();
                return;
            }
            finished.add(new RegionPath(compiler.region(), compiler.result(value), false, compiler.opaqueTrigger));
        }

        private record Wheel(Region fixed, RandomDraw draw) {}

        private Set<RegionPath> weighted(List<Path> result, Set<RandomDraw> wheels) {
            var grouped = new LinkedHashMap<Wheel, List<RegionPath>>();
            if (wheels.isEmpty()) return Set.of();
            for (var terminal : finished) {
                var region = terminal.region();
                if (region.decisions().rawEmpty() != null) continue;
                var draw = region.decisions().random().keySet().stream().filter(wheels::contains)
                        .max(Comparator.comparingInt(RandomDraw::index));
                if (draw.isEmpty()) continue;
                var fixed = new Region(region.decisions().without(draw.get()), region.gates());
                grouped.computeIfAbsent(new Wheel(fixed, draw.get()), ignored -> new ArrayList<>()).add(terminal);
            }
            Set<RegionPath> consumed = Collections.newSetFromMap(new IdentityHashMap<>());
            for (var entry : grouped.entrySet()) {
                var wheel = entry.getKey();
                var draw = wheel.draw();
                var terminals = entry.getValue();
                if (terminals.size() < 2) continue;
                terminals.sort(Comparator.comparingLong(terminal -> terminal.region().decisions().random().get(draw).start()));
                var choices = new ArrayList<WeightedChoice>();
                long end = 0;
                boolean produces = false;
                for (var terminal : terminals) {
                    var range = terminal.region().decisions().random().get(draw);
                    var path = terminal.path();
                    if (range.start() != end || terminal.incomplete() || terminal.opaque()) break;
                    if (path != null && (path.operation() != Operation.APPEND || !path.draws().isEmpty()
                            || !path.indexedDraws().isEmpty())) break;
                    choices.add(new WeightedChoice(range.end() - range.start(),
                            path == null ? List.of() : path.items(),
                            path == null ? List.of() : path.identityItems(), List.of()));
                    produces |= path != null;
                    end = range.end();
                }
                if (choices.size() != terminals.size() || end != draw.steps() || !produces) continue;
                var region = wheel.fixed();
                var decisions = region.decisions();
                add(result, new Path(decisions.inputs(), region.gates(), Operation.APPEND, decisions.chance(),
                        List.of(), null, decisions.parameters(), decisions.tables(), Trigger.INDEPENDENT,
                        PathNotes.DEFAULT, List.of(), List.of(), List.of(), List.of(),
                        List.of(new WeightedDraw(choices, draw.steps()))), region);
                consumed.addAll(terminals);
            }
            return consumed;
        }

        List<Path> paths(LootModifierOutputUsage.Effect residual, Set<RandomDraw> wheels) {
            var raw = new LinkedHashMap<Region, List<RegionPath>>();
            List<Path> result = new ArrayList<>();
            Set<RegionEffect> seen = new HashSet<>();
            var compressed = weighted(result, wheels);
            for (var terminal : finished) {
                if (compressed.contains(terminal)) continue;
                var region = terminal.region();
                if (region.decisions().rawEmpty() != null) {
                    var key = new Region(region.decisions().raw(null), region.gates());
                    raw.computeIfAbsent(key, ignored -> new ArrayList<>()).add(terminal);
                } else {
                    var path = terminal.path();
                    if (path == null) continue;
                    if (terminal.incomplete()) {
                        if (residual == LootModifierOutputUsage.Effect.UNCHANGED) continue;
                        if (residual != LootModifierOutputUsage.Effect.UNKNOWN) {
                            Operation operation = residual == LootModifierOutputUsage.Effect.APPENDS
                                    ? Operation.UNKNOWN_APPEND : Operation.REPLACE;
                            Trigger trigger = path.chance() == 1 ? Trigger.WORLD_FACT : Trigger.UPPER_BOUND;
                            path = new Path(path.tests(), path.conditions(), operation, path.chance(), path.items(),
                                    path.removedItem(), path.parameters(), path.tables(), trigger, path.notes(),
                                    path.draws(), path.possibleItems(), path.identityItems(), path.indexedDraws());
                        }
                    }
                    if (seen.add(new RegionEffect(region, path.operation(), path.chance(), path.trigger(),
                            path.items().stream().map(StackValue::new).toList(), path.draws(), path.removedItem(),
                            path.possibleItems(), path.identityItems(), path.indexedDraws()))) add(result, path, region);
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
                        add(result, new Path(path.tests(), path.conditions(), Operation.REPLACE_NONEMPTY_RAW_TABLE, path.chance(),
                                List.of(), null, path.parameters(), path.tables(), path.trigger(), path.notes(), path.draws()), region);
                        continue;
                    }
                }
                var decisions = region.decisions();
                add(result, new Path(decisions.inputs(), region.gates(), Operation.UNKNOWN, decisions.chance(),
                        List.of(), null, null, decisions.parameters(), decisions.tables(), Trigger.WORLD_FACT, PathNotes.DEFAULT), region);
            }
            return List.copyOf(result);
        }
    }

    private Region region() {
        return new Region(decisions, guards());
    }

    private record RegionEffect(Region region, Operation operation, double chance, Trigger trigger, List<StackValue> items,
                                List<Draw> draws, @Nullable Item removed, List<ResourceLocation> possibleItems, List<ResourceLocation> identityItems,
                                List<IndexedDraw> indexedDraws) {}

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
        private final Set<AbstractInsnNode> protectedInstructions;
        private @Nullable AbstractInsnNode next;
        private final Set<Loop> opaqueLoops = new HashSet<>();
        private final Map<LabelNode, Object[]> loopHeadLocals = new IdentityHashMap<>();

        Frame(Class<?> owner, MethodNode method, Object[] arguments) {
            this(owner, method, new Object[method.maxLocals], new ArrayList<>(method.maxStack),
                    method.instructions.getFirst(), exceptionRegion(method));
            int slot = 0;
            int argument = 0;
            if ((method.access & Opcodes.ACC_STATIC) == 0) locals[slot++] = arguments[argument++];
            for (Type parameter : Type.getArgumentTypes(method.desc)) {
                locals[slot] = arguments[argument++];
                slot += parameter.getSize();
            }
        }

        private Frame(Class<?> owner, MethodNode method, Object[] locals, ArrayList<Object> stack,
                      @Nullable AbstractInsnNode next, Set<AbstractInsnNode> protectedInstructions) {
            this.owner = owner;
            this.method = method;
            this.locals = locals;
            this.stack = stack;
            this.next = next;
            this.protectedInstructions = protectedInstructions;
        }

        private static Set<AbstractInsnNode> exceptionRegion(MethodNode method) {
            if (method.tryCatchBlocks.isEmpty()) return Set.of();
            var protectedInstructions = new HashSet<AbstractInsnNode>();
            for (var handler : method.tryCatchBlocks) {
                for (var instruction = handler.start.getNext(); instruction != handler.end; instruction = instruction.getNext())
                    protectedInstructions.add(instruction);
            }
            return protectedInstructions;
        }

        void catchException(LabelNode handler) {
            next = handler;
            stack.clear();
            stack.add(UnknownValue.FRESH);
        }

        Frame copy(IdentityHashMap<Object, Object> copies) {
            ArrayList<Object> copied = new ArrayList<>(stack.size());
            for (var value : stack) copied.add(copyValue(value, copies));
            var frame = new Frame(owner, method, Arrays.stream(locals).map(value -> copyValue(value, copies)).toArray(),
                    copied, next, protectedInstructions);
            frame.opaqueLoops.addAll(opaqueLoops);
            loopHeadLocals.forEach((head, saved) -> frame.loopHeadLocals.put(head,
                    Arrays.stream(saved).map(value -> copyValue(value, copies)).toArray()));
            return frame;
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
        private final TablePartition partition;

        ObserveTable(TablePartition partition) {
            this.partition = partition;
        }

        @Override
        List<Decisions> choices(Decisions decisions) {
            return List.of(decisions.with(partition.inside()), decisions.with(partition.outside()));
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

    private static final class SwitchBranches extends RuntimeException {
        private final List<LabelNode> targets;

        SwitchBranches(List<LabelNode> targets) {
            super(null, null, false, false);
            this.targets = targets;
        }
    }

    private static final class InstructionExit extends RuntimeException {
        private final boolean mayContinue;
        private final boolean arithmetic;

        InstructionExit(String reason, boolean mayContinue, boolean arithmetic) {
            super(reason, null, false, false);
            this.mayContinue = mayContinue;
            this.arithmetic = arithmetic;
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
