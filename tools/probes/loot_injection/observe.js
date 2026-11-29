Probe.lootInjection = function (tableId) {
    var catalog = Probe.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var worker = Probe.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker');
    var id = Probe.id(tableId), table = catalog.displayTable(id);
    var result = {busy: worker.get().isBusy(), generation: Number(catalog.currentGenerationId()), rules: [],
                  status: table === null ? null : String(table.evaluationStatus()), items: {}, children: {}};
    function describe(probability) {
        return [Number(probability.lowerBound()), Number(probability.upperBound())];
    }
    if (table !== null) {
        table.items().forEach(function (entry) { result.items[String(entry.id())] = describe(entry.probability()); });
        table.childTableProbabilities().forEach(function (entry) {
            result.children[String(entry.tableId())] = describe(entry.probability());
        });
    }
    catalog.effectiveModifiers(Probe.server(), id).forEach(function (rule) {
        result.rules.push({id: String(rule.id()), operation: String(rule.operation()),
                           child: rule.child() === null ? null : String(rule.child())});
    });
    result.itemIds = Object.keys(result.items).sort();
    return result;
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

Probe.lootInjectionTicks = function () {
    var server = Probe.server(), id = Probe.type('java.util.UUID').fromString('00000001-0000-0002-0000-000300000004');
    var entity = server.overworld().getEntity(id);
    return {server: Number(server.getTickCount()), entity: entity === null ? null : Number(entity.tickCount)};
};

Probe.lootInjectionDraw = function (tableId) {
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
    loot.getLootTable(key).getRandomItems(params, 1).forEach(function (stack) {
        if (!stack.isEmpty()) result.push(String(items.getKey(stack.getItem())) + ':' + stack.getCount());
    });
    return result;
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
