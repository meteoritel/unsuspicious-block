package com.meteorite.unsuspiciousblock.platform.loot;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.world.item.ItemStack;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;

import java.util.AbstractCollection;
import java.util.AbstractList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 求所有可达返回对输入列表及原有物品的保留性。 */
final class LootModifierWriteEffects {
    private static final int MAX_DEPTH = 8;
    private static final int MAX_WORK = 4096;
    private static final Set<String> LIST_TYPES = Set.of(
            Type.getInternalName(ObjectArrayList.class),
            Type.getInternalName(ObjectList.class),
            Type.getInternalName(List.class),
            Type.getInternalName(Collection.class),
            Type.getInternalName(AbstractList.class),
            Type.getInternalName(AbstractCollection.class));

    enum Effect { NONE, APPEND, DESTRUCTIVE }

    private final ClassNode owner;
    private int work = MAX_WORK;
    private boolean appends;
    private int depth;

    private LootModifierWriteEffects(ClassNode owner) {
        this.owner = owner;
    }

    static Effect analyze(ClassNode owner, MethodNode entry) {
        var analysis = new LootModifierWriteEffects(owner);
        try {
            var result = analysis.run(entry, Map.of(1, Origin.INPUT));
            if (result != Origin.INPUT) return Effect.DESTRUCTIVE;
            return analysis.appends ? Effect.APPEND : Effect.NONE;
        } catch (AnalyzerException exception) {
            return Effect.DESTRUCTIVE;
        }
    }

    private BasicValue run(MethodNode method, Map<Integer, Origin> parameters) throws AnalyzerException {
        if (!method.tryCatchBlocks.isEmpty()
                || (method.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_SYNCHRONIZED)) != 0) {
            throw new AnalyzerException(null, "unsupported method flow");
        }
        work -= method.instructions.size();
        if (work < 0 || depth == MAX_DEPTH) throw new AnalyzerException(null, "write analysis budget");
        var tracking = new Tracking(parameters);
        depth++;
        try {
            new Analyzer<>(tracking).analyze(owner.name, method);
            return tracking.returned;
        } finally {
            depth--;
        }
    }

    private final class Tracking extends BasicInterpreter {
        private final Map<Integer, Origin> parameters;
        private BasicValue returned;

        Tracking(Map<Integer, Origin> parameters) {
            super(Opcodes.ASM9);
            this.parameters = parameters;
        }

        @Override
        public BasicValue newParameterValue(boolean instance, int local, Type type) {
            var origin = parameters.get(local);
            return origin == null ? super.newParameterValue(instance, local, type) : origin;
        }

        @Override
        public BasicValue unaryOperation(AbstractInsnNode instruction, BasicValue value) throws AnalyzerException {
            if (!(value instanceof Origin)) return super.unaryOperation(instruction, value);
            return switch (instruction.getOpcode()) {
                case Opcodes.CHECKCAST -> value;
                case Opcodes.ARETURN, Opcodes.IFNULL, Opcodes.IFNONNULL, Opcodes.INSTANCEOF ->
                        super.unaryOperation(instruction, value);
                default -> throw new AnalyzerException(instruction, "protected reference escaped");
            };
        }

        @Override
        public BasicValue binaryOperation(AbstractInsnNode instruction, BasicValue first, BasicValue second)
                throws AnalyzerException {
            if ((first instanceof Origin || second instanceof Origin)
                    && instruction.getOpcode() != Opcodes.IF_ACMPEQ && instruction.getOpcode() != Opcodes.IF_ACMPNE) {
                throw new AnalyzerException(instruction, "protected reference escaped");
            }
            return super.binaryOperation(instruction, first, second);
        }

        @Override
        public BasicValue ternaryOperation(AbstractInsnNode instruction, BasicValue first, BasicValue second, BasicValue third)
                throws AnalyzerException {
            if (first instanceof Origin || second instanceof Origin || third instanceof Origin) {
                throw new AnalyzerException(instruction, "protected reference escaped");
            }
            return super.ternaryOperation(instruction, first, second, third);
        }

        @Override
        public BasicValue naryOperation(AbstractInsnNode instruction, List<? extends BasicValue> values)
                throws AnalyzerException {
            if (--work < 0) throw new AnalyzerException(instruction, "write analysis budget");
            if (values.stream().noneMatch(Origin.class::isInstance)) return super.naryOperation(instruction, values);
            if (!(instruction instanceof MethodInsnNode call)) {
                throw new AnalyzerException(instruction, "protected reference captured");
            }
            if (values.getFirst() == Origin.INPUT && LIST_TYPES.contains(call.owner)
                    && call.getOpcode() != Opcodes.INVOKESTATIC
                    && values.subList(1, values.size()).stream().noneMatch(Origin.class::isInstance)) {
                switch (call.name + call.desc) {
                    case "isEmpty()Z", "size()I", "contains(Ljava/lang/Object;)Z",
                            "indexOf(Ljava/lang/Object;)I", "lastIndexOf(Ljava/lang/Object;)I" -> {
                        return BasicValue.INT_VALUE;
                    }
                    case "get(I)Ljava/lang/Object;" -> { return Origin.ELEMENT; }
                    case "add(Ljava/lang/Object;)Z", "addAll(Ljava/util/Collection;)Z" -> {
                        appends = true;
                        return BasicValue.INT_VALUE;
                    }
                }
            }
            if (values.getFirst() == Origin.ELEMENT && call.owner.equals(Type.getInternalName(ItemStack.class))
                    && values.subList(1, values.size()).stream().noneMatch(Origin.class::isInstance)) {
                switch (call.name + call.desc) {
                    case "isEmpty()Z", "getCount()I", "getMaxStackSize()I",
                            "is(Lnet/minecraft/world/item/Item;)Z",
                            "is(Lnet/minecraft/tags/TagKey;)Z" -> {
                        return BasicValue.INT_VALUE;
                    }
                    case "copy()Lnet/minecraft/world/item/ItemStack;",
                            "getItem()Lnet/minecraft/world/item/Item;" -> {
                        return BasicValue.REFERENCE_VALUE;
                    }
                }
            }
            if (!call.owner.equals(owner.name)) throw new AnalyzerException(call, "protected reference escaped");
            for (MethodNode target : owner.methods) {
                if (target.name.equals(call.name) && target.desc.equals(call.desc)
                        && (target.access & Opcodes.ACC_PRIVATE) != 0) {
                    Map<Integer, Origin> bindings = new HashMap<>();
                    int index = 0;
                    int slot = 0;
                    if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                        if (values.getFirst() instanceof Origin origin) bindings.put(0, origin);
                        index++;
                        slot++;
                    }
                    for (Type parameter : Type.getArgumentTypes(call.desc)) {
                        if (values.get(index++) instanceof Origin origin) bindings.put(slot, origin);
                        slot += parameter.getSize();
                    }
                    BasicValue result = run(target, bindings);
                    return result != null ? result : super.naryOperation(instruction, values);
                }
            }
            throw new AnalyzerException(call, "protected reference escaped");
        }

        @Override
        public void returnOperation(AbstractInsnNode instruction, BasicValue value, BasicValue expected) {
            returned = returned == null ? value : merge(returned, value);
        }

        @Override
        public BasicValue merge(BasicValue first, BasicValue second) {
            if (first == second) return first;
            if (first instanceof Origin || second instanceof Origin) return Origin.MIXED;
            return super.merge(first, second);
        }
    }

    private static final class Origin extends BasicValue {
        private static final Origin INPUT = new Origin();
        private static final Origin ELEMENT = new Origin();
        private static final Origin MIXED = new Origin();

        private Origin() {
            super(Type.getObjectType("java/lang/Object"));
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
}
