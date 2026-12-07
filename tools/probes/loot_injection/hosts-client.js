Probe.fishingInvocationReady = function(table) {
    // @java static CatalogClientProbe#invocationReady(ResourceLocation) -> boolean
    return this.catalogClientBridge().invocationReady(this.id(table));
};

Probe.viewFishingInvocation = function(table) {
    // @java static CatalogClientProbe#viewInvocation(ResourceLocation) -> void
    this.catalogClientBridge().viewInvocation(this.id(table));
};

Probe.requestMudProbability = function(table) {
    // @java static CatalogClientProbe#requestMudProbability(ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().requestMudProbability(this.id(table))));
};

Probe.mudProbability = function(table, child) {
    // @java static CatalogClientProbe#mudProbability(ResourceLocation,ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().mudProbability(this.id(table), this.id(child))));
};
