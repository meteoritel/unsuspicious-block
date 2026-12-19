package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Access;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Site;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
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
    public static <T> T construct(Site site, Supplier<T> action) {
        return run(new Scope(site, null, null, null), action);
    }

    private static <T> T run(Scope scope, Supplier<T> action) {
        var thread = Thread.currentThread();
        if (!TRIAL_THREADS.add(thread)) throw new IllegalStateException("Nested blackbox loot trial");
        try {
            ACTIVE.set(scope);
            return action.get();
        } finally {
            ACTIVE.remove();
            TRIAL_THREADS.remove(thread);
        }
    }

    /** 只在第三方修改器执行期间统计访问，排除假人构造和清理。 */
    public static <T> T apply(BlackboxLootTrial trial, Supplier<T> action) {
        var site = trial.site();
        return run(new Scope(site, trial.access(), site.biome(trial.draw()), trial.session()), action);
    }

    /** 仅在隔离 apply 执行期间暴露调用旁路。 */
    public static @Nullable ChildCallTrace calls() {
        var session = active() ? ACTIVE.get().session() : null;
        return session == null ? null : session.calls();
    }

    /** 隔离期间按场景决定地图身份，避免调用世界结构搜索和地图存档。 */
    public static ItemStack explorationMap(ExplorationMapFunction map, ItemStack stack, LootContext context) {
        var session = ACTIVE.get().session();
        return session == null ? stack : session.explorationMap(map, stack, context);
    }

    /** 平台即将进入 FULL 的真实修改器调度时校验所有槽位。 */
    public static void requireAllowed(Set<ResourceLocation> modifiers) {
        var scope = ACTIVE.get();
        var session = scope.session();
        if (session == null || scope.access() == null) return;
        scope.access().nativeFull = true;
        for (var id : modifiers) {
            if (!session.allows(id)) throw new ChildCallTrace.Blocked();
        }
    }

    static void read(LootContextParam<?> parameter) {
        if (!active()) {
            return;
        }
        var access = ACTIVE.get().access();
        if (access != null) {
            access.tool |= parameter == LootContextParams.TOOL;
        }
    }

    static void readLuck() {
        var access = active() ? ACTIVE.get().access() : null;
        if (access != null) {
            access.luck = true;
        }
    }

    /** 返回当前试抽世界的定向群系。其他线程和世界保持原版读取。 */
    public static @Nullable Holder<Biome> biome(LevelReader level) {
        var scope = current(level);
        if (scope == null || scope.access() == null) {
            return null;
        }
        scope.access().biome = true;
        return scope.biome();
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

    private record Scope(Site site, @Nullable Access access, @Nullable Holder<Biome> biome, @Nullable BlackboxLootTrial.Session session) {}
}
