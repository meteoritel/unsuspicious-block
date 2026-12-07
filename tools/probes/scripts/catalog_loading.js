Probe.catalogSnapshot = function(table) {
    // @java static LootCatalogProbe#snapshot(ResourceLocation) -> String
    return JSON.parse(String(this.lootCatalogBridge().snapshot(this.id(table))));
};

Probe.rebuildColdCatalog = function() {
    var previous = this.catalogGeneration();
    this.command('usb journal catalog rebuild');
    var generation = this.catalogGeneration();
    if (generation === previous) throw new Error('目录重建失败');
    return generation;
};

Probe.catalogProgress = function(table) {
    // @java static LootCatalogProbe#progress(ResourceLocation) -> String
    return JSON.parse(String(this.lootCatalogBridge().progress(this.id(table))));
};

Probe.catalogView = function(table) {
    // @java static CatalogClientProbe#catalogView(ResourceLocation) -> String
    return JSON.parse(String(this.catalogClientBridge().catalogView(this.id(table))));
};

Probe.viewProbeInvocation = function(table) {
    // @java static CatalogClientProbe#viewInvocation(ResourceLocation) -> void
    this.catalogClientBridge().viewInvocation(this.id(table));
};
