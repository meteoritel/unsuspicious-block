package com.meteorite.unsuspiciousblock.core.loottable.diagnostics;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.ChildCall;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.DispatchDelta;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.Discovery;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.Event;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.Limit;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.MutationSummary;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.Step;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.Truncated;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** 按需汇总真实 GLM 调用事实，供管理员审校声明时使用。 */
public final class LootModifierRuntimeProfiler {
    private static final int MAX_PROFILES = 256;
    private static final int MAX_TABLES_PER_PROFILE = 64;
    private static final int MAX_CHILD_CALLS_PER_PROFILE = 128;
    private static final int MAX_LAST_PROFILE_BY_HOST = 256;
    private static final ResourceLocation UNRESOLVED_MODIFIER =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unresolved_modifier");
    private static final Consumer<Event> OBSERVER = LootModifierRuntimeProfiler::record;
    private static final Map<ProfileKey, MutableProfile> PROFILES = new LinkedHashMap<>();
    private static final Map<ResourceLocation, ProfileKey> LAST_PROFILE_BY_HOST = new LinkedHashMap<>();
    private static volatile Map<ResourceLocation, ResourceLocation> MODIFIER_TYPES = Map.of();
    private static boolean debugMode;
    private static boolean adminSession;
    private static long observedEvents;

    private LootModifierRuntimeProfiler() {}

    /** 服务器启动时根据开发调试开关安装订阅，普通运行不进入画像分支。 */
    public static synchronized void serverStarted() {
        debugMode = LootDebugMode.isEnabled();
        syncObserver();
    }

    /** 管理员显式开启会话后开始聚合真实运行事件。 */
    public static synchronized void startSession() {
        adminSession = true;
        syncObserver();
    }

    /** 停止显式会话并保留摘要，供后续状态与 inspect 命令读取。 */
    public static synchronized void stopSession() {
        adminSession = false;
        syncObserver();
    }

    /** 清空摘要但保留会话开关，便于重新采集一轮行为。 */
    public static synchronized void clear() {
        PROFILES.clear();
        LAST_PROFILE_BY_HOST.clear();
        observedEvents = 0;
    }

    /** 服务器关闭时释放监听器与旧世界的运行期事实。 */
    public static synchronized void serverStopped() {
        adminSession = false;
        debugMode = false;
        clear();
        MODIFIER_TYPES = Map.of();
        syncObserver();
    }

    /** 资源代更换时清除旧世界画像，再安装新代的 Codec 类型映射。 */
    public static synchronized void resourceGenerationChanged(Map<ResourceLocation, ResourceLocation> modifierTypes) {
        clear();
        MODIFIER_TYPES = Map.copyOf(modifierTypes);
    }

    /** 返回会话开关与有界画像的不可变快照。 */
    public static synchronized Status status() {
        return new Status(adminSession || debugMode, adminSession, debugMode, observedEvents,
                PROFILES.values().stream().map(MutableProfile::snapshot).toList());
    }

    /** 返回与指定修改器、Codec 类型或表 ID 关联的画像。 */
    public static synchronized List<ProfileSummary> profiles(ResourceLocation target) {
        return PROFILES.entrySet().stream()
                .filter(entry -> entry.getKey().modifierId().equals(target)
                        || target.equals(entry.getKey().codecTypeId())
                        || entry.getValue().containsTable(target))
                .map(entry -> entry.getValue().snapshot())
                .toList();
    }

    private static void syncObserver() {
        LootRuntimeObservation.setObserver(adminSession || debugMode ? OBSERVER : null);
    }

    private static synchronized void record(Event event) {
        observedEvents++;
        switch (event) {
            case Step step -> recordStep(step);
            case DispatchDelta delta -> recordOutOfBand(delta);
            case Discovery discovery -> recordDiscovery(discovery);
            case Truncated truncated -> recordTruncation(truncated);
        }
    }

    private static void recordStep(Step step) {
        var key = key(step.modifierId(), step.unresolved());
        var profile = profile(key);
        profile.addTables(step.hostTableId(), step.queriedTableId());
        profile.steps++;
        recordMutation(profile.operations, step.mutationSummary());
        step.childCalls().forEach(child -> addChildCall(profile, child));
        rememberHost(step.hostTableId(), key);
    }

    private static void recordOutOfBand(DispatchDelta delta) {
        var key = LAST_PROFILE_BY_HOST.get(delta.hostTableId());
        if (key == null) key = new ProfileKey(UNRESOLVED_MODIFIER, null, true);
        var profile = profile(key);
        profile.addTables(delta.hostTableId(), delta.queriedTableId());
        profile.outOfBandEvents++;
        recordMutation(profile.outOfBandOperations, delta.outOfBandDelta());
        rememberHost(delta.hostTableId(), key);
    }

    private static void recordDiscovery(Discovery discovery) {
        var call = discovery.call();
        var key = key(call.modifierId(), call.unresolved());
        var profile = profile(key);
        profile.addTables(call.hostTableId(), call.queriedTableId());
        addChildCall(profile, call);
        var edge = new DiscoveredEdge(call.tableId(), call.fullCall(), discovery.independentlyTracked());
        if (profile.discoveries.size() < MAX_CHILD_CALLS_PER_PROFILE) profile.discoveries.add(edge);
        rememberHost(call.hostTableId(), key);
    }

    private static void recordTruncation(Truncated truncated) {
        var key = LAST_PROFILE_BY_HOST.get(truncated.rootTableId());
        if (key == null) key = new ProfileKey(UNRESOLVED_MODIFIER, null, true);
        profile(key).truncations.merge(truncated.limit(), 1L, Long::sum);
    }

    private static ProfileKey key(@Nullable ResourceLocation modifierId, boolean unresolved) {
        if (unresolved || modifierId == null) return new ProfileKey(UNRESOLVED_MODIFIER, null, true);
        return new ProfileKey(modifierId, MODIFIER_TYPES.get(modifierId), false);
    }

    private static MutableProfile profile(ProfileKey key) {
        var existing = PROFILES.get(key);
        if (existing != null) return existing;
        if (PROFILES.size() == MAX_PROFILES) PROFILES.remove(PROFILES.keySet().iterator().next());
        var created = new MutableProfile(key);
        PROFILES.put(key, created);
        return created;
    }

    private static void rememberHost(ResourceLocation host, ProfileKey key) {
        LAST_PROFILE_BY_HOST.put(host, key);
        if (LAST_PROFILE_BY_HOST.size() > MAX_LAST_PROFILE_BY_HOST) {
            LAST_PROFILE_BY_HOST.remove(LAST_PROFILE_BY_HOST.keySet().iterator().next());
        }
    }

    private static void addChildCall(MutableProfile profile, ChildCall call) {
        var child = ChildKey.from(call);
        if (profile.childCalls.size() >= MAX_CHILD_CALLS_PER_PROFILE && !profile.childCalls.containsKey(child)) return;
        profile.childCalls.merge(child, 1L, Long::sum);
        add(profile.operations, "CHILD_TABLE", 1);
    }

    private static void recordMutation(Map<String, Long> counts, MutationSummary mutation) {
        if (mutation.addedStacks() > 0) add(counts, "APPEND", mutation.addedStacks());
        if (mutation.grownItems() > 0 || mutation.shrunkItems() > 0) add(counts, "IN_PLACE_COUNT_CHANGE", 1);
        if (mutation.removedStacks() > 0) add(counts, "REMOVE", mutation.removedStacks());
        if (mutation.replacedList()) add(counts, "CLEAR_OR_REPLACE", 1);
        if (mutation.transformedStacks() > 0) add(counts, "IN_PLACE_COMPONENT_CHANGE", mutation.transformedStacks());
    }

    private static void add(Map<String, Long> counts, String operation, long count) {
        counts.merge(operation, count, Long::sum);
    }

    /** 画像会话开关和当前保留摘要的不可变状态。 */
    public record Status(boolean active, boolean adminSession, boolean debugMode, long observedEvents,
                         List<ProfileSummary> profiles) {
        public Status { profiles = List.copyOf(profiles); }
    }

    /** 单个 GLM 身份的有界行为摘要。 */
    public record ProfileSummary(ResourceLocation modifierId, @Nullable ResourceLocation codecTypeId,
                                 boolean unresolved, long steps, List<ResourceLocation> hostTables,
                                 List<ResourceLocation> queriedTables, Map<String, Long> operations,
                                 Map<String, Long> outOfBandOperations, long outOfBandEvents,
                                 List<ChildSummary> childCalls, List<DiscoveredEdge> discoveries,
                                 Map<Limit, Long> truncations) {
        public ProfileSummary {
            hostTables = List.copyOf(hostTables);
            queriedTables = List.copyOf(queriedTables);
            operations = Map.copyOf(operations);
            outOfBandOperations = Map.copyOf(outOfBandOperations);
            childCalls = List.copyOf(childCalls);
            discoveries = List.copyOf(discoveries);
            truncations = Map.copyOf(truncations);
        }
    }

    /** 子表调用方式与运行期命中次数。 */
    public record ChildSummary(ResourceLocation tableId, boolean fullCall, boolean nativeCall, long count) {}

    /** 目录之外出现的运行期边及其是否独立收录。 */
    public record DiscoveredEdge(ResourceLocation tableId, boolean fullCall, boolean independentlyTracked) {}

    private record ProfileKey(ResourceLocation modifierId, @Nullable ResourceLocation codecTypeId, boolean unresolved) {}

    private record ChildKey(ResourceLocation tableId, boolean fullCall, boolean nativeCall) {
        private static ChildKey from(ChildCall call) {
            return new ChildKey(call.tableId(), call.fullCall(), call.nativeCall());
        }
    }

    private static final class MutableProfile {
        private final ProfileKey key;
        private final Set<ResourceLocation> hostTables = new LinkedHashSet<>();
        private final Set<ResourceLocation> queriedTables = new LinkedHashSet<>();
        private final Map<String, Long> operations = new LinkedHashMap<>();
        private final Map<String, Long> outOfBandOperations = new LinkedHashMap<>();
        private final Map<ChildKey, Long> childCalls = new LinkedHashMap<>();
        private final Set<DiscoveredEdge> discoveries = new LinkedHashSet<>();
        private final Map<Limit, Long> truncations = new LinkedHashMap<>();
        private long steps;
        private long outOfBandEvents;

        private MutableProfile(ProfileKey key) {
            this.key = key;
        }

        private void addTables(ResourceLocation host, ResourceLocation queried) {
            if (hostTables.size() < MAX_TABLES_PER_PROFILE) hostTables.add(host);
            if (queriedTables.size() < MAX_TABLES_PER_PROFILE) queriedTables.add(queried);
        }

        private boolean containsTable(ResourceLocation table) {
            return hostTables.contains(table) || queriedTables.contains(table);
        }

        private ProfileSummary snapshot() {
            var children = new ArrayList<ChildSummary>(childCalls.size());
            childCalls.forEach((child, count) -> children.add(new ChildSummary(
                    child.tableId(), child.fullCall(), child.nativeCall(), count)));
            return new ProfileSummary(key.modifierId(), key.codecTypeId(), key.unresolved(), steps,
                    List.copyOf(hostTables), List.copyOf(queriedTables), operations, outOfBandOperations,
                    outOfBandEvents, children, List.copyOf(discoveries), truncations);
        }
    }
}
