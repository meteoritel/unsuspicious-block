Probe.observationScenario = function (id) {
    // @java static CatalogClientProbe#observationScenario(ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().observationScenario(this.id(id))));
};

Probe.observationResetControls = function (id) {
    // @java static CatalogClientProbe#resetControls(ResourceLocation) -> void
    this.catalogClientBridge().resetControls(this.id(id));
};
