var WikiJournal = {};

WikiJournal.blockLoot = function(x, y, z) {
    var pos = new (Probe.type('net.minecraft.core.BlockPos'))(x, y, z);
    // @java static JournalProbe#scanBlock(ServerPlayer,BlockPos) -> String
    var result = JSON.parse(String(Probe.journalBridge().scanBlock(Probe.player(), pos)));
    return result === null ? null : {scanned: result.scanned, count: result.count};
};

WikiJournal.takeChestLoot = function() {
    var client = Probe.client(), menu = client.screen.getMenu();
    var click = Probe.type('net.minecraft.world.inventory.ClickType');
    var slots = menu.getRowCount() * 9, moved = 0;
    for (var i = 0; i < slots; i++) {
        if (menu.getSlot(i).hasItem()) {
            client.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, click.QUICK_MOVE, client.player);
            moved++;
        }
    }
    return moved;
};

WikiJournal.annotate = function(table, entryId, text) {
    // @java static JournalProbe#annotate(ServerPlayer,ResourceLocation,String,String) -> void
    Probe.journalBridge().annotate(Probe.player(), Probe.id(table), entryId, text);
    return true;
};
