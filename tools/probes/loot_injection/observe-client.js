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

function findLayoutRow(nodes, label) {
    for (var i = 0; i < nodes.length; i++) {
        var node = nodes[i];
        if (node.kind === 'ROW' && node.visible && (node.text === label || node.text.indexOf(label + ' · ') === 0)
                && node.clip.width > 0 && node.clip.height > 0) {
            return node;
        }
    }
    return null;
}

Probe.lootSelectScenario = function (table, conditions) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table);
    var allOrCustom = this.label('screen.unsuspiciousblock.archaeology_journal.simulation.environment.all_or_custom');
    var environmentRow = findLayoutRow(this.layout().nodes, allOrCustom);
    if (environmentRow !== null) {
        var point = {
            x: environmentRow.clip.x + environmentRow.clip.width / 2,
            y: environmentRow.clip.y + environmentRow.clip.height / 2
        };
        try { this.pointer('press', point); }
        finally { this.pointer('release', point); }
    }
    var descriptor = session.descriptor(id);
    if (conditions && conditions.length && descriptor !== null && descriptor.options() !== null) {
        var labelsById = {};
        descriptor.options().conditions().forEach(function (option) {
            labelsById[String(option.id())] = String(option.condition().description().getString());
        });
        conditions.forEach(function (condId) {
            var targetLabel = labelsById[condId];
            if (!targetLabel) throw new Error('场景页缺少条件描述: ' + condId);
            var row = findLayoutRow(Probe.layout().nodes, targetLabel);
            if (row === null) throw new Error('场景页未命中条件行: ' + targetLabel);
            var pt = {x: row.clip.x + row.clip.width / 2, y: row.clip.y + row.clip.height / 2};
            try { Probe.pointer('press', pt); }
            finally { Probe.pointer('release', pt); }
        });
    }
    return true;
};

Probe.lootScenarioCards = function (table) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), input = this.scenarioInput(session, id);
    if (input === null) return null;
    var result = session.result(id, input.key());
    if (result === null || String(result.evaluationStatus()) !== 'COMPLETE') return null;
    // 读取真实界面 ItemGridPanel 已缓存的渲染文案，不再直接调用 JournalProbability.card 自证。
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
    var cards = {items: {}, groups: {}};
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
