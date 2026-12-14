Probe.compatibilityDraws = function (table) {
    // @java static LootCatalogProbe#observationDraws(MinecraftServer,ResourceLocation) -> String
    return JSON.parse(String(this.lootCatalogBridge().observationDraws(this.server(), this.id(table))));
};

Probe.compatibilityCanExport = function () {
    // @java static LootCatalogProbe#canExport(ServerPlayer) -> boolean
    return this.lootCatalogBridge().canExport(lootProbePlayer());
};

Probe.compatibilityStale = function (table, generation) {
    // @java static LootCatalogProbe#staleRequest(ServerPlayer,ResourceLocation,String) -> String
    return String(this.lootCatalogBridge().staleRequest(lootProbePlayer(), this.id(table), generation));
};

function compatibilityOnlinePlayer() {
    return Probe.server().getPlayerList().getPlayerByName('UsbProbe');
}

Probe.compatibilityHasOnlinePlayer = function () {
    return compatibilityOnlinePlayer() !== null;
};

Probe.compatibilityOnlineScenario = function (table, luck, request) {
    var player = compatibilityOnlinePlayer();
    if (player === null) return null;
    var bridge = this.lootCatalogBridge(), id = this.id(table);
    if (request) {
        // @java static LootCatalogProbe#requestLuck(ServerPlayer,ResourceLocation,float) -> String
        return String(bridge.requestLuck(player, id, luck));
    }
    // @java static LootCatalogProbe#inspectLuck(ServerPlayer,ResourceLocation,float) -> String
    return JSON.parse(String(bridge.inspectLuck(player, id, luck)));
};

Probe.compatibilityState = function (tables) {
    var ids = new (Probe.type('java.util.ArrayList'))();
    tables.forEach(function (table) { ids.add(Probe.id(table)); });
    // @java static LootCatalogProbe#compatibilityState(ServerPlayer,List) -> String
    return JSON.parse(String(this.lootCatalogBridge().compatibilityState(lootProbePlayer(), ids)));
};

Probe.compatibilityUnlock = function (tables) {
    var before = this.compatibilityCounters();
    this.lootInjectionUnlock(tables, lootProbePlayer(), true);
    var model = 'usb_loot_probe:archaeology/compat_model';
    if (tables.indexOf(model) >= 0) this.lootInjectionUnlock([model], compatibilityOnlinePlayer(), true);
    return {before: before, after: this.compatibilityCounters()};
};

// 每次读回同一服务端切片已完成的表，未完成的表留给下轮轮询。
Probe.compatibilityTables = function (tables, bindings) {
    var result = {}, state = this.compatibilityState([]);
    if (!state.ready || state.busy) return null;
    tables.forEach(function (table) {
        var row = Probe.lootInjection(table);
        if (row.busy || row.status === 'PENDING' || row.status === null) return;
        if (bindings.indexOf(table) >= 0) row.toolBindings = Probe.lootToolBindings(table);
        result[table] = row;
    });
    return {state: state, rows: result};
};

Probe.compatibilityCounters = function () {
    var fixture = Probe.type('com.meteorite.tools.lootprobe.CompatibilityCondition');
    // @java static CompatibilityCondition#counters() -> String
    return JSON.parse(String(fixture.counters()));
};

Probe.compatibilityFailure = function (enabled) {
    var fixture = Probe.type('com.meteorite.tools.lootprobe.CompatibilityCondition');
    // @java static CompatibilityCondition#failTrial(boolean) -> void
    fixture.failTrial(enabled);
    return true;
};

Probe.compatibilityWarm = function (tables) {
    var bridge = Probe.lootCatalogBridge(), ids = new (Probe.type('java.util.ArrayList'))();
    tables.forEach(function (table) { ids.add(Probe.id(table)); });
    // @java static LootCatalogProbe#registerPrewarm(ServerPlayer,List) -> void
    bridge.registerPrewarm(lootProbePlayer(), ids);
    return true;
};

Probe.compatibilityConfirmation = function () {
    var confirmation = Probe.type('com.meteorite.tools.probe.server.ConfirmationProbe');
    // @java static ConfirmationProbe#observe() -> String
    return JSON.parse(String(confirmation.observe()));
};
