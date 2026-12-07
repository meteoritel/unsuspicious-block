Probe.lootSourceName = function (source) {
    return String(this.type('com.meteorite.unsuspiciousblock.platform.Services').PLATFORM.getModDisplayName(source));
};

Probe.lootClientQuickTakeChest = function () {
    var client = this.client(), player = client.player, menu = player.containerMenu;
    var ClickType = this.type('net.minecraft.world.inventory.ClickType');
    var took = 0;
    for (var i = 0; i < 27 && i < menu.slots.size(); i++) {
        if (menu.getSlot(i).hasItem()) {
            client.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, player);
            took++;
        }
    }
    return took;
};

Probe.lootClientBlockTarget = function (x, y, z) {
    var client = this.client(), hit = client.hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return client.screen === null && client.getOverlay() === null
        && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};

function scenarioDocument(nodes, type, title) {
    for (var i = 0; i < nodes.size(); i++) {
        var node = nodes.get(i);
        if (node.target() instanceof type && String(node.text().getString()) === title) return node.target();
        var nested = scenarioDocument(node.children(), type, title);
        if (nested !== null) return nested;
    }
    return null;
}

function scenarioRows(document) {
    var rows = [];
    document.layoutNodes().getFirst().children().forEach(function (node) {
        if (String(node.kind()) === 'ROW') rows.push(node);
    });
    return rows;
}

function findScenarioRow(rows, label, start) {
    for (var i = start; i < rows.length; i++) {
        if (String(rows[i].text().getString()) === label) return i;
    }
    throw new Error('场景页缺少条件行: ' + label);
}

function clickScenarioRow(document, rows, index) {
    var row = rows[index];
    if (row.visibleRect().height() < row.rect().height()) {
        // 把文档行移入视口，选择仍通过实际指针输入。
        document.setOffset(document.offset() + row.rect().y() - document.bounds().y());
        row = scenarioRows(document)[index];
    }
    var screen = Probe.client().screen;
    var clip = screen.viewport().project(row.visibleRect());
    if (clip.width() <= 0 || clip.height() <= 0) throw new Error('场景行未进入视口: ' + row.text().getString());
    var point = {x: clip.x() + clip.width() / 2, y: clip.y() + clip.height() / 2};
    var handled;
    try { Probe.pointer('press', point); }
    finally { handled = Probe.pointer('release', point); }
    if (!handled) throw new Error('场景行未接收点击: ' + row.text().getString());
    screen.inspectPointerHit(point.x, point.y);
}

Probe.lootSelectScenario = function (table, expected) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table);
    var descriptor = session.descriptor(id);
    if (descriptor === null || descriptor.options() === null) throw new Error('目录未签发场景控件: ' + table);
    var options = descriptor.options(), wanted = expected.conditions;
    var view = this.type('com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView');
    var labels = this.type('com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel');
    var Environment = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput$Environment');
    var conditionType = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption');
    var document = scenarioDocument(this.client().screen.layoutNodes(),
        this.type('com.meteorite.meteosuikit.api.control.UiDocumentView'),
        this.label('screen.unsuspiciousblock.archaeology_journal.simulation.conditions.heading'));
    if (document === null) throw new Error('场景页未打开: ' + table);
    if (String(session.selection(id).environment()) !== expected.environment && view.hasEnvironmentSelector(options)) {
        var rows = scenarioRows(document);
        var label = String(view.environmentLabel(Environment.CONCRETE).getString());
        clickScenarioRow(document, rows, findScenarioRow(rows, label, 0));
    }
    var groups = view.groups(options), groupRow = 0;
    groups.forEach(function (group) {
        var rows = scenarioRows(document);
        var title = String(labels.groupTitle(group).getString());
        groupRow = findScenarioRow(rows, title, groupRow) + 1;
        var choices = view.groupChoices(group);
        for (var index = 0; index < choices.size(); index++) {
            var choice = choices.get(index);
            if (wanted.indexOf(String(choice.id())) < 0
                    || view.selected(group, choice, session.selection(id).input())) continue;
            var rowIndex = groupRow + index;
            var label = String(labels.groupOptionLabel(group, choice).getString());
            if (String(rows[rowIndex].text().getString()) !== label) {
                throw new Error('场景组选项布局不符: ' + title + ' / ' + label);
            }
            clickScenarioRow(document, rows, rowIndex);
            break;
        }
        groupRow += choices.size();
    });
    view.rows(options).forEach(function (row) {
        var option = row.condition();
        if (option === null) return;
        var positive = String(option.id()), negative = String(conditionType.negativeId(positive));
        var value = wanted.indexOf(positive) >= 0 ? true : wanted.indexOf(negative) >= 0 ? false : null;
        for (var attempt = 0; attempt < 2; attempt++) {
            var input = session.selection(id).input();
            if (value === null || String(row.outcome(input)) === String(value)) return;
            var rows = scenarioRows(document);
            var label = String(row.styledLabel(input, row.conflicts(options, input)).getString());
            clickScenarioRow(document, rows, findScenarioRow(rows, label, groupRow));
        }
    });
    var actual = String(this.scenarioInput(session, id).key());
    if (actual !== expected.key) throw new Error('客户端场景输入不符: ' + actual + ' / ' + expected.key);
    return actual;
};

Probe.lootScenarioCards = function (table, expectedKey) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), input = this.scenarioInput(session, id);
    if (input === null || String(input.key()) !== expectedKey) return null;
    var result = session.result(id, input.key());
    if (result === null || String(result.evaluationStatus()) !== 'COMPLETE') return null;
    // 卡片文案取自活动网格的渲染缓存。
    var renderedByKey = {};
    var screen = this.client().screen;
    var JournalScreenClass = this.type('com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen');
    var GridPanelClass = this.type('com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel');
    if (screen !== null && screen instanceof JournalScreenClass) {
        var layoutNodes = this.layout().nodes;
        for (var i = 0; i < layoutNodes.length; i++) {
            var n = layoutNodes[i];
            if (!n.visible || n.key.indexOf('item:') !== 0) continue;
            var hit = screen.inspectPointerHit(n.clip.x + n.clip.width / 2, n.clip.y + n.clip.height / 2);
            if (hit === null) continue;
            hit.rows().forEach(function (row) {
                if (row.owner() instanceof GridPanelClass) {
                    row.owner().visibleCellSnapshots().forEach(function (cell) {
                        var txt = cell.renderedProbability();
                        if (txt !== null) renderedByKey[String(cell.key())] = String(txt);
                    });
                }
            });
            break;
        }
    }
    var cards = {excludedEntries: Boolean(result.excludedEntries()), items: {}, groups: {}};
    result.items().forEach(function (item) {
        var itemId = String(item.id()), entry = cards.items[itemId];
        var sigKey = 'item:' + String(item.signature().toStoredKey());
        var prob = item.probability();
        if (entry === undefined) {
            entry = {
                kind: Probe.lootEvidenceKind(prob),
                text: renderedByKey[sigKey] !== undefined ? renderedByKey[sigKey] : null,
                lower: Number(prob.lowerBound()),
                upper: Number(prob.upperBound()),
                signatures: 0
            };
            cards.items[itemId] = entry;
        }
        entry.signatures++;
    });
    result.sourceGroups().forEach(function (source, probability) {
        cards.groups[String(source)] = {
            kind: Probe.lootEvidenceKind(probability),
            lower: Number(probability.lowerBound()),
            upper: Number(probability.upperBound())
        };
    });
    return cards;
};

Probe.lootGridSlot = function (name) {
    var nodes = this.layout().nodes.filter(function (node) {
        return node.name === name && node.visible && node.enabled;
    });
    if (nodes.length === 0) return -1;
    if (nodes.length !== 1) throw new Error('网格控件名称重复: ' + name);
    var node = nodes[0];
    var client = this.client(), viewport = client.screen.viewport();
    var layout = this.type('com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout');
    var RightPage = this.type('com.meteorite.unsuspiciousblock.client.ui.panel.RightPageContainer');
    // @java static RightPageContainer#bookmarkWidth(Font) -> int
    // @java static JournalBookBackground#compute(int,int,int) -> BookLayout
    var book = this.type('com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground')
        .compute(viewport.logicalWidth(), viewport.logicalHeight(), RightPage.bookmarkWidth(client.font));
    var Grid = this.type('com.meteorite.meteosuikit.api.layout.UiGridMetrics');
    var metrics = new Grid(layout.GRID_CELLS_PER_ROW, layout.GRID_CELL_WIDTH,
        layout.GRID_CELL_HEIGHT, layout.GRID_COLUMN_GAP, 0);
    var x = viewport.toLogical(node.x + node.width / 2) - book.rightPageX() - layout.GRID_LEFT_PAD;
    var y = viewport.toLogical(node.y + node.height / 2) - book.rightPageY() - layout.GRID_TOP;
    return metrics.indexAt(x, y, layout.GRID_ITEMS_PER_PAGE);
};
