Probe.observationDraws = function (tableId, seeds, raw, hasPlayer) {
    var player = this.player();
    var level = player.serverLevel();
    var registries = this.type('net.minecraft.core.registries.Registries');
    var key = this.type('net.minecraft.resources.ResourceKey').create(registries.LOOT_TABLE, this.id(tableId));
    var table = this.server().reloadableRegistries().getLootTable(key);
    var params = this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams');
    var sets = this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets');
    var Builder = this.type('net.minecraft.world.level.storage.loot.LootParams$Builder');
    var Context = this.type('net.minecraft.world.level.storage.loot.LootContext$Builder');
    var empty = this.type('java.util.Optional').empty();
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var components = this.type('net.minecraft.core.component.DataComponents');
    var contextParams = new Builder(level).withParameter(params.ORIGIN, player.position()).withLuck(player.getLuck());
    if (hasPlayer) contextParams.withParameter(params.THIS_ENTITY, player);
    var bound = contextParams.create(sets.CHEST);
    return seeds.map(function (seed) {
        var output = [];
        function observe(stack) {
            if (stack.isEmpty()) return;
            var instrument = stack.get(components.INSTRUMENT);
            var enchantments = stack.get(components.ENCHANTMENTS);
            var levels = {};
            if (enchantments !== null) enchantments.entrySet().forEach(function (entry) {
                levels[String(entry.getKey().getRegisteredName())] = Number(entry.getIntValue());
            });
            output.push({item: String(items.getKey(stack.getItem())), name: String(stack.getHoverName().getString()),
                count: Number(stack.getCount()), instrument: instrument === null ? null : String(instrument.getRegisteredName()),
                enchantments: levels});
        }
        if (raw) table.getRandomItemsRaw(new Context(bound).withOptionalRandomSeed(seed).create(empty), observe);
        else table.getRandomItems(bound, seed).forEach(observe);
        return output;
    });
};

Probe.observationChest = function (x, y, z) {
    var Pos = this.type('net.minecraft.core.BlockPos');
    var chest = this.player().serverLevel().getBlockEntity(new Pos(x, y, z));
    if (chest === null) return null;
    var id = chest.getLootTable();
    var stacks = [];
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    if (id === null) {
        for (var slot = 0; slot < chest.getContainerSize(); slot++) {
            var stack = chest.getItem(slot);
            if (!stack.isEmpty()) stacks.push({item: String(items.getKey(stack.getItem())),
                name: String(stack.getHoverName().getString()), count: Number(stack.getCount())});
        }
    }
    return {pending: id === null ? null : String(id.location()), stacks: stacks};
};

Probe.observationHistograms = function (routes, seeds) {
    var probe = this, result = {};
    Object.keys(routes).forEach(function (name) {
        var route = routes[name], hits = {}, variants = {};
        var rows = probe.observationDraws(route[0], seeds, route[1], true);
        rows.forEach(function (stacks) {
            var items = {}, signatures = {};
            stacks.forEach(function (stack) {
                items[stack.item] = true;
                var levels = Object.keys(stack.enchantments).sort().map(function (id) {
                    return [id, stack.enchantments[id]];
                });
                var key = JSON.stringify([stack.item, stack.name, stack.instrument || '', levels]);
                signatures[key] = true;
            });
            Object.keys(items).forEach(function (item) { hits[item] = (hits[item] || 0) + 1; });
            Object.keys(signatures).forEach(function (key) { variants[key] = (variants[key] || 0) + 1; });
        });
        result[name] = {draws: rows.length, hits: hits, variants: variants};
    });
    return result;
};
