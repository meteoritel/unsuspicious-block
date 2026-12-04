Probe.fishingInvocationReady = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    return state.entries(this.id(table)) !== null;
};

Probe.viewFishingInvocation = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    state.viewInvocation(this.id(table), null);
};

Probe.requestMudProbability = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table);
    var Params = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams');
    var levels = this.type('java.util.Map').of(this.id('unsuspiciousblock:mud_dredging'), this.type('java.lang.Integer').valueOf('1'));
    state.select(id, this.type('java.util.List').of(), new Params(0, this.id('minecraft:fishing_rod'), levels));
    state.request(id, true);
    return this.simulationState(table);
};
Probe.mudProbability = function(table, child) {
    var result = this.simulationState(table);
    if (result === null) return null;
    var id = this.id(table), state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var dto = state.result(id, result.input);
    if (dto === null) return result;
    var items = {}, children = {};
    function bounds(p) { return [Number(p.lowerBound()), Number(p.upperBound())]; }
    dto.items().forEach(function(item) { items[String(item.id())] = bounds(item.probability()); });
    dto.childProbabilities().forEach(function(entry) { children[String(entry.tableId())] = bounds(entry.probability()); });
    result.items = items;
    result.child = children[child];
    return result;
};
