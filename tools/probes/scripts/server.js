Probe.lootModifierBridge = function() { return this.type('com.meteorite.tools.probe.server.LootModifierProbe'); };
Probe.archaeologyBridge = function() { return this.type('com.meteorite.tools.probe.server.ArchaeologyProbe'); };
Probe.catBridge = function() { return this.type('com.meteorite.tools.probe.server.CatProbe'); };
Probe.panningBridge = function() { return this.type('com.meteorite.tools.probe.server.PanningProbe'); };
Probe.server = function() { return this.type('net.neoforged.neoforge.server.ServerLifecycleHooks').getCurrentServer(); };
Probe.lootCatalogBridge = function() { return this.type('com.meteorite.tools.probe.server.LootCatalogProbe'); };
Probe.architectureBridge = function() { return this.type('com.meteorite.tools.probe.server.ArchitectureProbe'); };
Probe.benchmarkBridge = function() { return this.type('com.meteorite.tools.probe.server.BenchmarkProbe'); };
Probe.catalogGeneration = function() {
    return Number(this.lootCatalogBridge().generation());
};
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
    return Number(server.getCommands().performPrefixedCommand(
        server.createCommandSourceStack().withSuppressedOutput(), command));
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
    return JSON.parse(String(this.lootCatalogBridge().ready(this.id(table))));
};
Probe.journalBridge = function() { return this.type('com.meteorite.tools.probe.server.JournalProbe'); };
Probe.equipScan = function() {
    this.journalBridge().equipScan(this.player());
};
Probe.journal = function(table) {
    return JSON.parse(String(this.journalBridge().journal(this.player(), this.id(table))));
};
Probe.scanSnapshot = function(table, target) {
    var player = this.player(), inventory = player.getInventory();
    var pos = new (this.type('net.minecraft.core.BlockPos'))(target[0], target[1], target[2]);
    var registries = this.type('net.minecraft.core.registries.BuiltInRegistries');
    var block = JSON.parse(String(this.journalBridge().scanBlock(player, pos)));
    var state = this.journal(table);
    state.target = target;
    state.block = String(registries.BLOCK.getKey(player.serverLevel().getBlockState(pos).getBlock()));
    state.scanned = block === null ? null : block.scanned;
    state.pending = block === null ? null : block.pending;
    state.loot = block === null ? null : block.count;
    state.player = this.scenePlayerState();
    state.uuid = String(player.getUUID());
    state.generation = String(this.lootCatalogBridge().generation());
    var registry = registries.ITEM;
    state.inventory = [];
    for (var i = 0; i < inventory.getContainerSize(); i++) {
        var stack = inventory.getItem(i);
        if (!stack.isEmpty()) state.inventory.push({slot: i, id: String(registry.getKey(stack.getItem())), count: stack.getCount()});
    }
    var entities = player.serverLevel().getEntitiesOfClass(this.type('net.minecraft.world.entity.item.ItemEntity'),
        new (this.type('net.minecraft.world.phys.AABB'))(-6, 98, -6, 6, 107, 6)).iterator();
    state.drops = [];
    while (entities.hasNext()) {
        var drop = entities.next().getItem();
        state.drops.push({id: String(registry.getKey(drop.getItem())), count: drop.getCount()});
    }
    return state;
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
    var journal = this.journalBridge().prepareRestartMetadata(this.player(), this.id(table), entry);
    return {tick: this.ready().tick, journal: JSON.parse(String(journal))};
};
