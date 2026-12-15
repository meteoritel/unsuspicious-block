Probe.relicsRevealRow = function (label, mod) {
    // @java static ScenarioClientProbe#revealRow(Minecraft,String,String) -> String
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
