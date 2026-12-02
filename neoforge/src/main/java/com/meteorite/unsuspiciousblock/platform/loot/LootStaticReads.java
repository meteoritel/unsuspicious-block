package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.common.collect.Lists;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 允许读取只初始化本地数据的静态配置容器。 */
final class LootStaticReads {
    private static final int MAX_INSTRUCTIONS = 256;
    private static final int MAX_DEPTH = 8;
    private static final String OBJECT = Type.getInternalName(Object.class);
    private static final String LIST = Type.getInternalName(List.class);
    private static final String ARRAYS = Type.getInternalName(Arrays.class);
    private static final String GUAVA_LISTS = Type.getInternalName(Lists.class);

    private LootStaticReads() {}

    static boolean readable(Class<?> caller, Class<?> declaring) throws ClassNotFoundException {
        return caller.getModule() == declaring.getModule() && initializedByData(declaring, new HashSet<>(), MAX_DEPTH);
    }

    private static boolean initializedByData(Class<?> type, Set<Class<?>> visiting, int depth) throws ClassNotFoundException {
        if (type == Object.class) return true;
        if (depth == 0 || !visiting.add(type)) return false;
        try {
            if (!type.isInterface() && !initializedByData(type.getSuperclass(), visiting, depth - 1)) return false;
            for (var parent : type.getInterfaces()) {
                if (!initializedByData(parent, visiting, depth - 1)) return false;
            }
            for (var method : LootModifierCode.require(type).methods) {
                if (method.name.equals("<clinit>") && !dataOnly(type, method, visiting, depth - 1)) return false;
            }
            return true;
        } finally {
            visiting.remove(type);
        }
    }

    private static boolean dataOnly(Class<?> type, MethodNode method, Set<Class<?>> visiting, int depth)
            throws ClassNotFoundException {
        if (depth == 0 || method.instructions.size() > MAX_INSTRUCTIONS || !method.tryCatchBlocks.isEmpty()) return false;
        String owner = Type.getInternalName(type);
        for (var instruction : method.instructions) {
            switch (instruction.getOpcode()) {
                case -1, Opcodes.NOP, Opcodes.RETURN, Opcodes.ACONST_NULL, Opcodes.ICONST_M1, Opcodes.ICONST_0,
                     Opcodes.ICONST_1, Opcodes.ICONST_2, Opcodes.ICONST_3, Opcodes.ICONST_4, Opcodes.ICONST_5,
                     Opcodes.LCONST_0, Opcodes.LCONST_1, Opcodes.DCONST_0, Opcodes.DCONST_1,
                     Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2, Opcodes.BIPUSH, Opcodes.SIPUSH,
                     Opcodes.LDC, Opcodes.DUP, Opcodes.ALOAD, Opcodes.ANEWARRAY, Opcodes.AASTORE -> {}
                case Opcodes.PUTSTATIC, Opcodes.PUTFIELD -> {
                    if (!(instruction instanceof FieldInsnNode field) || !field.owner.equals(owner)
                            || (instruction.getOpcode() == Opcodes.PUTSTATIC) != method.name.equals("<clinit>")) return false;
                }
                case Opcodes.NEW -> {
                    var allocated = resolve(type, ((TypeInsnNode) instruction).desc);
                    if (!initializedByData(allocated, visiting, depth - 1)) return false;
                }
                case Opcodes.INVOKESPECIAL -> {
                    var call = (MethodInsnNode) instruction;
                    if (!call.name.equals("<init>")) return false;
                    if (call.owner.equals(OBJECT) && call.desc.equals("()V")) break;
                    var target = resolve(type, call.owner);
                    boolean valid = false;
                    for (var constructor : LootModifierCode.require(target).methods) {
                        if (constructor.name.equals(call.name) && constructor.desc.equals(call.desc)) {
                            valid = dataOnly(target, constructor, visiting, depth - 1);
                            break;
                        }
                    }
                    if (!valid) return false;
                }
                case Opcodes.INVOKESTATIC -> {
                    var call = (MethodInsnNode) instruction;
                    if (!(call.owner.equals(LIST) && call.name.equals("of"))
                            && !(call.owner.equals(ARRAYS) && call.name.equals("asList"))
                            && !(call.owner.equals(GUAVA_LISTS) && call.name.equals("newArrayList")
                                 && call.desc.equals("([Ljava/lang/Object;)Ljava/util/ArrayList;"))) return false;
                }
                default -> { return false; }
            }
        }
        return true;
    }

    private static Class<?> resolve(Class<?> caller, String owner) throws ClassNotFoundException {
        return Class.forName(owner.replace('/', '.'), false, caller.getClassLoader());
    }
}
