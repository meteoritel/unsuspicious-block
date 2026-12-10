Probe.observationDraws = function (tableId, seeds, raw, luck) {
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
    var contextParams = new Builder(level).withParameter(params.ORIGIN, player.position())
        .withParameter(params.THIS_ENTITY, player).withLuck(luck === undefined ? player.getLuck() : luck);
    var bound = contextParams.create(sets.CHEST);
    return seeds.map(function (seed) {
        var output = [];
        function observe(stack) {
            if (stack.isEmpty()) return;
            var instrument = stack.get(components.INSTRUMENT);
            var enchantments = stack.get(components.STORED_ENCHANTMENTS);
            if (enchantments === null || enchantments.isEmpty()) enchantments = stack.get(components.ENCHANTMENTS);
            var levels = {};
            if (enchantments !== null) enchantments.entrySet().forEach(function (entry) {
                levels[String(entry.getKey().getRegisteredName())] = Number(entry.getIntValue());
            });
            var stew = stack.get(components.SUSPICIOUS_STEW_EFFECTS), effects = [];
            if (stew !== null) stew.effects().forEach(function (entry) {
                effects.push([String(entry.effect().unwrapKey().orElseThrow().location()), Number(entry.duration())]);
            });
            effects.sort(function (left, right) { return left[0].localeCompare(right[0]); });
            var patch = stack.getComponentsPatch(), named = false;
            patch.entrySet().forEach(function (entry) {
                if (entry.getKey() === components.CUSTOM_NAME || entry.getKey() === components.ITEM_NAME) named = true;
            });
            output.push({item: String(items.getKey(stack.getItem())), name: String(stack.getHoverName().getString()), named: named,
                count: Number(stack.getCount()), instrument: instrument === null ? null : String(instrument.getRegisteredName()),
                enchantments: levels, stew: effects});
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
        var route = routes[name], hits = {}, identities = {}, variants = {};
        var rows = probe.observationDraws(route[0], seeds, route[1], route[2]);
        rows.forEach(function (stacks) {
            var items = {}, visible = {}, signatures = {};
            stacks.forEach(function (stack) {
                items[stack.item] = true;
                var identity = JSON.stringify([stack.item, stack.named ? stack.name : '']);
                visible[identity] = true;
                var levels = Object.keys(stack.enchantments).sort().map(function (id) {
                    return [id, stack.enchantments[id]];
                });
                var key = JSON.stringify([stack.item, stack.named ? stack.name : '', stack.instrument || '', levels, stack.stew]);
                signatures[key] = true;
            });
            Object.keys(items).forEach(function (item) { hits[item] = (hits[item] || 0) + 1; });
            Object.keys(visible).forEach(function (key) { identities[key] = (identities[key] || 0) + 1; });
            Object.keys(signatures).forEach(function (key) { variants[key] = (variants[key] || 0) + 1; });
        });
        result[name] = {draws: rows.length, hits: hits, identities: identities, variants: variants};
    });
    return result;
};

Probe.observationActiveOrder = function (ids) {
    var types = this.type('java.util.IdentityHashMap');
    // @java static LootModifierProbe#active() -> Map
    var idsToModifiers = this.lootModifierBridge().active();
    var modify = this.type('com.meteorite.tools.lootprobe.ObservedFilter');
    var selected = new types();
    for (var i = 0; i < ids.length; i++) {
        var id = ids[i];
        var instance = idsToModifiers.get(this.id(id));
        if (instance === null) throw new Error('未找到当前 GLM ' + id);
        selected.put(instance, {id: id, operation: instance instanceof modify ? 'filter' : 'append'});
    }
    var order = [];
    // @java static LootModifierProbe#activeOrder() -> List
    this.lootModifierBridge().activeOrder().forEach(function (id) {
        var entry = selected.get(idsToModifiers.get(Probe.id(String(id))));
        if (entry !== null) order.push(entry);
    });
    return order;
};

Probe.observationEquipTools = function () {
    var player = this.player();
    var vanillaItems = this.type('net.minecraft.world.item.Items');
    var ItemStack = this.type('net.minecraft.world.item.ItemStack');
    player.getInventory().setItem(0, new ItemStack(vanillaItems.BRUSH));
    player.getInventory().setItem(1, this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id('unsuspiciousblock:archaeology_journal')).getDefaultInstance());
    player.getInventory().selected = 0;
    player.inventoryMenu.broadcastChanges();
    return true;
};

Probe.observationBrushState = function (x, y, z) {
    var level = this.player().serverLevel();
    var pos = new (this.type('net.minecraft.core.BlockPos'))(x, y, z);
    var be = level.getBlockEntity(pos);
    var Brushable = this.type('net.minecraft.world.level.block.entity.BrushableBlockEntity');
    return be instanceof Brushable;
};

Probe.observationDropsNear = function (x, y, z) {
    var level = this.player().serverLevel();
    var box = new (this.type('net.minecraft.world.phys.AABB'))(x - 1.5, y - 1, z - 1.5, x + 2.5, y + 3, z + 2.5);
    var entities = level.getEntitiesOfClass(this.type('net.minecraft.world.entity.item.ItemEntity'), box);
    return Number(entities.size());
};

Probe.observationChestSeedMatch = function (tableId, seeds) {
    var player = this.player(), level = player.serverLevel();
    var registries = this.type('net.minecraft.core.registries.Registries');
    var key = this.type('net.minecraft.resources.ResourceKey').create(registries.LOOT_TABLE, this.id(tableId));
    var table = this.server().reloadableRegistries().getLootTable(key);
    var params = this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams');
    var sets = this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets');
    var Builder = this.type('net.minecraft.world.level.storage.loot.LootParams$Builder');
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var components = this.type('net.minecraft.core.component.DataComponents');
    var bound = new Builder(level).withParameter(params.ORIGIN, player.position())
        .withParameter(params.THIS_ENTITY, player).withLuck(player.getLuck()).create(sets.CHEST);
    var seen = {}, picked = [];
    for (var i = 0; i < seeds.length; i++) {
        var seed = seeds[i], drops = table.getRandomItems(bound, seed);
        var added = false;
        drops.forEach(function (stack) {
            if (stack.isEmpty()) return;
            var itemId = String(items.getKey(stack.getItem()));
            var instrument = stack.get(components.INSTRUMENT);
            var keyId = itemId + '|' + (instrument === null ? '' : String(instrument.getRegisteredName()));
            if ((itemId === 'minecraft:goat_horn' || itemId === 'minecraft:suspicious_stew'
                 || itemId === 'minecraft:enchanted_book' || itemId === 'minecraft:book') && !seen[keyId]) {
                seen[keyId] = true;
                added = true;
            }
        });
        if (added) picked.push(seed);
    }
    return picked;
};
Probe.lootProgressNbt = function (snbt, table) {
    // @java static JournalProbe#readProgressNbt(String,ResourceLocation) -> String
    return JSON.parse(String(this.type('com.meteorite.tools.probe.server.JournalProbe').readProgressNbt(snbt, this.id(table))));
};
