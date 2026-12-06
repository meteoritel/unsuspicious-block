function frequencyPlayer() {
    return Probe.server().getPlayerList().getPlayerByName('UsbProbe');
}

Probe.lootEvidenceKind = function (probability) {
    if (probability instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Exact')) return 'Exact';
    if (probability instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Interval')) return 'Interval';
    if (probability instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Baseline')) return 'Baseline';
    if (probability instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Sampled')) return 'Sampled';
    if (probability instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Unknown')) return 'Unknown';
    if (probability instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$NeedsCondition')) return 'NeedsCondition';
    if (probability instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Excluded')) return 'Excluded';
    throw new Error('Unrecognized probability ' + probability);
};

Probe.lootFrequencyChest = function (x, y, z) {
    var player = frequencyPlayer(), world = Probe.server().overworld();
    var pos = new (Probe.type('net.minecraft.core.BlockPos'))(x, y, z);
    var chest = world.getBlockEntity(pos), items = Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var id = chest.getLootTable();
    if (id === null) throw new Error('原生箱子缺少未展开的战利品表 ' + pos);
    chest.unpackLootTable(player);
    var result = [];
    for (var slot = 0; slot < chest.getContainerSize(); slot++) {
        var stack = chest.getItem(slot);
        if (!stack.isEmpty()) result.push(String(items.getKey(stack.getItem())));
    }
    return {table: String(id.location()), generated: chest.getLootTable() === null, items: result};
};

Probe.lootFrequencyBatch = function (table, xyz, actor, seeds) {
    var player = frequencyPlayer();
    var world = player.serverLevel(), registries = Probe.type('net.minecraft.core.registries.Registries');
    var key = Probe.type('net.minecraft.resources.ResourceKey').create(registries.LOOT_TABLE, Probe.id(table));
    var source = Probe.server().reloadableRegistries().getLootTable(key);
    var types = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams');
    var chest = Probe.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets').CHEST;
    var origin = new (Probe.type('net.minecraft.world.phys.Vec3'))(xyz[0], xyz[1], xyz[2]);
    var builder = new (Probe.type('net.minecraft.world.level.storage.loot.LootParams$Builder'))(world)
        .withParameter(types.ORIGIN, origin).withLuck(player.getLuck());
    if (actor) builder.withParameter(types.THIS_ENTITY, player);
    var params = builder.create(chest), items = Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    return seeds.map(function (seed) {
        var result = [];
        source.getRandomItems(params, seed).forEach(function (stack) {
            if (!stack.isEmpty()) result.push(String(items.getKey(stack.getItem())));
        });
        return result;
    });
};

Probe.lootFrequencyPosition = function () {
    var player = frequencyPlayer(), world = player.serverLevel(), pos = player.position();
    var BlockPos = Probe.type('net.minecraft.core.BlockPos');
    return {origin: [Number(pos.x()), Number(pos.y()), Number(pos.z())], dimension: String(world.dimension().location()),
            floor: String(world.getBiome(BlockPos.containing(pos)).getRegisteredName()),
            truncate: String(world.getBiome(new BlockPos(Math.trunc(pos.x()), Math.trunc(pos.y()), Math.trunc(pos.z()))).getRegisteredName())};
};

Probe.lootFrequencyBoundary = function (x, y, z, floorBiome, truncatedBiome) {
    var world = Probe.server().overworld(), BlockPos = Probe.type('net.minecraft.core.BlockPos');
    for (var dy = -3; dy <= 3; dy++) {
        for (var dz = -3; dz <= 3; dz++) {
            var floor = world.getBiome(new BlockPos(x, y + dy, z + dz));
            var truncated = world.getBiome(new BlockPos(x + 1, y + dy, z + dz));
            if (String(floor.getRegisteredName()) === floorBiome && String(truncated.getRegisteredName()) === truncatedBiome)
                return [x, y + dy, z + dz];
        }
    }
    return null;
};

Probe.lootFrequencyInput = function (table, assumptions, excluded, prepare) {
    var catalog = Probe.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var id = Probe.id(table), player = frequencyPlayer(), context = Probe.lootInjectionContext(player, id);
    if (context === null) throw new Error('目录未签发默认调用 ' + id);
    var ref = context.ref(), constraints = context.constraints(), previous = constraints.baselineInput();
    var probe = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.PlayerStateProbe');
    var optionType = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption');
    var captured = probe.probe(player, constraints, previous, context.context().host()).input();
    if (String(captured.environment()) !== 'CONCRETE') throw new Error('当前位置未签发具体场景: ' + table);
    var conditions = new (Probe.type('java.util.ArrayList'))(captured.enabledConditions());
    var disabledMods = new (Probe.type('java.util.ArrayList'))();
    excluded.forEach(function (source) { disabledMods.add(source); });
    constraints.conditions().forEach(function (option) {
        var key = String(option.id());
        for (var name in assumptions) {
            if (option.inverted() || key.indexOf('|assumption|' + name + '|') < 0) continue;
            conditions.remove(key);
            conditions.remove(optionType.negativeId(key));
            conditions.add(assumptions[name] ? key : optionType.negativeId(key));
        }
    });
    var selected = catalog.cachedStatus(player, ref, conditions, disabledMods, captured.params(),
        captured.environment(), true);
    if (selected.selected() === null) {
        if (!prepare) return null;
        var Ticket = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker$SimulationTicket');
        return {outcome: String(catalog.requestSimulation(player, ref, conditions,
            disabledMods, captured.params(), captured.environment(),
            new Ticket(1, ref)).outcome())};
    }
    // @java method SimulationConstraintCatalog#resolve(List,List,ScenarioParams,SimulationInput.Environment) -> Optional
    var input = constraints.resolve(conditions, disabledMods, captured.params(), captured.environment()).orElseThrow();
    var result = {generation: Number(ref.generation()),
        input: {key: String(selected.inputKey()), environment: String(input.environment()), conditions: []},
        items: {}, groups: {}};
    input.enabledConditions().forEach(function (condition) { result.input.conditions.push(String(condition)); });
    function evidence(probability) {
        return {kind: Probe.lootEvidenceKind(probability), value: Number(probability.lowerBound()),
                upper: Number(probability.upperBound())};
    }
    var Sampled = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Sampled');
    function measured(probability) {
        var value = evidence(probability);
        if (probability instanceof Sampled) {
            value.hits = Number(probability.hits());
            value.draws = Number(probability.draws());
        }
        return value;
    }
    var definition = selected.selected().table();
    result.excludedEntries = Boolean(definition.excludedEntries());
    definition.items().forEach(function (item) { result.items[String(item.id())] = measured(item.probability()); });
    definition.sourceGroups().forEach(function (source, probability) { result.groups[String(source)] = measured(probability); });
    return result;
};
