Probe.placeLootrChest = function(x, y, z, table, seed) {
    var level = this.player().serverLevel();
    var pos = new (this.type('net.minecraft.core.BlockPos'))(x, y, z);
    var state = this.type('net.minecraft.core.registries.BuiltInRegistries').BLOCK
        .get(this.id('lootr:lootr_chest')).defaultBlockState();
    level.setBlockAndUpdate(pos, state);
    var provider = level.getBlockEntity(pos);
    var key = this.type('net.minecraft.resources.ResourceKey').create(
        this.type('net.minecraft.core.registries.Registries').LOOT_TABLE, this.id(table));
    provider.setLootTable(key, Number(seed));
    return {placed: true, pos: [x, y, z], table: table};
};

Probe.inspectLootrReuse = function(x, y, z) {
    var player = this.player(), level = player.serverLevel();
    var pos = new (this.type('net.minecraft.core.BlockPos'))(x, y, z);
    var provider = level.getBlockEntity(pos);
    var api = this.type('noobanidus.mods.lootr.common.api.LootrAPI');
    var first = api.getInventory(provider, player);
    var again = api.getInventory(provider, player);
    var identity = this.type('java.lang.System').identityHashCode;
    // @java static ArchaeologyProbe#tracksGeneratedLoot(Container) -> boolean
    return {
        same: identity(first) === identity(again),
        tracking: this.archaeologyBridge().tracksGeneratedLoot(first)
    };
};
