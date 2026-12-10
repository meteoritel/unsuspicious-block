Probe.lootSourceName = function (source) {
    // @java static CatalogClientProbe#sourceName(String) -> String
    return String(this.catalogClientBridge().sourceName(source));
};

Probe.lootClientQuickTakeChest = function () {
    var client = this.client(), player = client.player, menu = player.containerMenu;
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

Probe.lootClientBlockTarget = function (x, y, z) {
    var client = this.client(), hit = client.hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return client.screen === null && client.getOverlay() === null
        && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};

Probe.lootSelectScenario = function (table, expected) {
    // @java static ScenarioClientProbe#select(Minecraft,ResourceLocation,String) -> String
    return String(this.scenarioBridge().select(this.client(), this.id(table), JSON.stringify(expected)));
};

Probe.lootScenarioCards = function (table, expectedKey) {
    // @java static ScenarioClientProbe#cards(Minecraft,ResourceLocation,String) -> String
    return JSON.parse(String(this.scenarioBridge().cards(this.client(), this.id(table), expectedKey)));
};

Probe.lootGridSlot = function (name) {
    var nodes = this.layout().nodes.filter(function (node) {
        return node.name === name && node.visible && node.enabled;
    });
    if (nodes.length === 0) return -1;
    if (nodes.length !== 1) throw new Error('网格控件名称重复: ' + name);
    var node = nodes[0];
    // @java static JournalUiProbe#gridSlot(Minecraft,double,double) -> int
    return this.type('com.meteorite.tools.probe.client.JournalUiProbe').gridSlot(this.client(),
        node.x + node.width / 2, node.y + node.height / 2);
};

Probe.lootVisibleGrid = function () {
    var cells = this.lootUiFindGridCells();
    for (var i = 0; cells !== null && i < cells.cells.length; i++) {
        var point = cells.cells[i], view = this.lootUiReadGridPanelState(point.x, point.y);
        if (view !== null) return view;
    }
    return null;
};

Probe.lootCellTooltip = function (key) {
    var grid = this.lootVisibleGrid();
    var slot = grid === null ? null : grid.slots.find(function (cell) { return cell.key === key; });
    if (!slot) return null;
    var point = this.lootUiFindGridCells().cells[slot.index];
    return this.lootUiMeasureTooltipAt(point.x, point.y);
};

Probe.lootHasItemSearchResult = function (item) {
    // @java static JournalClientProbe#hasItemSearchResult(ResourceLocation) -> boolean
    return this.journalBridge().hasItemSearchResult(this.id(item));
};

Probe.lootItemUnlockToasts = function () {
    // @java static JournalClientProbe#itemUnlockToasts(Minecraft) -> String
    return JSON.parse(String(this.journalBridge().itemUnlockToasts(this.client())));
};

Probe.lootChatMessages = function () {
    // @java static JournalClientProbe#chatMessages(Minecraft) -> String
    return JSON.parse(String(this.journalBridge().chatMessages(this.client())));
};

Probe.lootJournalCommand = function (subcommand) {
    this.client().player.connection.sendCommand('usb journal ' + subcommand);
    return true;
};

Probe.lootCommandMessage = function (key, args) {
    var component = this.type('net.minecraft.network.chat.Component');
    return String((args.length === 0 ? component.translatable(key) : component.translatable(key, args[0])).getString());
};

Probe.lootIntroItems = function () {
    // @java static JournalUiProbe#introItems(Minecraft) -> String
    return JSON.parse(String(this.type('com.meteorite.tools.probe.client.JournalUiProbe').introItems(this.client())));
};
