package com.meteorite.unsuspiciousblock.platform.loot;

import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 解释器实际读取的活跃值。分支共享本次捕获，刷新仅读取这些输入。 */
final class LootModifierInputs {
    private final Map<Field, Map<Object, Read>> fields = new HashMap<>();
    private final Map<Collection<?>, List<?>> collections = new IdentityHashMap<>();
    private final Map<ItemStack, ItemStack> stacks = new IdentityHashMap<>();

    @Nullable Object read(Field field, Object receiver) throws IllegalAccessException {
        if (Modifier.isFinal(field.getModifiers())) return field.get(receiver);
        var receivers = fields.computeIfAbsent(field, ignored -> new IdentityHashMap<>());
        Read saved = receivers.get(receiver);
        if (saved != null) return saved.value();
        Object value = field.get(receiver);
        receivers.put(receiver, new Read(value));
        return value;
    }

    List<?> collection(Collection<?> values) {
        return collections.computeIfAbsent(values, ArrayList::new);
    }

    ItemStack stack(ItemStack value) {
        return stacks.computeIfAbsent(value, ItemStack::copy);
    }

    boolean changed() {
        for (var field : fields.entrySet()) {
            for (var receiver : field.getValue().entrySet()) {
                Object current;
                try {
                    current = field.getKey().get(receiver.getKey());
                } catch (IllegalAccessException failure) {
                    throw new IllegalStateException("无法重读 GLM 字段 " + field.getKey(), failure);
                }
                Object saved = receiver.getValue().value();
                if (field.getKey().getType().isPrimitive() ? !Objects.equals(saved, current) : saved != current)
                    return true;
            }
        }
        for (var collection : collections.entrySet()) {
            var live = collection.getKey();
            var saved = collection.getValue();
            if (live.size() != saved.size()) return true;
            var current = live.iterator();
            for (Object element : saved) {
                if (element != current.next()) return true;
            }
        }
        for (var stack : stacks.entrySet()) {
            if (!ItemStack.matches(stack.getKey(), stack.getValue())) return true;
        }
        return false;
    }

    private record Read(@Nullable Object value) {}
}
