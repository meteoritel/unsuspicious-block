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
    return {block: this.sceneBlocks([[x, y, z]])[0], pos: [x, y, z], table: table};
};

// 取物前后分属两个 RPC，用对象身份分配本次脚本内的编号，避免哈希碰撞。
var lootrInventories = new (Probe.type('java.util.IdentityHashMap'))();
Probe.lootrInventory = function(x, y, z) {
    var player = this.player(), level = player.serverLevel();
    var pos = new (this.type('net.minecraft.core.BlockPos'))(x, y, z);
    var provider = level.getBlockEntity(pos);
    var api = this.type('noobanidus.mods.lootr.common.api.LootrAPI');
    var inventory = api.getInventory(provider, player);
    if (!lootrInventories.containsKey(inventory)) {
        lootrInventories.put(inventory, lootrInventories.size() + 1);
    }
    var snapshot = JSON.parse(String(this.archaeologyBridge().inventorySnapshot(player, inventory)));
    snapshot.inventoryId = Number(lootrInventories.get(inventory));
    snapshot.tick = Number(this.server().getTickCount());
    return snapshot;
};
