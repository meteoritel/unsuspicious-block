Probe.observationPage = function () {
    var journal = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection');
    var session = journal.scenario();
    var ref = session.visibleInvocation();
    if (ref === null) return null;
    var id = ref.address().tableId();
    var snapshot = session.snapshot(id);
    if (snapshot === null || snapshot.measurement() === null) return null;
    var measurement = snapshot.measurement();
    var items = {};
    var children = {};
    var variants = [];
    function bounds(evidence) {
        return {range: [Number(evidence.lowerBound()), Number(evidence.upperBound())],
            kind: String(evidence).split('[')[0]};
    }
    function pathOf(address) {
        var path = [];
        address.path().forEach(function (site) {
            path.push({source: String(site.source()), target: String(site.target()), position: String(site.position()),
                kind: String(site.kind())});
        });
        return path;
    }
    measurement.identities().forEach(function (id, evidence) { items[String(id)] = bounds(evidence); });
    measurement.items().forEach(function (item) {
        variants.push({item: String(item.id()), name: String(item.displayName().getString()),
            signature: String(item.signature().toStoredKey()), components: item.signature().data(),
            probability: bounds(item.probability())});
    });
    measurement.childProbabilities().forEach(function (item) {
        var calls = [];
        item.calls().forEach(function (address, evidence) {
            calls.push({path: pathOf(address), probability: bounds(evidence)});
        });
        children[String(item.tableId())] = {probability: bounds(item.probability()), calls: calls};
    });
    var causes = {};
    measurement.causes().forEach(function (key, values) {
        values.forEach(function (value) {
            var cause = {reason: String(value.reason()), stage: String(value.stage()), operation: String(value.operation())};
            var id = JSON.stringify(cause);
            causes[id] = (causes[id] || 0) + 1;
        });
    });
    return {id: String(id), mode: String(ref.address().mode()), path: pathOf(ref.address()), generation: Number(ref.generation()),
        input: String(snapshot.inputKey()), status: String(measurement.evaluationStatus()), items: items, children: children,
        variants: variants, causes: causes, luck: Number(snapshot.choice().params().luck()), screen: this.screenName()};
};

Probe.observationChestTarget = function (x, y, z) {
    var hit = this.client().hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return this.client().screen === null && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};

Probe.observationEditNumber = function (label, value, actionLabel) {
    var screen = this.client().screen;
    var controlType = this.type('com.meteorite.meteosuikit.api.control.UiControl');
    var nodes = screen.layoutNodes().iterator(), pending = [];
    while (nodes.hasNext()) pending.push(nodes.next());
    var scope = null;
    while (pending.length) {
        var node = pending.pop(), target = node.target();
        if (target instanceof controlType && String(target.accessibleName().getString()) === actionLabel) {
            scope = target.focusState().scope();
            break;
        }
        node.children().forEach(function (child) { pending.push(child); });
    }
    if (scope === null || !scope.isActive()) throw new Error('数值编辑器的输入层未打开');
    var editorType = this.type('com.meteorite.meteosuikit.api.control.UiTextInput');
    var editors = [];
    scope.content().addFocusTargets(function (target) {
        if (target instanceof editorType && String(target.accessibleName().getString()) === label) editors.push(target);
    });
    if (editors.length !== 1) throw new Error('数值输入目标数量 ' + editors.length + ': ' + label);
    var editor = editors[0], viewport = screen.viewport(), bounds = viewport.project(editor.bounds());
    var point = {x: bounds.x() + bounds.width() / 2, y: bounds.y() + bounds.height() / 2};
    var hit = scope.content().hitTest(viewport.toLogical(point.x), viewport.toLogical(point.y));
    if (hit === null || !hit.owns(editor)) throw new Error('数值输入目标未命中: ' + label);
    try { this.pointer('press', point); }
    finally { this.pointer('release', point); }
    if (!editor.isFocused()) throw new Error('数值输入目标未聚焦: ' + label);
    var length = String(editor.value()).length;
    this.key(269);
    for (var i = 0; i < length; i++) this.key(259);
    this.text(value);
    return String(editor.value());
};

Probe.observationQuickTakeChest = function () {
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

Probe.observationBlockTarget = function (x, y, z) {
    var client = this.client(), hit = client.hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return client.screen === null && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};
