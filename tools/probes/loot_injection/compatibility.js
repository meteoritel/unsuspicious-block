Probe.compatibilityDraws = function (table) {
    return JSON.parse(String(this.lootCatalogBridge().observationDraws(this.server(), this.id(table))));
};

Probe.compatibilityCanExport = function () {
    return this.lootCatalogBridge().canExport(lootProbePlayer());
};

Probe.compatibilityStale = function (table, generation) {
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
        return String(bridge.requestLuck(player, id, luck));
    }
    return JSON.parse(String(bridge.inspectLuck(player, id, luck)));
};

Probe.compatibilityUnlock = function (tables) {
    var before = this.compatibilityCounters();
    this.lootInjectionUnlock(tables, lootProbePlayer(), true);
    var model = 'usb_loot_probe:archaeology/compat_model';
    if (tables.indexOf(model) >= 0) this.lootInjectionUnlock([model], compatibilityOnlinePlayer(), true);
    return {before: before, after: this.compatibilityCounters()};
};

Probe.compatibilityCounters = function () {
    var fixture = Probe.type('com.meteorite.tools.lootprobe.CompatibilityCondition');
    return JSON.parse(String(fixture.counters()));
};

Probe.compatibilityFailure = function (enabled) {
    var fixture = Probe.type('com.meteorite.tools.lootprobe.CompatibilityCondition');
    fixture.failTrial(enabled);
    return true;
};

Probe.compatibilityWarm = function (tables) {
    var bridge = Probe.lootCatalogBridge(), ids = new (Probe.type('java.util.ArrayList'))();
    tables.forEach(function (table) { ids.add(Probe.id(table)); });
    bridge.registerPrewarm(lootProbePlayer(), ids);
    return true;
};
