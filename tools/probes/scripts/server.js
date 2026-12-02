Probe.server = function() { return this.type('net.neoforged.neoforge.server.ServerLifecycleHooks').getCurrentServer(); };
Probe.player = function() { return this.server().getPlayerList().getPlayerByName('UsbProbe'); };
Probe.artifact = function() {
    var mod = this.type('net.neoforged.fml.ModList').get().getModFileById('unsuspiciousblock');
    return {path: String(mod.getFile().getFilePath().toAbsolutePath()),
            minecraft: String(this.server().getServerVersion()),
            players: this.server().getPlayerList().getPlayerCount()};
};
Probe.ready = function() {
    var player = this.player();
    return {player: player !== null, uuid: player === null ? null : String(player.getUUID()),
            tick: Number(this.server().getTickCount())};
};
'server installed';

Probe.id = function(value) { return this.type('net.minecraft.resources.ResourceLocation').parse(value); };
Probe.command = function(command) {
    var server = this.server();
    server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
    return true;
};
Probe.sceneChunks = function(chunks) {
    var level = this.server().overworld(), ChunkPos = this.type('net.minecraft.world.level.ChunkPos');
    var forced = Object.create(null), iterator = level.getForcedChunks().iterator();
    while (iterator.hasNext()) forced[String(iterator.nextLong())] = true;
    return chunks.map(function(chunk) {
        var x = chunk[0], z = chunk[1];
        return {x: x, z: z, forced: forced[String(ChunkPos.asLong(x, z))] === true, loaded: level.hasChunk(x, z)};
    });
};
Probe.releaseSceneChunks = function(chunks) {
    var level = this.server().overworld();
    chunks.forEach(function(chunk) { level.setChunkForced(chunk[0], chunk[1], false); });
    return true;
};
Probe.sceneBlocks = function(positions) {
    var level = this.server().overworld(), Pos = this.type('net.minecraft.core.BlockPos');
    var registry = this.type('net.minecraft.core.registries.BuiltInRegistries').BLOCK;
    return positions.map(function(xyz) {
        return String(registry.getKey(level.getBlockState(new Pos(xyz[0], xyz[1], xyz[2])).getBlock()));
    });
};
Probe.sceneLanding = function(xyz) {
    var level = this.server().overworld(), Pos = this.type('net.minecraft.core.BlockPos');
    var pos = Pos.containing(xyz[0], xyz[1], xyz[2]);
    if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return {loaded: false, supported: false, clear: false};
    var below = pos.below(), head = pos.above();
    return {loaded: true,
        supported: level.getBlockState(below).isFaceSturdy(level, below,
            this.type('net.minecraft.core.Direction').UP),
        clear: level.getBlockState(pos).isAir() && level.getBlockState(head).isAir()};
};
Probe.scenePlayerState = function() {
    var player = this.player();
    var state = this.playerPose(player);
    state.onGround = player.onGround();
    state.alive = player.isAlive();
    state.tick = Number(this.server().getTickCount());
    return state;
};
Probe.capturePlayerState = function() {
    var player = this.player();
    var state = this.playerPose(player);
    state.gameMode = String(player.gameMode.getGameModeForPlayer().getName());
    return state;
};
Probe.restorePlayerState = function(state) {
    var player = this.player(), before = this.capturePlayerState();
    if (before.dimension !== state.dimension || before.position.join() !== state.position.join()
            || before.rotation.join() !== state.rotation.join()) {
        this.command('execute in ' + state.dimension + ' run tp UsbProbe ' +
            state.position.concat(state.rotation).map(function(value) { return value.toFixed(6); }).join(' '));
    }
    if (before.gameMode !== state.gameMode) this.command('gamemode ' + state.gameMode + ' UsbProbe');
    if (before.health !== state.health && player.isAlive()) player.setHealth(state.health);
    return true;
};
Probe.catalogReady = function(table) {
    var catalog = this.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var id = this.id(table);
    var definition = catalog.staticTable(id);
    return {tracked: catalog.tracked(id), exists: definition !== null,
            generation: Number(catalog.currentGenerationId())};
};
Probe.equipScan = function(table) {
    var player = this.player();
    player.getInventory().clearContent();
    player.getInventory().selected = 0;
    var items = this.type('com.meteorite.unsuspiciousblock.core.item.ModItems');
    var stack = this.type('net.minecraft.world.item.ItemStack');
    var hand = this.type('net.minecraft.world.InteractionHand');
    player.setItemInHand(hand.MAIN_HAND, new stack(items.SUSPICIOUS_READER));
    player.setItemInHand(hand.OFF_HAND, new stack(items.ARCHAEOLOGICAL_SHOVEL));
    player.getInventory().setItem(1, new stack(items.ARCHAEOLOGY_JOURNAL));
    player.inventoryMenu.broadcastChanges();
    return this.scanState(table);
};
Probe.journal = function(table) {
    var player = this.player();
    var state = this.type('com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder').getState(player);
    var logs = this.type('com.meteorite.unsuspiciousblock.core.world.JournalLogStorage').getPlayerState(this.server(), player.getUUID());
    return this.serverJournalSnapshot(state, logs, table);
};
Probe.scanState = function(table) {
    var player = this.player();
    var pos = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1);
    var block = player.serverLevel().getBlockEntity(pos);
    var result = this.journal(table);
    result.scanned = block !== null && block.unsuspiciousblock$isScanner(player.getUUID());
    result.pending = block !== null && block.unsuspiciousblock$pendingJournal().current() !== null;
    result.loot = block === null ? 0 : Number(block.unsuspiciousblock$getItem().getCount());
    result.iron = this.inventoryCount('minecraft:iron_ingot');
    result.emerald = this.inventoryCount('minecraft:emerald');
    result.coins = this.inventoryCount('unsuspiciousblock:ancient_coin');
    return result;
};
Probe.inventoryCount = function(itemId) {
    var item = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id(itemId));
    var inventory = this.player().getInventory();
    var total = 0;
    for (var i = 0; i < inventory.getContainerSize(); i++) { var stack = inventory.getItem(i); if (stack.is(item)) total += Number(stack.getCount()); }
    return total;
};

Probe.resetCat = function() {
    this.player().getInventory().clearContent();
    this.player().inventoryMenu.broadcastChanges();
    this.command('execute as UsbProbe run usb cat reset');
    return true;
};
Probe.cleanArena = function() {
    var player = this.player();
    player.releaseUsingItem();
    player.getInventory().clearContent();
    player.inventoryMenu.broadcastChanges();
    var drops = this.server().overworld().getEntitiesOfClass(this.type('net.minecraft.world.entity.item.ItemEntity'),
        new (this.type('net.minecraft.world.phys.AABB'))(-6,98,-6,6,107,6)).iterator();
    while (drops.hasNext()) drops.next().discard();
    this.command('execute in minecraft:overworld run function usb_probe:arena/clear');
    player.clearFire();
    return true;
};
Probe.prepareRestartMetadata = function(table, entry) {
    var handler = this.type('com.meteorite.unsuspiciousblock.core.network.journal.JournalLogHandler');
    var Note = this.type('com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogNotePayload');
    var Retention = this.type('com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogRetentionPayload');
    var Action = this.type('com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogRetentionPayload$Action');
    var uuid = this.type('java.util.UUID');
    handler.handleUpdateNote(this.player(), new Note(uuid.randomUUID(), this.id(table), uuid.fromString(entry), 'Probe recovery note'));
    handler.handleUpdateRetention(this.player(), new Retention(uuid.randomUUID(), this.id(table), Action.SET_LIMIT, 7));
    return this.journal(table);
};
