Probe.archStack = function(id, count) {
    var ItemStack = this.type('net.minecraft.world.item.ItemStack');
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    return new ItemStack(items.get(this.id(id)), count);
};

Probe.archItemId = function(stack) {
    return String(this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.getKey(stack.getItem()));
};

Probe.archPrepareBox = function(offhand) {
    var player = this.player();
    var hand = this.type('net.minecraft.world.InteractionHand');
    var components = this.type('net.minecraft.core.component.DataComponents');
    var contents = this.type('net.minecraft.world.item.component.ItemContainerContents');
    var items = new (this.type('java.util.ArrayList'))();
    items.add(this.archStack('minecraft:totem_of_undying', 1));
    items.add(this.archStack('minecraft:stone', 1));
    var box = this.archStack('unsuspiciousblock:specimen_box', 1);
    box.set(components.CONTAINER, contents.fromItems(items));

    player.closeContainer();
    player.getInventory().clearContent();
    player.getInventory().selected = 0;
    if (offhand) {
        player.setItemInHand(hand.MAIN_HAND, this.type('net.minecraft.world.item.ItemStack').EMPTY);
        player.setItemInHand(hand.OFF_HAND, box);
    } else {
        player.setItemInHand(hand.MAIN_HAND, box);
    }
    player.inventoryMenu.broadcastChanges();
    this.archBox = box;
    this.archBoxSlot = offhand ? 40 : 0;
    return true;
};

Probe.archConsumeBoxTotem = function() {
    return JSON.parse(String(this.archaeologyBridge().consumeBoxTotem(this.player(), this.archBox, this.archBoxSlot)));
};

Probe.archOpenSmithing = function(full) {
    var player = this.player();
    var inventory = player.getInventory();
    player.closeContainer();
    inventory.clearContent();
    if (full) {
        for (var index = 0; index < 36; index++) inventory.setItem(index, this.archStack('minecraft:cobblestone', 64));
    }
    var pos = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1);
    this.command('setblock 0 100 1 minecraft:smithing_table');
    var level = player.serverLevel();
    player.openMenu(level.getBlockState(pos).getMenuProvider(level, pos));
    var menu = player.containerMenu;
    menu.getSlot(0).set(this.archStack('unsuspiciousblock:base_page', 1));
    menu.getSlot(1).set(this.archStack('minecraft:book', 1));
    menu.getSlot(2).set(this.archStack('unsuspiciousblock:lost_page', 1));
    return menu.getSlot(3).hasItem();
};

Probe.archTakeSmithing = function(mode) {
    return JSON.parse(String(this.archaeologyBridge().takeSmithing(this.player(), mode)));
};

Probe.archBreakBone = function(enchanted) {
    this.command('setblock 0 100 1 minecraft:bone_block');
    var pos = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1);
    return JSON.parse(String(this.archaeologyBridge().breakBone(this.player(), pos, enchanted)));
};

Probe.archPottery = function() {
    this.command('setblock 0 100 1 unsuspiciousblock:pottery_wheel');
    var pos = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1);
    return String(this.archaeologyBridge().preparePottery(this.player().serverLevel(), pos));
};

Probe.archPotteryResult = function() {
    var pos = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1);
    return JSON.parse(String(this.archaeologyBridge().potteryResult(this.player().serverLevel(), pos)));
};

Probe.archPrepareMerchant = function() {
    return JSON.parse(String(this.catBridge().prepareMerchant(this.player().serverLevel())));
};

Probe.archMerchantOccupied = function() {
    return this.catBridge().merchantOccupied(this.player().serverLevel());
};

Probe.archCatalogTable = function(path) {
    var id = this.id(path);
    var captured = JSON.parse(String(this.lootCatalogBridge().architectureTable(id)));
    var server = this.server();
    var keys = this.type('net.minecraft.core.registries.Registries');
    var key = this.type('net.minecraft.resources.ResourceKey').create(keys.LOOT_TABLE, id);
    var loot = server.reloadableRegistries().getLootTable(key);
    var builder = new (this.type('net.minecraft.world.level.storage.loot.LootParams$Builder'))(server.overworld());
    builder.withParameter(this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams').ORIGIN,
        new (this.type('net.minecraft.world.phys.Vec3'))(0.5, 100, 0.5));
    var params = builder.create(this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets').ARCHAEOLOGY);
    var generated = {};
    for (var index = 0; index < 24; index++) {
        var drops = loot.getRandomItems(params, index + 1).iterator();
        while (drops.hasNext()) generated[this.archItemId(drops.next())] = true;
    }
    captured.drops = Object.keys(generated).sort();
    return captured;
};

Probe.graphProjection = function(path) {
    var bridge = this.architectureBridge();
    var session = bridge.prepareProjection(this.server(), this.id(path));
    return function() { return bridge.project(session); };
};

Probe.graphFacts = function(result) {
    var items = [], iterator = result.items().iterator();
    while (iterator.hasNext()) items.push(String(iterator.next().id()));
    return {items: items.sort(), paths: items.length === 0 ? 0 : Number(result.items().getFirst().acquisitionPaths().size())};
};

Probe.archProjectGraph = function(path) {
    return JSON.parse(String(this.lootCatalogBridge().publishedGraph(this.id(path))));
};

Probe.archTradeOffers = function() {
    return JSON.parse(String(this.catBridge().tradeOffers(this.server().overworld())));
};

Probe.archLedgerDeadline = function() {
    this.archLedger = JSON.parse(String(this.panningBridge().ledgerDeadline(this.player().serverLevel())));
    return this.archLedger.registered;
};

Probe.archLedgerExpired = function() {
    return this.panningBridge().ledgerExpired(this.player().serverLevel(), this.archLedger.id, this.archLedger.baseline);
};

Probe.archCatalogState = function() {
    return JSON.parse(String(this.lootCatalogBridge().architectureState(this.server(), this.id('usb_probe:archaeology/architecture_ordered'))));
};

Probe.archWriteLegacyState = function(folder) {
    var UUID = this.type('java.util.UUID');
    var Compound = this.type('net.minecraft.nbt.CompoundTag');
    var NbtIo = this.type('net.minecraft.nbt.NbtIo');
    var Paths = this.type('java.nio.file.Paths');
    var version = this.type('net.minecraft.SharedConstants').getCurrentVersion().getDataVersion().getVersion();
    var merchantId = UUID.fromString('8211ac00-6b06-4d93-9ea0-8201b3f6c581');
    var shimmerId = UUID.fromString('bd148693-e0b8-4c3f-a1c7-b97cb7ad67aa');

    function write(name, data) {
        var outer = new Compound();
        outer.put('data', data);
        outer.putInt('DataVersion', version);
        NbtIo.writeCompressed(outer, Paths.get(folder, name));
    }

    var merchant = new Compound();
    merchant.putUUID('active_merchant', merchantId);
    merchant.putLong('next_attempt', this.server().overworld().getGameTime() + 200);
    write('unsuspiciousblock_merchant_cat.dat', merchant);
    var shimmer = new Compound();
    var entry = new Compound();
    var entries = new (this.type('net.minecraft.nbt.ListTag'))();
    entry.putUUID('uuid', shimmerId);
    entry.putLong('pos', new (this.type('net.minecraft.core.BlockPos'))(500, 100, 500).asLong());
    entries.add(entry);
    shimmer.put('entries', entries);
    write('unsuspiciousblock_shimmer.dat', shimmer);
    return true;
};

Probe.archReadLegacyState = function() {
    return JSON.parse(String(this.catBridge().legacyState(this.server().overworld(), 'bd148693-e0b8-4c3f-a1c7-b97cb7ad67aa')));
};

'core architecture installed';
