Probe.catalogIndexSummary = function() {
    // @java static LootCatalogProbe#catalogIndexSummary() -> String
    return JSON.parse(String(this.lootCatalogBridge().catalogIndexSummary()));
};

Probe.indexDiagnostics = function() {
    // @java static CatalogClientProbe#indexDiagnostics() -> String
    return JSON.parse(String(this.catalogClientBridge().indexDiagnostics()));
};

Probe.tableDetailState = function(table) {
    // @java static CatalogClientProbe#tableDetailState(ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().tableDetailState(this.id(table))));
};
