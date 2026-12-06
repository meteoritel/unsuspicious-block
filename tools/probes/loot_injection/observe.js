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

Probe.lootInjectionUnlock = function (tableIds, player) {
    var catalog = Probe.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var holder = Probe.type('com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder');
    if (player === undefined) player = lootProbePlayer();
    var state = holder.getState(player);
    var level = Probe.server().overworld();
    var pos = new (Probe.type('net.minecraft.core.BlockPos'))(0, 100, 0);
    level.setChunkForced(pos.getX() >> 4, pos.getZ() >> 4, true);
    var tables = new (Probe.type('java.util.ArrayList'))();
    var seeds = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16];
    tableIds.forEach(function (tableId) {
        var id = Probe.id(tableId);
        if (!state.isTableUnlocked(id)) {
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
        if (state.isTableUnlocked(id)) tables.add(id);
    });
    catalog.demandBaseline(player, tables);
};

Probe.lootInjectionContext = function (player, id) {
    var catalog = Probe.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    // @java static ArchaeologyJournalServerCatalog#invocations(ServerPlayer,ResourceLocation) -> Entries
    var entries = catalog.invocations(player, id);
    if (entries === null) return null;
    var ref = entries.defaultRef();
    return ref === null ? null : catalog.simulationContext(player, ref);
};

Probe.lootInjectionScenario = function (tableId, luck, request) {
    var catalog = Probe.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var paramsType = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams');
    var id = Probe.id(tableId), player = lootProbePlayer();
    var context = Probe.lootInjectionContext(player, id);
    if (context === null) throw new Error('目录未签发默认调用 ' + id);
    var ref = context.ref();
    var baseline = context.constraints().baselineInput();
    var params = new paramsType(luck, baseline.params().toolId(), baseline.params().toolEnchantments());
    var conditions = baseline.enabledConditions(), disabledMods = baseline.disabledMods();
    var environment = baseline.environment();
    if (request) {
        var ticketType = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker$SimulationTicket');
        var ticket = new ticketType(1, ref);
        return String(catalog.requestSimulation(player, ref, conditions, disabledMods, params, environment, ticket).outcome());
    }
    var status = catalog.cachedStatus(player, ref, conditions, disabledMods, params, environment, true);
    if (status.selected() === null) return null;
    var apple = status.selected().table().items().stream().filter(function (item) {
        return String(item.id()) === 'minecraft:apple';
    }).findFirst().orElseThrow();
    return {luck: luck, apple: Number(apple.probability().lowerBound())};
};

Probe.lootInjection = function (tableId) {
    var catalog = Probe.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var worker = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker');
    var id = Probe.id(tableId), table = catalog.displayTable(id);
    var context = table === null ? null : Probe.lootInjectionContext(lootProbePlayer(), id);
    var result = {busy: worker.get().isBusy(), generation: Number(catalog.currentGenerationId()), rules: [], calls: [],
                  status: table === null ? null : String(table.evaluationStatus()), items: {}, children: {},
                  evidence: {}, childEvidence: {}, groups: {}, groupEvidence: {}, signatures: {}};
    function describe(probability) {
        return [Number(probability.lowerBound()), Number(probability.upperBound())];
    }
    if (table !== null) {
        var Exact = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Exact');
        var Interval = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Interval');
        var Sampled = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Sampled');
        var Unknown = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Unknown');
        var Baseline = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Baseline');
        var evidence = function (probability) {
            if (probability instanceof Sampled)
                return {kind: 'Sampled', hits: Number(probability.hits()), draws: Number(probability.draws())};
            if (probability instanceof Exact) return {kind: 'Exact'};
            if (probability instanceof Interval) return {kind: 'Interval', reason: String(probability.reason())};
            if (probability instanceof Baseline) {
                var excluded = [];
                probability.excludedRules().forEach(function (id) { excluded.push(String(id)); });
                return {kind: 'Baseline', lower: Number(probability.lower()), upper: Number(probability.upper()),
                    reason: String(probability.reason()), excludedRules: excluded.sort()};
            }
            if (probability instanceof Unknown) return {kind: 'Unknown', reason: String(probability.reason())};
            return {kind: 'NeedsCondition'};
        };
        result.notices = [];
        result.possibleUnlisted = Boolean(table.possibleUnlisted());
        result.excludedEntries = Boolean(table.excludedEntries());
        table.modifierNotices().notices().forEach(function (notice) {
            result.notices.push({id: String(notice.id()), impact: String(notice.impact()),
                worldDependent: Boolean(notice.worldDependent()), diagnostic: String(notice.diagnostic()),
                conditions: Number(notice.conditions().size())});
        });
        result.completionItems = [];
        catalog.completionItems(id).forEach(function (entry) { result.completionItems.push(String(entry.id())); });
        result.completionItems.sort();
        result.options = [];
        if (context !== null) context.constraints().conditions().forEach(function (option) {
            result.options.push({id: String(option.id()), type: String(option.condition().conditionType())});
        });
        table.items().forEach(function (entry) {
            var item = String(entry.id()), probability = entry.probability();
            result.items[item] = describe(probability);
            result.evidence[item] = evidence(probability);
            if (!result.signatures[item]) result.signatures[item] = [];
            result.signatures[item].push(String(entry.signature().toStoredKey()));
        });
        table.childTableProbabilities().forEach(function (entry) {
            var child = String(entry.tableId()), probability = entry.probability();
            result.children[child] = describe(probability);
            result.childEvidence[child] = evidence(probability);
        });
        table.sourceGroups().forEach(function (source, probability) {
            result.groups[String(source)] = describe(probability);
            result.groupEvidence[String(source)] = evidence(probability);
        });
    }
    var server = Probe.server();
    catalog.effectiveTables(server).shape(id).calls().forEach(function (call) {
        result.calls.push({source: String(call.source()), target: String(call.target()),
                           position: String(call.position()), kind: String(call.kind())});
    });
    catalog.effectiveRules(server).edges(Probe.type('java.util.Set').of(id)).forEach(function (edge) {
        var call = edge.call();
        result.calls.push({source: String(call.source()), target: String(call.target()),
                           position: String(call.position()), kind: String(call.kind())});
    });
    catalog.effectiveModifiers(server, id).forEach(function (rule) {
        var paths = [];
        rule.paths().forEach(function (path) {
            if (path.chance() === 0 || path.tables().stream().anyMatch(function (test) { return !test.passes(id); })) return;
            var tests = [];
            path.tests().forEach(function (test) {
                tests.push({item: test.item() === null ? null : String(Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.getKey(test.item())),
                            present: Boolean(test.present())});
            });
            var parameters = [];
            path.parameters().forEach(function (test) {
                parameters.push({id: String(test.parameter().getName()), present: Boolean(test.matches()),
                                 type: test.type() === null ? null : String(test.type().getName())});
            });
            var draws = [];
            path.draws().forEach(function (draw) {
                draws.push({table: String(draw.table()), kind: String(draw.kind())});
            });
            paths.push({tests: tests, parameters: parameters, operation: String(path.operation()), chance: Number(path.chance()),
                        child: draws.length === 1 ? draws[0].table : null, draws: draws,
                        removedItem: path.removedItem() === null ? null : String(Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.getKey(path.removedItem()))});
        });
        var first = paths[0];
        result.rules.push({id: String(rule.id()), operation: first.operation, child: first.child, paths: paths});
    });
    result.itemIds = Object.keys(result.items).sort();
    return result;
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

Probe.lootModifierAudit = function (types) {
    var access = Probe.type('com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess');
    var launcher = Probe.type('cpw.mods.modlauncher.Launcher').INSTANCE;
    var key = Probe.type('cpw.mods.modlauncher.api.IEnvironment$Keys').AUDITTRAIL.get();
    var audit = launcher.environment().getProperty(key).get();
    var active = access.unsuspiciousblock$getLootModifierManager().unsuspiciousblock$rules();
    var result = [];
    active.forEach(function (id, modifier) {
        var name = types[String(id)];
        if (name === undefined) return;
        var layer = launcher.findLayerManager().get()
            .getLayer(Probe.type('cpw.mods.modlauncher.api.IModuleLayerManager$Layer').GAME).get();
        var loader = layer.findLoader(layer.modules().iterator().next().getName());
        var type = loader.getLoadedClass(name);
        if (!type.isInstance(modifier)) throw new Error('活跃实例类型有误 ' + id);
        var module = type.getModule();
        var reference = module.getLayer().configuration().findModule(module.getName());
        var activities = [];
        audit.getActivityFor(type.getName()).forEach(function (activity) { activities.push(String(activity.getActivityString())); });
        result.push({id: String(id), type: String(type.getName()), module: String(module.getName()),
            liveDefinition: type.isInstance(modifier), source: String(type.getProtectionDomain().getCodeSource().getLocation()),
            moduleSource: String(reference.get().reference().location().get()), activities: activities});
    });
    return result;
};

function activeLootModifier(modifierId) {
    var access = Probe.type('com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess');
    return access.unsuspiciousblock$getLootModifierManager().unsuspiciousblock$rules().get(Probe.id(modifierId));
}

Probe.lootInjectionSelectFixtureTables = function (modifierId, tableIds) {
    var ids = new (Probe.type('java.util.ArrayList'))();
    tableIds.forEach(function (id) { ids.add(Probe.id(id)); });
    Probe.type('com.meteorite.tools.lootprobe.LootProbe').selectFixtureTables(activeLootModifier(modifierId), ids);
    return true;
};

Probe.lootInjectionSetFixtureWeight = function (modifierId, weight) {
    Probe.type('com.meteorite.tools.lootprobe.LootProbe').setFixtureWeight(activeLootModifier(modifierId), weight);
    return true;
};

Probe.lootInjectionActiveOrder = function () {
    var access = Probe.type('com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierManagerAccess');
    var manager = access.unsuspiciousblock$getLootModifierManager();
    var ids = new (Probe.type('java.util.IdentityHashMap'))();
    manager.unsuspiciousblock$rules().forEach(function (id, modifier) { ids.put(modifier, String(id)); });
    var ordered = [];
    manager.getAllLootMods().forEach(function (modifier) {
        var id = ids.get(modifier);
        if (id === null) throw new Error('活跃 GLM 缺少资源 ID');
        ordered.push(String(id));
    });
    return ordered;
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

Probe.lootInjectionDraw = function (tableId, seed) {
    var id = Probe.id(tableId), loot = Probe.server().reloadableRegistries();
    var registries = Probe.type('net.minecraft.core.registries.Registries');
    var key = Probe.type('net.minecraft.resources.ResourceKey').create(registries.LOOT_TABLE, id);
    var origin = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams').ORIGIN;
    var chest = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets').CHEST;
    var position = new (Probe.type('net.minecraft.world.phys.Vec3'))(0, 100, 0);
    var params = new (Probe.type('net.minecraft.world.level.storage.loot.LootParams$Builder'))(Probe.server().overworld())
        .withParameter(origin, position).create(chest);
    var items = Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var result = [];
    loot.getLootTable(key).getRandomItems(params, seed === undefined ? 1 : seed).forEach(function (stack) {
        if (!stack.isEmpty()) result.push(String(items.getKey(stack.getItem())) + ':' + stack.getCount());
    });
    return result;
};

Probe.lootInjectionDrawSamples = function (tableId, start, end) {
    var counts = {};
    for (var index = start; index < end; index++) {
        var drops = Probe.lootInjectionDraw(tableId, (index + 1) * 2654435761);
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
