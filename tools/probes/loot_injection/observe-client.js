Probe.lootSourceName = function (source) {
    return String(this.type('com.meteorite.unsuspiciousblock.platform.Services').PLATFORM.getModDisplayName(source));
};

Probe.lootSelectScenario = function (table, conditions) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), issued = new (this.type('java.util.ArrayList'))();
    conditions.forEach(function (value) { issued.add(value); });
    var environment = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput$Environment');
    session.selectEnvironment(id, environment.SPECIFIC);
    session.select(id, issued, session.selection(id).params());
    session.request(id, true);
};

Probe.lootScenarioCards = function (table) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), input = this.scenarioInput(session, id);
    if (input === null) return null;
    var result = session.result(id, input.key());
    if (result === null || String(result.evaluationStatus()) !== 'COMPLETE') return null;
    var format = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability');
    function card(probability) {
        return {kind: Probe.lootEvidenceKind(probability), text: String(format.card(probability).getString())};
    }
    var cards = {items: {}, groups: {}};
    result.items().forEach(function (item) {
        var id = String(item.id()), entry = cards.items[id];
        if (entry === undefined) {
            entry = card(item.probability());
            entry.signatures = 0;
            cards.items[id] = entry;
        }
        entry.signatures++;
    });
    result.sourceGroups().forEach(function (source, probability) { cards.groups[String(source)] = card(probability); });
    return cards;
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
