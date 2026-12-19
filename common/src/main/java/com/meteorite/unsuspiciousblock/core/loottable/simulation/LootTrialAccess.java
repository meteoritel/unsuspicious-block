package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Fact;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 在单次条件试探中跟踪上下文读取，并阻止未绑定输入和真实世界访问。 */
public final class LootTrialAccess {
    private static final Set<Thread> TRIAL_THREADS = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<LootTrialAccess> ACTIVE = new ThreadLocal<>();

    private final LootHost host;
    private final Set<LootContextParam<?>> provided;
    private final Set<LootContextParam<?>> declared;
    private final boolean unboundLuck;
    private final boolean unboundQuery;
    private final Set<LootContextParam<?>> parametersRead = new HashSet<>();
    private final Set<Input> inputsRead = EnumSet.noneOf(Input.class);
    private @Nullable String missing;

    LootTrialAccess(LootHost host, Set<LootContextParam<?>> provided, Set<LootContextParam<?>> declared, ConditionSampling contract) {
        this.host = host;
        this.provided = provided;
        this.declared = declared;
        this.unboundLuck = !contract.readsLuck();
        this.unboundQuery = !contract.readsQuery();
    }

    boolean test(LootItemCondition condition, LootContext context) {
        Thread thread = Thread.currentThread();
        if (!TRIAL_THREADS.add(thread)) {
            throw new IllegalStateException("Nested loot condition trial");
        }
        try {
            ACTIVE.set(this);
            return condition.test(context);
        } finally {
            ACTIVE.remove();
            TRIAL_THREADS.remove(thread);
        }
    }

    @Nullable String missing() {
        return missing;
    }

    boolean readsTool() {
        return host.tool() && parametersRead.contains(LootContextParams.TOOL);
    }

    /** 记录条件对参数的读取，包括只检查参数是否存在的调用。 */
    public static void readParameter(LootContextParam<?> parameter) {
        BlackboxLootScope.read(parameter);
        var trial = current();
        if (trial == null || !trial.parametersRead.add(parameter)) {
            return;
        }
        if (!trial.declared.contains(parameter)) {
            trial.reject("undeclared_parameter:" + parameter);
        }
        if (!trial.provided.contains(parameter) && trial.host.fact(parameter) != Fact.ABSENT) {
            trial.reject("unbound_parameter:" + parameter);
        }
    }

    /** 记录条件对幸运值的读取。 */
    public static void readLuck() {
        BlackboxLootScope.readLuck();
        read(Input.LUCK);
    }

    /** 记录条件对 Loader 查询表标识的读取。 */
    public static void readQuery() {
        read(Input.QUERY);
    }

    /** 阻止试探条件通过上下文取得可变的服务端世界。 */
    public static void readLevel() {
        read(Input.LEVEL);
    }

    private static void read(Input input) {
        var trial = current();
        if (trial == null || !trial.inputsRead.add(input)) {
            return;
        }
        boolean unbound = switch (input) {
            case LUCK -> trial.unboundLuck;
            case QUERY -> trial.unboundQuery;
            case LEVEL -> true;
        };
        if (unbound) {
            trial.reject(input.diagnostic);
        }
    }

    private static @Nullable LootTrialAccess current() {
        // ThreadLocal.get() 会在首次读取时登记空值，普通掉落线程不查询它。
        if (TRIAL_THREADS.isEmpty() || !TRIAL_THREADS.contains(Thread.currentThread())) {
            return null;
        }
        var trial = ACTIVE.get();
        if (trial.missing != null) {
            throw new UnboundInput();
        }
        return trial;
    }

    private void reject(String reason) {
        if (missing == null) {
            missing = reason;
        }
        throw new UnboundInput();
    }

    private enum Input {
        LUCK("unbound_luck"), QUERY("unbound_query"), LEVEL("unbound_level");

        private final String diagnostic;

        Input(String diagnostic) {
            this.diagnostic = diagnostic;
        }
    }

    static final class UnboundInput extends RuntimeException {
        private UnboundInput() {
            super(null, null, false, false);
        }
    }
}
