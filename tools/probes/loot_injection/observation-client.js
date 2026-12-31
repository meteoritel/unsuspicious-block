Probe.observationScenario = function (id) {
    return JSON.parse(String(this.catalogClientBridge().observationScenario(this.id(id))));
};

Probe.observationResetControls = function (id) {
    this.catalogClientBridge().resetControls(this.id(id));
};

Probe.observationPage = function () {
    var state = JSON.parse(String(this.scenarioBridge().observation()));
    if (state !== null) state.screen = this.screenName();
    return state;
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
