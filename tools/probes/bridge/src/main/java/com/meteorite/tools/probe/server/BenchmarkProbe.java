package com.meteorite.tools.probe.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalCatalogData;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerLedger;
import com.meteorite.unsuspiciousblock.core.pan.ShimmerLedger.Source;
import com.meteorite.unsuspiciousblock.core.pan.variant.ShimmerVariants;
import com.meteorite.unsuspiciousblock.platform.Services;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 在服务端主线程执行基准负载并返回计时与业务事实。 */
public final class BenchmarkProbe {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();

    private BenchmarkProbe() {}

    /** 对当前冻结目录快照执行一次真实 Codec 编码并计时。 */
    public static String codecSample(MinecraftServer server) {
        try {
            var snapshot = ArchaeologyJournalServerCatalog.readSnapshot();
            var registries = server.registryAccess();
            var payload = LootCatalogProbe.decodeSnapshot(snapshot, registries);
            var buffer = Services.NETWORK.canonicalBuffer(Unpooled.buffer(), registries);
            var members = payload.catalog().stream().map(entry -> entry.id().toString()).sorted().toList();
            try {
                long started = System.nanoTime();
                JournalCatalogData.STREAM_CODEC.encode(buffer, payload);
                long ns = System.nanoTime() - started;
                return JSON.toJson(Map.of("ns", ns, "bytes", buffer.readableBytes(), "members", members));
            } finally {
                buffer.release();
            }
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("目录线路载荷解码失败", error);
        }
    }

    /** 读取指定已发布表的状态、物品签名与子表集合。 */
    public static String simulationWorkload(String tableIdsJson) {
        var array = JsonParser.parseString(tableIdsJson).getAsJsonArray();
        Map<String, Object> workload = new LinkedHashMap<>();
        for (var element : array) {
            var id = ResourceLocation.parse(element.getAsString());
            var table = ArchaeologyJournalServerCatalog.displayTable(id);
            if (table == null) throw new IllegalStateException("未发布基准表 " + id);
            var items = table.items().stream().map(item -> item.signature().toStoredKey()).sorted().toList();
            var children = table.childTables().stream().map(ResourceLocation::toString).sorted().toList();
            workload.put(table.id().toString(), Map.of("status", table.evaluationStatus().toString(),
                    "items", items, "children", children));
        }
        return JSON.toJson(workload);
    }

    /** 采样新 tick 的淘洗账本维护耗时，不包括登记与清理。 */
    public static String ledgerSample(MinecraftServer server, int entries) {
        ServerLevel level = server.overworld();
        var ledger = ShimmerLedger.of(level);
        long deadline = level.getGameTime() + 10000;
        var ids = new ArrayList<UUID>();
        long ns;
        int retained = 0;
        try {
            for (int index = 0; index < entries; index++) {
                var id = new UUID(531, index);
                ids.add(id);
                ledger.register(id, new BlockPos(1000 + index * 16, 65, 1000), Source.NATURAL,
                        ShimmerVariants.WATER_ID, deadline);
            }
            long started = System.nanoTime();
            ShimmerLedger.of(level);
            ns = System.nanoTime() - started;
            for (var id : ids) {
                if (ledger.expirationOf(id, -1) == deadline) retained++;
            }
        } finally {
            for (var id : ids) ledger.unregister(id);
        }
        return JSON.toJson(Map.of("ns", ns, "retained", retained));
    }
}
