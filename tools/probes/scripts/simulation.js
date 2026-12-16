
Probe.simulationState = function(table) {
    return JSON.parse(String(this.catalogClientBridge().simulationState(this.id(table))));
};
