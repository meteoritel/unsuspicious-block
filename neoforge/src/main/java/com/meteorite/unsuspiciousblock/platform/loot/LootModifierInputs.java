package com.meteorite.unsuspiciousblock.platform.loot;

import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** 解释器实际读取的活跃值。分支共享本次捕获，刷新仅读取这些输入。 */
final class LootModifierInputs {
    private final Map<Field, Map<Object, Read>> fields = new HashMap<>();
    private final Map<Collection<?>, CollectionRead> collections = new IdentityHashMap<>();
    private final Map<ItemStack, ItemStack> stacks = new IdentityHashMap<>();
    private final Map<Object, Object> arrays = new IdentityHashMap<>();

    @Nullable Object read(Field field, @Nullable Object receiver) throws IllegalAccessException {
        if (Modifier.isFinal(field.getModifiers())) return field.get(receiver);
        var receivers = fields.computeIfAbsent(field, ignored -> new IdentityHashMap<>());
        Read saved = receivers.get(receiver);
        if (saved != null) return saved.value();
        Object value = field.get(receiver);
        receivers.put(receiver, new Read(value));
        return value;
    }

    Optional<List<?>> collection(Collection<?> values, int limit) {
        var read = collections.computeIfAbsent(values, live -> {
            int size = live.size();
            return new CollectionRead(size, size > limit ? null : new ArrayList<>(live));
        });
        return Optional.ofNullable(read.elements());
    }

    ItemStack stack(ItemStack value) {
        return stacks.computeIfAbsent(value, ItemStack::copy);
    }

    Object array(Object value) {
        return arrays.computeIfAbsent(value, live -> {
            int length = Array.getLength(live);
            Object copy = Array.newInstance(live.getClass().getComponentType(), length);
            for (int index = 0; index < length; index++) Array.set(copy, index, Array.get(live, index));
            return copy;
        });
    }

    boolean changed() {
        for (var field : fields.entrySet()) {
            for (var receiver : field.getValue().entrySet()) {
                Object current;
                try {
                    current = field.getKey().get(receiver.getKey());
                } catch (IllegalAccessException failure) {
                    throw new IllegalStateException("Failed to reread GLM field: " + field.getKey(), failure);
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
            if (saved.elements() == null) continue;
            var current = live.iterator();
            for (Object element : saved.elements()) {
                if (element != current.next()) return true;
            }
        }
        for (var stack : stacks.entrySet()) {
            if (!ItemStack.matches(stack.getKey(), stack.getValue())) return true;
        }
        for (var array : arrays.entrySet()) {
            Object live = array.getKey();
            Object frozen = array.getValue();
            boolean primitive = live.getClass().getComponentType().isPrimitive();
            for (int index = 0; index < Array.getLength(frozen); index++) {
                Object saved = Array.get(frozen, index);
                Object current = Array.get(live, index);
                if (primitive ? !Objects.equals(saved, current) : saved != current) return true;
            }
        }
        return false;
    }

    private record Read(@Nullable Object value) {}
    private record CollectionRead(int size, @Nullable List<?> elements) {}
}
