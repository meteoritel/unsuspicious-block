package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Site;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 将隔离假人的定位和修改器群系定向限制在单次服务端调用。 */
public final class BlackboxLootScope {
    private static final Set<Thread> TRIAL_THREADS = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<Scope> ACTIVE = new ThreadLocal<>();

    private BlackboxLootScope() {}

    /** 在同一线程执行隔离调用，退出或抛出异常时清除作用域。 */
    public static <T> T run(Site site, @Nullable Holder<Biome> biome, Supplier<T> action) {
        var thread = Thread.currentThread();
        if (!TRIAL_THREADS.add(thread)) throw new IllegalStateException("Nested blackbox loot trial");
        try {
            ACTIVE.set(new Scope(site, biome));
            return action.get();
        } finally {
            ACTIVE.remove();
            TRIAL_THREADS.remove(thread);
        }
    }

    /** 返回当前试抽世界的定向群系。其他线程和世界保持原版读取。 */
    public static @Nullable Holder<Biome> biome(LevelReader level) {
        var scope = current(level);
        return scope == null ? null : scope.biome();
    }

    /** 供隔离假人构造直接使用已校验原点。 */
    public static @Nullable BlockPos origin(LevelReader level) {
        var scope = current(level);
        return scope == null ? null : BlockPos.containing(scope.site().origin());
    }

    /** 当前线程的战利品调用来自试抽，运行期追踪可由此跳过。 */
    public static boolean active() {
        return !TRIAL_THREADS.isEmpty() && TRIAL_THREADS.contains(Thread.currentThread());
    }

    @SuppressWarnings("resource") // 只检查作用域中世界的引用身份。
    private static @Nullable Scope current(LevelReader reader) {
        if (!active()) return null;
        var scope = ACTIVE.get();
        return scope != null && scope.site().level() == reader ? scope : null;
    }

    private record Scope(Site site, @Nullable Holder<Biome> biome) {}
}
