var WikiJournal = {};

WikiJournal.blockLoot = function(x, y, z) {
    var player = Probe.player(), Pos = Probe.type('net.minecraft.core.BlockPos');
    var block = player.serverLevel().getBlockEntity(new Pos(x, y, z));
    if (block === null) return null;
    // @java method BrushableBlockEntityMixin#unsuspiciousblock$getItem() -> ItemStack
    return {scanned: block.unsuspiciousblock$isScanner(player.getUUID()),
        count: Number(block.unsuspiciousblock$getItem().getCount())};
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
    var handler = Probe.type('com.meteorite.unsuspiciousblock.core.network.journal.JournalLogHandler');
    var Note = Probe.type('com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogNotePayload');
    var UUID = Probe.type('java.util.UUID');
    // @java new UpdateJournalLogNotePayload(UUID,ResourceLocation,UUID,String)
    // @java static JournalLogHandler#handleUpdateNote(ServerPlayer,UpdateJournalLogNotePayload) -> void
    handler.handleUpdateNote(Probe.player(), new Note(UUID.randomUUID(), Probe.id(table), UUID.fromString(entryId), text));
    return true;
};
