Probe.lootSourceName = function (source) {
    return String(this.type('com.meteorite.unsuspiciousblock.platform.Services').PLATFORM.getModDisplayName(source));
};

Probe.lootGridSlot = function (name) {
    var nodes = this.layout().nodes.filter(function (node) {
        return node.name === name && node.visible && node.enabled;
    });
    if (nodes.length === 0) return -1;
    if (nodes.length !== 1) throw new Error('网格控件名称重复: ' + name);
    var node = nodes[0];
    var screen = this.client().screen, viewport = screen.viewport();
    var layout = this.type('com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout');
    var book = this.type('com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground')
        .compute(viewport.logicalWidth(), viewport.logicalHeight());
    var Grid = this.type('com.meteorite.meteosuikit.api.layout.UiGridMetrics');
    var metrics = new Grid(layout.GRID_CELLS_PER_ROW, layout.GRID_CELL_WIDTH,
        layout.GRID_CELL_HEIGHT, layout.GRID_COLUMN_GAP, 0);
    var x = viewport.toLogical(node.x + node.width / 2) - book.rightPageX() - layout.GRID_LEFT_PAD;
    var y = viewport.toLogical(node.y + node.height / 2) - book.rightPageY() - layout.GRID_TOP;
    return metrics.indexAt(x, y, layout.GRID_ITEMS_PER_PAGE);
};
