
Probe.simulationState = function(table) {
    // @java static CatalogClientProbe#simulationState(ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().simulationState(this.id(table))));
};
