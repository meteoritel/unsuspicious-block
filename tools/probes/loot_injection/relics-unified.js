Probe.relicsRevealRow = function (label, mod) {
    return JSON.parse(String(this.scenarioBridge().revealRow(this.client(), label, mod)));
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
    this.scenarioBridge().submitConditions(this.id(table), ticket, list);
    return true;
};

Probe.relicsWire = function (assist) {
    var bridge = this.type('com.meteorite.tools.probe.client.JournalTransferProbe');
    if (assist) {
        return JSON.parse(String(bridge.playerAssist(this.client())));
    }
    return JSON.parse(String(bridge.rejection(this.client())));
};

Probe.relicsObserveScenario = function () {
    return JSON.parse(String(this.scenarioBridge().observation()));
};
