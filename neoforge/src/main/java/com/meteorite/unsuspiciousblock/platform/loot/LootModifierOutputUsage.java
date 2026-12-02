package com.meteorite.unsuspiciousblock.platform.loot;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectCollection;
import it.unimi.dsi.fastutil.objects.ObjectList;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/** 在效果解释中断时，检查入口的原始列表是否只用于读取、追加或返回。 */
final class LootModifierOutputUsage extends BasicInterpreter {
    private static final BasicValue INPUT = new TrackedList();
    private static final BasicValue EMPTY = new TrackedList();
    private static final BasicValue INPUT_OR_EMPTY = new TrackedList();
    private static final Set<String> LIST_OWNERS = Set.of(Type.getInternalName(ObjectArrayList.class),
            Type.getInternalName(ObjectList.class), Type.getInternalName(ObjectCollection.class),
            Type.getInternalName(List.class), Type.getInternalName(Collection.class));

    enum Effect { UNCHANGED, APPENDS, CLEARS, UNKNOWN }

    private boolean addsItem;
    private boolean returnsEmpty;
    private boolean ambiguousAlias;

    private LootModifierOutputUsage() {
        super(Opcodes.ASM9);
    }

    static Effect analyze(Class<?> owner, MethodNode method) {
        var usage = new LootModifierOutputUsage();
        try {
            new Analyzer<>(usage).analyze(Type.getInternalName(owner), method);
            if (usage.ambiguousAlias) return Effect.UNKNOWN;
            if (usage.returnsEmpty) return usage.addsItem ? Effect.UNKNOWN : Effect.CLEARS;
            return usage.addsItem ? Effect.APPENDS : Effect.UNCHANGED;
        } catch (AnalyzerException failure) {
            return Effect.UNKNOWN;
        }
    }

    @Override
    public BasicValue newParameterValue(boolean instance, int local, Type type) {
        return instance && local == 1 ? INPUT : super.newParameterValue(instance, local, type);
    }

    @Override
    public BasicValue newOperation(AbstractInsnNode instruction) throws AnalyzerException {
        if (instruction instanceof TypeInsnNode allocation && instruction.getOpcode() == Opcodes.NEW
                && allocation.desc.equals(Type.getInternalName(ObjectArrayList.class))) return EMPTY;
        return super.newOperation(instruction);
    }

    @Override
    public BasicValue unaryOperation(AbstractInsnNode instruction, BasicValue value) throws AnalyzerException {
        if (tracked(value)) {
            switch (instruction.getOpcode()) {
                case Opcodes.CHECKCAST -> { return value; }
                case Opcodes.ARETURN, Opcodes.IFNULL, Opcodes.IFNONNULL, Opcodes.INSTANCEOF -> {}
                default -> reject(instruction);
            }
        }
        return super.unaryOperation(instruction, value);
    }

    @Override
    public BasicValue binaryOperation(AbstractInsnNode instruction, BasicValue first, BasicValue second) throws AnalyzerException {
        if ((tracked(first) || tracked(second))
                && instruction.getOpcode() != Opcodes.IF_ACMPEQ && instruction.getOpcode() != Opcodes.IF_ACMPNE) {
            reject(instruction);
        }
        return super.binaryOperation(instruction, first, second);
    }

    @Override
    public BasicValue ternaryOperation(AbstractInsnNode instruction, BasicValue first, BasicValue second,
                                      BasicValue third) throws AnalyzerException {
        if (tracked(first) || tracked(second) || tracked(third)) reject(instruction);
        return super.ternaryOperation(instruction, first, second, third);
    }

    @Override
    public BasicValue naryOperation(AbstractInsnNode instruction, List<? extends BasicValue> values) throws AnalyzerException {
        if (values.stream().anyMatch(LootModifierOutputUsage::tracked)) {
            if (instruction instanceof MethodInsnNode call && values.size() == 1 && values.getFirst() == EMPTY
                    && call.getOpcode() == Opcodes.INVOKESPECIAL && call.name.equals("<init>") && call.desc.equals("()V")) {
                return super.naryOperation(instruction, values);
            }
            if (!(instruction instanceof MethodInsnNode call) || values.getFirst() != INPUT
                    || (call.getOpcode() != Opcodes.INVOKEVIRTUAL && call.getOpcode() != Opcodes.INVOKEINTERFACE)
                    || !LIST_OWNERS.contains(call.owner)) {
                reject(instruction);
            } else {
                switch (call.name + call.desc) {
                    case "size()I", "isEmpty()Z" -> {}
                    case "add(Ljava/lang/Object;)Z" -> {
                        if (tracked(values.get(1))) reject(instruction);
                        addsItem = true;
                    }
                    default -> reject(instruction);
                }
            }
        }
        return super.naryOperation(instruction, values);
    }

    @Override
    public void returnOperation(AbstractInsnNode instruction, BasicValue value, BasicValue expected) throws AnalyzerException {
        if (!tracked(value)) reject(instruction);
        returnsEmpty |= value != INPUT;
    }

    @Override
    public BasicValue merge(BasicValue first, BasicValue second) {
        if (tracked(first) && tracked(second)) return first == second ? first : INPUT_OR_EMPTY;
        if (tracked(first) != tracked(second)) ambiguousAlias = true;
        return super.merge(first, second);
    }

    private static boolean tracked(BasicValue value) {
        return value == INPUT || value == EMPTY || value == INPUT_OR_EMPTY;
    }

    private static final class TrackedList extends BasicValue {
        private TrackedList() {
            super(Type.getType(ObjectArrayList.class));
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    private static void reject(AbstractInsnNode instruction) throws AnalyzerException {
        throw new AnalyzerException(instruction, "Could not prove that the input list is preserved");
    }
}
