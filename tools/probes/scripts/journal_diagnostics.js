Probe.catalogIndexSummary = function() {
    return JSON.parse(String(this.lootCatalogBridge().catalogIndexSummary()));
};

Probe.indexDiagnostics = function() {
    return JSON.parse(String(this.catalogClientBridge().indexDiagnostics()));
};

Probe.tableDetailState = function(table) {
    return JSON.parse(String(this.catalogClientBridge().tableDetailState(this.id(table))));
};
