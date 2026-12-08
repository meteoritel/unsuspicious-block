Probe.relicsRevealRow = function (label, mod) {
    // @java static ScenarioClientProbe#revealRow(Minecraft,String,String) -> String
    return JSON.parse(String(this.scenarioBridge().revealRow(this.client(), label, mod)));
};

Probe.relicsQueueProgress = function (table) {
    // @java static LootCatalogProbe#progress(ResourceLocation) -> String
    var state = JSON.parse(String(this.lootCatalogBridge().progress(this.id(table))));
    return {generation: state.generation, busy: state.busy, pending: state.prewarm.pending,
            queued: state.prewarm.queued, measured: state.measured};
};

Probe.relicsOverlayOptionTooltip = function (label) {
    var rows = this.layout().nodes.filter(function (node) {
        return node.kind === 'ROW' && node.visible && node.clip.width > 0 && node.clip.height > 0;
    });
    for (var i = 0; i < rows.length; i++) {
        var clip = rows[i].clip;
        var tooltip = this.lootUiMeasureTooltipAt(clip.x + clip.width / 2, clip.y + clip.height / 2);
        if (tooltip.hasTooltip && tooltip.textLines.indexOf(label) >= 0) return tooltip;
    }
    throw new Error('场景浮层缺少可见选项: ' + label);
};

Probe.relicsPointClick = function (point) {
    this.movePointer(point.x, point.y);
    var press, release;
    try { press = this.pointer('press', point); }
    finally { release = this.pointer('release', point); }
    return {press: press, release: release};
};

Probe.relicsSendConditions = function (table, ticket, conditions) {
    var list = new (this.type('java.util.ArrayList'))();
    conditions.forEach(function (condition) { list.add(condition); });
    // @java static ScenarioClientProbe#submitConditions(ResourceLocation,String,List) -> void
    this.scenarioBridge().submitConditions(this.id(table), ticket, list);
    return true;
};

Probe.relicsWire = function (assist) {
    var bridge = this.type('com.meteorite.tools.probe.client.JournalTransferProbe');
    if (assist) {
        // @java static JournalTransferProbe#playerAssist(Minecraft) -> String
        return JSON.parse(String(bridge.playerAssist(this.client())));
    }
    // @java static JournalTransferProbe#rejection(Minecraft) -> String
    return JSON.parse(String(bridge.rejection(this.client())));
};

Probe.relicsObserveScenario = function () {
    // @java static ScenarioClientProbe#observation() -> String
    return JSON.parse(String(this.scenarioBridge().observation()));
};

Probe.relicsNativeChestBatch = function (table, seeds) {
    var player = this.player(), level = player.serverLevel();
    var position = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 4);
    var chest = level.getBlockEntity(position);
    var key = this.type('net.minecraft.resources.ResourceKey').create(
        this.type('net.minecraft.core.registries.Registries').LOOT_TABLE, this.id(table));
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    return seeds.map(function (seed) {
        chest.clearContent();
        chest.setLootTable(key, seed);
        chest.unpackLootTable(player);
        var stacks = [];
        for (var slot = 0; slot < chest.getContainerSize(); slot++) {
            var stack = chest.getItem(slot);
            if (!stack.isEmpty()) stacks.push({id: String(items.getKey(stack.getItem())), count: Number(stack.getCount())});
        }
        return stacks;
    });
};
