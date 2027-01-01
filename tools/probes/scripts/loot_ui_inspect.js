// 读取复合 Debug 战利品表与活动界面的实际状态。

Probe.lootUiBlockTarget = function(x, y, z) {
    var client = this.client();
    var hit = client.hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return client.screen === null && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};

Probe.lootUiBrushState = function(x, y, z) {
    var pos = new (this.type('net.minecraft.core.BlockPos'))(x, y, z);
    return JSON.parse(String(this.archaeologyBridge().brushState(this.player().serverLevel(), pos)));
};

Probe.lootUiGiveBrushAndJournal = function() {
    var player = this.player();
    var vanillaItems = this.type('net.minecraft.world.item.Items');
    var ItemStack = this.type('net.minecraft.world.item.ItemStack');
    player.getInventory().setItem(0, new ItemStack(vanillaItems.BRUSH));
    player.getInventory().setItem(1, this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id('unsuspiciousblock:archaeology_journal')).getDefaultInstance());
    player.getInventory().selected = 0;
    player.inventoryMenu.broadcastChanges();
    return true;
};

Probe.lootUiDroppedItems = function(x, y, z) {
    var level = this.player().serverLevel();
    var box = new (this.type('net.minecraft.world.phys.AABB'))(x - 1.5, y - 1, z - 1.5, x + 2.5, y + 3, z + 2.5);
    var entities = level.getEntitiesOfClass(this.type('net.minecraft.world.entity.item.ItemEntity'), box);
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var found = [];
    entities.forEach(function(entity) {
        var stack = entity.getItem();
        if (!stack.isEmpty()) found.push(String(items.getKey(stack.getItem())) + ':' + Number(stack.getCount()));
    });
    return found;
};

/* ===== 服务端能力 ===== */

Probe.lootUiNaturalPreset = function(table, preview) {
    return JSON.parse(String(this.lootCatalogBridge().naturalPreset(this.player(), this.id(table), preview)));
};

Probe.lootUiGiveJournal = function() {
    var player = this.player();
    player.getInventory().setItem(1, this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id('unsuspiciousblock:archaeology_journal')).getDefaultInstance());
    player.getInventory().selected = 0;
    player.inventoryMenu.broadcastChanges();
    return true;
};

/* ===== 客户端 ===== */

Probe.lootUiSwitchLanguage = function(langCode) {
    var client = this.client();
    client.options.languageCode = String(langCode);
    client.getLanguageManager().setSelected(String(langCode));
    client.options.save();
    this.lootUiLangFuture = client.reloadResourcePacks();
    return true;
};

Probe.lootUiChestStacks = function() {
    var menu = this.client().player.containerMenu;
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var stacks = [];
    for (var i = 0; i < 27 && i < menu.slots.size(); i++) {
        var stack = menu.getSlot(i).getItem();
        if (!stack.isEmpty()) {
            stacks.push({slot: i, id: String(items.getKey(stack.getItem())), count: Number(stack.getCount())});
        }
    }
    return stacks;
};

Probe.lootUiQuickTakeOpenChest = function() {
    var client = this.client();
    var player = client.player;
    var menu = player.containerMenu;
    var ClickType = this.type('net.minecraft.world.inventory.ClickType');
    var took = 0;
    for (var i = 0; i < 27 && i < menu.slots.size(); i++) {
        if (menu.getSlot(i).hasItem()) {
            client.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, player);
            took++;
        }
    }
    return took;
};

Probe.lootUiLanguageState = function() {
    var client = this.client();
    return {
        selected: String(client.getLanguageManager().getSelected()),
        overlay: client.getOverlay() !== null,
        done: this.lootUiLangFuture == null ? true : Boolean(this.lootUiLangFuture.isDone())
    };
};

Probe.journalUiBridge = function() { return this.type('com.meteorite.tools.probe.client.JournalUiProbe'); };

Probe.lootUiFindGridCells = function() {
    return JSON.parse(String(this.journalUiBridge().gridCells(this.client())));
};

Probe.lootUiReadGridPageBatch = function() {
    return JSON.parse(String(this.journalUiBridge().gridPageBatch(this.client())));
};

Probe.lootUiReadGridPanelState = function(x, y) {
    return JSON.parse(String(this.journalUiBridge().gridAt(this.client(), x, y)));
};

Probe.lootUiTurnGridPage = function(direction) {
    var cells = this.lootUiFindGridCells();
    if (cells === null || cells.cells.length === 0) return false;
    var c = cells.cells[0];
    return Boolean(this.client().screen.mouseScrolled(c.x, c.y, 0, Number(direction)));
};

Probe.lootUiScenarioSnapshot = function(tableId) {
    return JSON.parse(String(this.scenarioBridge().snapshot(this.id(tableId))));
};
