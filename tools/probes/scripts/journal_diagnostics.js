Probe.catalogIndexSummary = function() {
    // @java static LootCatalogProbe#catalogIndexSummary() -> String
    return JSON.parse(String(this.lootCatalogBridge().catalogIndexSummary()));
};

Probe.listTrackedTables = function() {
    // @java static LootCatalogProbe#listTrackedTables() -> String
    return JSON.parse(String(this.lootCatalogBridge().listTrackedTables()));
};

Probe.indexDiagnostics = function() {
    // @java static CatalogClientProbe#indexDiagnostics() -> String
    return JSON.parse(String(this.catalogClientBridge().indexDiagnostics()));
};

Probe.indexItemLookup = function(item) {
    // @java static CatalogClientProbe#indexItemLookup(ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().indexItemLookup(this.id(item))));
};

Probe.tableDetailState = function(table) {
    // @java static CatalogClientProbe#tableDetailState(ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().tableDetailState(this.id(table))));
};
