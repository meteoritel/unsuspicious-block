package com.meteorite.tools.lootprobe;

import com.google.gson.Gson;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

/** 以专服已发布目录、命令导出和真实箱子抽取验证同源节点与 Artifacts。 */
public final class FabricLootProbe implements ModInitializer {
    private static final String PREFIX = "usb_loot_probe:archaeology/evolution_";
    private boolean finished;

    @Override
    public void onInitialize() {
        for (var namespace : List.of("usb_loot_probe", "second_probe")) {
            EvolutionNodes.register(namespace, (name, type) -> Registry.register(BuiltInRegistries.LOOT_POOL_ENTRY_TYPE,
                    ResourceLocation.fromNamespaceAndPath(namespace, name), type),
                    (name, type) -> Registry.register(BuiltInRegistries.LOOT_FUNCTION_TYPE,
                            ResourceLocation.fromNamespaceAndPath(namespace, name), type));
        }
        ServerTickEvents.END_SERVER_TICK.register(this::observe);
    }

    private void observe(MinecraftServer server) {
        if (finished || server.getTickCount() % 20 != 0) return;
        ArchaeologyJournalServerCatalog.ensureLoaded(server);
        boolean ready = ArchaeologyJournalServerCatalog.staticTables().containsKey(ResourceLocation.parse(PREFIX + "nodes"));
        if (!ready && server.getTickCount() < 600) return;
        finished = true;
        int exitStatus = 0;
        try {
            if (!ready) {
                throw new IllegalStateException("Catalog did not publish " + PREFIX + "nodes within 600 ticks");
            }
            var result = new LinkedHashMap<String, Object>();
            var loot = new LootParams.Builder(server.overworld()).withParameter(LootContextParams.ORIGIN, Vec3.ZERO)
                    .create(LootContextParamSets.CHEST);
            for (String key : List.of("nodes", "unknown", "artifacts")) {
                var id = ResourceLocation.parse(PREFIX + key);
                var table = server.reloadableRegistries().getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
                var draws = table.getRandomItems(loot, 23L).stream()
                        .map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()) + ":" + stack.getCount()).toList();
                result.put(key, draws);
                var completion = ArchaeologyJournalServerCatalog.completionItems(id).stream()
                        .map(item -> item.id().toString()).sorted().toList();
                result.put(key + "_completion", completion);
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "usb journal catalog explain table " + id + " export-draft");
            }
            Files.writeString(Path.of(System.getProperty("usb.probe.directory"), "draws.json"), new Gson().toJson(result));
        } catch (IOException | RuntimeException failure) {
            exitStatus = 1;
            Constants.LOG.error(Constants.LOG_TAG + "FabricLootProbe failed", failure);
        } finally {
            // 专用探针进程在服务端保存并退出后一起回收第三方配置监听线程，保留失败退出码。
            int finalExitStatus = exitStatus;
            var tickThread = Thread.currentThread();
            Thread.ofPlatform().start(() -> {
                try {
                    tickThread.join();
                    System.exit(finalExitStatus);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    System.exit(finalExitStatus == 0 ? 1 : finalExitStatus);
                }
            });
            server.halt(false);
        }
    }
}
