Probe.observationScenario = function (id) {
    return JSON.parse(String(this.catalogClientBridge().observationScenario(this.id(id))));
};

Probe.observationResetControls = function (id) {
    this.catalogClientBridge().resetControls(this.id(id));
};
