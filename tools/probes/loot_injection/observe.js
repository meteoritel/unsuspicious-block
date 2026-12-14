function lootProbePlayer() {
    var fakePlayers = Probe.type('net.neoforged.neoforge.common.util.FakePlayerFactory');
    return fakePlayers.getMinecraft(Probe.server().overworld());
}

function lootRunCommand(command) {
    var server = Probe.server();
    server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
}

function lootBestChestSeeds(tableId, player, xyz, seeds, multiSeed) {
    var server = Probe.server(), level = server.overworld();
    var registries = Probe.type('net.minecraft.core.registries.Registries');
    var key = Probe.type('net.minecraft.resources.ResourceKey').create(registries.LOOT_TABLE, Probe.id(tableId));
    var table = server.reloadableRegistries().getLootTable(key);
    var params = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams');
    var sets = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets');
    var Builder = Probe.type('net.minecraft.world.level.storage.loot.LootParams$Builder');
    var items = Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var origin = new (Probe.type('net.minecraft.world.phys.Vec3'))(xyz[0], xyz[1], xyz[2]);
    var built = new Builder(level).withParameter(params.ORIGIN, origin)
        .withParameter(params.THIS_ENTITY, player).withLuck(player.getLuck()).create(sets.CHEST);
    var seen = {}, picked = [];
    for (var i = 0; i < seeds.length; i++) {
        var seed = seeds[i], drops = table.getRandomItems(built, seed), added = false;
        drops.forEach(function (stack) {
            if (stack.isEmpty()) return;
            var id = String(items.getKey(stack.getItem()));
            if (!seen[id]) {
                seen[id] = true;
                added = true;
            }
        });
        if (added) {
            picked.push(seed);
            if (!multiSeed) return picked;
        }
    }
    return picked.length ? picked : [seeds[0]];
}

Probe.lootInjectionChestSeeds = function (tableId, seeds) {
    return lootBestChestSeeds(tableId, this.player(), [0.5, 100.5, 1.5], seeds, true);
};

Probe.lootInjectionUnlock = function (tableIds, player, deferWarm) {
    if (player === undefined) player = lootProbePlayer();
    var catalog = Probe.lootCatalogBridge();
    var level = Probe.server().overworld();
    var pos = new (Probe.type('net.minecraft.core.BlockPos'))(0, 100, 0);
    level.setChunkForced(pos.getX() >> 4, pos.getZ() >> 4, true);
    var tables = new (Probe.type('java.util.ArrayList'))();
    var seeds = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16];
    // @java static LootCatalogProbe#unlocked(ServerPlayer,ResourceLocation) -> boolean
    tableIds.forEach(function (tableId) {
        var id = Probe.id(tableId);
        if (!catalog.unlocked(player, id)) {
            var seed = lootBestChestSeeds(tableId, player, [0.5, 100.5, 0.5], seeds, false)[0];
            lootRunCommand('setblock 0 100 0 minecraft:air');
            lootRunCommand('setblock 0 100 0 minecraft:chest{LootTable:"' + tableId + '",LootTableSeed:' + seed + 'L}');
            var chest = level.getBlockEntity(pos);
            if (chest !== null) {
                chest.unpackLootTable(player);
                chest.clearContent();
            }
            lootRunCommand('setblock 0 100 0 minecraft:air');
        }
        if (catalog.unlocked(player, id)) tables.add(id);
    });
    // @java static LootCatalogProbe#registerPrewarm(ServerPlayer,List) -> void
    if (!deferWarm) catalog.registerPrewarm(player, tables);
};

Probe.lootInjectionScenario = function (tableId, luck, request) {
    var bridge = this.lootCatalogBridge(), player = lootProbePlayer(), id = this.id(tableId);
    // @java static LootCatalogProbe#requestLuck(ServerPlayer,ResourceLocation,float) -> String
    // @java static LootCatalogProbe#inspectLuck(ServerPlayer,ResourceLocation,float) -> String
    return request ? String(bridge.requestLuck(player, id, luck))
        : JSON.parse(String(bridge.inspectLuck(player, id, luck)));
};

Probe.lootInjection = function (tableId) {
    // @java static LootCatalogProbe#inspectLoot(ServerPlayer,ResourceLocation) -> String
    return JSON.parse(String(this.lootCatalogBridge().inspectLoot(lootProbePlayer(), this.id(tableId))));
};

Probe.lootToolBindings = function (tableId) {
    // @java static LootCatalogProbe#toolBindings(ServerPlayer,ResourceLocation) -> String
    return JSON.parse(String(this.lootCatalogBridge().toolBindings(lootProbePlayer(), this.id(tableId))));
};

Probe.compatibilityState = function (tables) {
    var ids = new (Probe.type('java.util.ArrayList'))();
    tables.forEach(function (table) { ids.add(Probe.id(table)); });
    // @java static LootCatalogProbe#compatibilityState(ServerPlayer,List) -> String
    return JSON.parse(String(this.lootCatalogBridge().compatibilityState(lootProbePlayer(), ids)));
};

// 每次只读一小页。解锁前必须立即返回 busy，常规断言允许未收录表。
Probe.lootInjectionPage = function (tables, bindings, mode) {
    var started = Date.now(), state = this.compatibilityState([]);
    var strict = mode === 'compatibility', immediate = mode === 'beforeUnlock';
    if (!immediate && (state.busy || (strict && !state.ready))) return null;
    var page = {state: state, rows: {}}, used = JSON.stringify(page).length;
    for (var i = 0; i < tables.length; i++) {
        var table = tables[i], row = this.lootInjection(table);
        if (!immediate && (row.busy || row.status === 'PENDING' || (strict && row.status === null))) continue;
        if (bindings.indexOf(table) >= 0) row.toolBindings = this.lootToolBindings(table);
        used += JSON.stringify(row).length + table.length + 4;
        if (used > 99000) {
            if (Object.keys(page.rows).length === 0) throw new Error('观测结果超过单页限制 ' + table);
            break;
        }
        page.rows[table] = row;
        if (Date.now() - started >= 1500) break;
    }
    return page;
};

Probe.lootInjectionDrawReady = function () {
    return Probe.server().overworld().getChunkSource().getChunkNow(0, 0) !== null;
};

Probe.lootInjectionDrops = function () {
    var level = Probe.server().overworld();
    var box = new (Probe.type('net.minecraft.world.phys.AABB'))(-1, 98, -1, 2, 103, 2);
    var entities = level.getEntitiesOfClass(Probe.type('net.minecraft.world.entity.item.ItemEntity'), box);
    var items = Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var drops = [];
    entities.forEach(function (entity) {
        var stack = entity.getItem();
        if (!stack.isEmpty()) drops.push(String(items.getKey(stack.getItem())) + ':' + Number(stack.getCount()));
    });
    return drops.sort();
};

function activeLootModifier(modifierId) {
    // @java static LootModifierProbe#active() -> Map
    return Probe.lootModifierBridge().active().get(Probe.id(modifierId));
}

Probe.lootOpaqueCalls = function (ids) {
    var result = {};
    ids.forEach(function (id) {
        var row = activeLootModifier('usb_probe_blackbox:' + id).observation();
        result[id] = {trials: Number(row.get('trials')), realDraws: Number(row.get('realDraws')), ticks: Number(row.get('ticks')),
            unsafe: Number(row.get('unsafe')), origins: Array.from(row.get('origins'), String),
            biomes: Array.from(row.get('biomes'), String).sort()};
    });
    return result;
};

Probe.lootWatchOpaqueChunks = function (start) {
    var fixture = this.type('com.meteorite.tools.lootprobe.OpaqueDraw');
    if (start) {
        fixture.watchChunks();
        return true;
    }
    return Array.from(fixture.finishWatchingChunks(), String).sort();
};

Probe.lootInjectionSelectFixtureTables = function (modifierId, tableIds) {
    var ids = new (Probe.type('java.util.ArrayList'))();
    tableIds.forEach(function (id) { ids.add(Probe.id(id)); });
    Probe.type('com.meteorite.tools.lootprobe.LootProbe').selectFixtureTables(activeLootModifier(modifierId), ids);
    return true;
};

Probe.lootInjectionActiveOrder = function () {
    // @java static LootModifierProbe#activeOrder() -> List
    return this.lootModifierBridge().activeOrder().toArray().map(String);
};

Probe.lootInjectionTicks = function () {
    var server = Probe.server(), id = Probe.type('java.util.UUID').fromString('00000001-0000-0002-0000-000300000004');
    var entity = server.overworld().getEntity(id);
    return {server: Number(server.getTickCount()), entity: entity === null ? null : Number(entity.tickCount)};
};

Probe.lootLocationFacts = function (structureId, x, z) {
    var level = Probe.server().overworld(), chunks = level.getChunkSource();
    var registry = level.registryAccess().registryOrThrow(Probe.type('net.minecraft.core.registries.Registries').STRUCTURE);
    var structure = registry.get(Probe.id(structureId));
    var holder = registry.getHolder(registry.getId(structure)).orElseThrow();
    var Position = Probe.type('net.minecraft.world.phys.Vec3');
    var Block = Probe.type('net.minecraft.core.BlockPos'), Chunk = Probe.type('net.minecraft.world.level.ChunkPos');
    var predicate = Probe.type('net.minecraft.advancements.critereon.LocationPredicate$Builder').inStructure(holder);
    var check = Probe.type('net.minecraft.world.level.storage.loot.predicates.LocationCheck').checkLocation(predicate).build();
    var read = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation');
    var nearest = new Chunk(new Block(x, 0, z));
    for (var dx = -2; dx <= 2; dx++) {
        for (var dz = -2; dz <= 2; dz++) {
            var startChunk = chunks.getChunkNow(nearest.x + dx, nearest.z + dz);
            if (startChunk === null) continue;
            var start = startChunk.getStartForStructure(structure);
            if (start === null || !start.isValid()) continue;
            var center = start.getPieces().getFirst().getBoundingBox().getCenter();
            var pos = new Chunk(center), local = chunks.getChunkNow(pos.x, pos.z);
            if (local === null) continue;
            var present = read.test(level, Position.atCenterOf(center), check);
            var outside = new Position(center.getX(), level.getMaxBuildHeight() + 1, center.getZ());
            var absent = read.test(level, outside, check);
            var missing = new Chunk(62500, -62500), key = missing.toLong();
            var loadedBefore = chunks.getChunkNow(missing.x, missing.z) !== null;
            local.addReferenceForStructure(structure, key);
            try {
                var unavailable = read.test(level, outside, check);
                return {present: present, absent: absent, unavailable: unavailable, loadedBefore: loadedBefore,
                        loadedAfter: chunks.getChunkNow(missing.x, missing.z) !== null};
            } finally {
                local.getReferencesForStructure(structure).remove(key);
            }
        }
    }
    return null;
};

function lootSampler(tableId, toolId) {
    var id = Probe.id(tableId), loot = Probe.server().reloadableRegistries();
    var registries = Probe.type('net.minecraft.core.registries.Registries');
    var key = Probe.type('net.minecraft.resources.ResourceKey').create(registries.LOOT_TABLE, id);
    var keys = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams');
    var sets = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets');
    var position = new (Probe.type('net.minecraft.world.phys.Vec3'))(0, 100, 0);
    var level = Probe.server().overworld();
    var Builder = Probe.type('net.minecraft.world.level.storage.loot.LootParams$Builder');
    var items = Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var table = loot.getLootTable(key);
    var block = toolId ? new (Probe.type('net.minecraft.core.BlockPos'))(0, 100, 0) : null;
    var tool = toolId ? items.get(Probe.id(toolId)) : null;
    return function (seed) {
        var builder = new Builder(level).withParameter(keys.ORIGIN, position);
        if (toolId) {
            builder.withParameter(keys.TOOL, tool.getDefaultInstance())
                .withParameter(keys.BLOCK_STATE, level.getBlockState(block))
                .withParameter(keys.THIS_ENTITY, lootProbePlayer());
        }
        var params = builder.create(toolId ? sets.BLOCK : sets.CHEST);
        var result = [];
        table.getRandomItems(params, seed).forEach(function (stack) {
            if (!stack.isEmpty()) result.push(String(items.getKey(stack.getItem())) + ':' + stack.getCount());
        });
        return result;
    };
}

Probe.lootInjectionDraw = function (tableId, seed, toolId) {
    return lootSampler(tableId, toolId)(seed === undefined ? 1 : seed);
};

Probe.lootInjectionDrawSamples = function (tableId, start, end, toolId) {
    var counts = {}, draw = lootSampler(tableId, toolId);
    for (var index = start; index < end; index++) {
        var drops = draw((index + 1) * 2654435761);
        var result = drops.sort().join(' ');
        counts[result] = (counts[result] || 0) + 1;
    }
    return counts;
};

Probe.readGeneratedMaps = function (x, y, z) {
    var level = Probe.server().overworld();
    var position = new (Probe.type('net.minecraft.core.BlockPos'))(x, y, z);
    var chest = level.getBlockEntity(position);
    var mapItem = Probe.type('net.minecraft.world.item.Items').FILLED_MAP;
    var mapComponent = Probe.type('net.minecraft.core.component.DataComponents').MAP_ID;
    chest.unpackLootTable(null);
    var maps = [];
    for (var slot = 0; slot < chest.getContainerSize(); slot++) {
        var stack = chest.getItem(slot);
        if (!stack.is(mapItem)) continue;
        var id = stack.get(mapComponent);
        maps.push({id: id === null ? null : String(id), saved: id !== null && level.getMapData(id) !== null});
    }
    return maps;
};
