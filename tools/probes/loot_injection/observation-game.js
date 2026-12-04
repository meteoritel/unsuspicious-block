Probe.observationDraws = function (tableId, seeds, raw) {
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
    var bound = new Builder(level).withParameter(params.ORIGIN, player.position())
        .withParameter(params.THIS_ENTITY, player).withLuck(player.getLuck()).create(sets.CHEST);
    return seeds.map(function (seed) {
        var output = [];
        function observe(stack) {
            if (stack.isEmpty()) return;
            var instrument = stack.get(components.INSTRUMENT);
            output.push({item: String(items.getKey(stack.getItem())), name: String(stack.getHoverName().getString()),
                count: Number(stack.getCount()), instrument: instrument === null ? null : String(instrument.getRegisteredName()),
                enchanted: Boolean(stack.isEnchanted())});
        }
        if (raw) table.getRandomItemsRaw(new Context(bound).withOptionalRandomSeed(seed).create(empty), observe);
        else table.getRandomItems(bound, seed).forEach(observe);
        return output;
    });
};
