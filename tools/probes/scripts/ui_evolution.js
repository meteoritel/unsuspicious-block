// 0.2.0 验收探针：只读状态、命中归属、Tab 顺序与省略提示的共用观察入口。
(function() {
    function layoutNodes() { return Probe.layout().nodes; }
    function hash(value) {
        var h = 0;
        for (var i = 0; i < value.length; i++) h = (31 * h + value.charCodeAt(i)) & 0x7fffffff;
        return h.toString(16);
    }
    Probe.evolutionBridge = function() { return this.type('com.meteorite.tools.probe.client.JournalUiProbe'); };
    Probe.uiNodes = function() { return layoutNodes(); };
    Probe.uiDescendants = function(index) {
        var nodes = layoutNodes(), base = nodes[index].depth, out = [];
        for (var i = index + 1; i < nodes.length && nodes[i].depth > base; i++) out.push({index: i, node: nodes[i]});
        return out;
    };
    Probe.uiStateSummary = function() {
        var layout = this.layout();
        var lines = layout.nodes.map(function(n) {
            return [n.key, n.kind, n.text, n.name, n.focused ? 1 : 0, n.value === null ? '' : n.value,
                n.enabled ? 1 : 0, n.visible ? 1 : 0, n.hasTarget ? 1 : 0, n.x, n.y, n.width, n.height,
                n.clip.x, n.clip.y, n.clip.width, n.clip.height, n.textWidth, n.textBudget, n.clipped ? 1 : 0].join('|');
        });
        return {screen: layout.screen, hash: hash(lines.join('\n')), count: layout.nodes.length,
            focused: layout.nodes.filter(function(n) { return n.focused; }).map(function(n) { return n.key || n.name; }),
            inputs: layout.nodes.filter(function(n) { return n.kind === 'TEXT_INPUT' || n.kind === 'TEXT_AREA'; })
                .map(function(n) { return n.value; }),
            keys: layout.nodes.filter(function(n) { return n.key; }).map(function(n) { return n.key; })};
    };
    Probe.uiHitInfo = function(x, y) {
        var screen = this.client().screen;
        if (screen === null) return {committed: false, screen: null};
        if (!screen.hasCommittedLayout()) return {committed: false};
        var hit = screen.inspectPointerHit(x, y);
        if (hit === null) return {committed: true, hit: false};
        var owners = hit.owners(), kinds = [];
        for (var i = 0; i < owners.size(); i++) kinds.push(String(owners.get(i)));
        return {committed: true, hit: true, owners: owners.size(), kinds: kinds,
            hasFocus: hit.focus() != null, hasTooltip: hit.tooltip() != null,
            hasPresentation: hit.presentation() != null};
    };
    Probe.uiTargetAt = function(key, x, y) {
        var screen = this.client().screen;
        return Boolean(screen !== null && screen.hasCommittedLayout() && screen.isLayoutTarget(key, x, y));
    };
    Probe.uiGridCells = function() {
        // @java static JournalUiProbe#gridCells(Minecraft) -> String
        var value = String(this.evolutionBridge().gridCells(this.client()));
        return value === 'null' ? null : JSON.parse(value);
    };
    Probe.uiGridPageBatch = function() {
        // @java static JournalUiProbe#gridPageBatch(Minecraft) -> String
        var value = String(this.evolutionBridge().gridPageBatch(this.client()));
        return value === 'null' ? null : JSON.parse(value);
    };
    Probe.uiTooltipAt = function(x, y) {
        // @java static JournalUiProbe#tooltipAt(Minecraft,double,double) -> String
        return JSON.parse(String(this.evolutionBridge().tooltipAt(this.client(), x, y)));
    };
    Probe.uiHoveredItem = function(x, y) {
        var screen = this.client().screen;
        if (screen === null) return {available: false};
        try {
            var result = screen.getHoveredItemStack(x, y);
            if (!result.isPresent()) return {available: true, present: false};
            var stack = result.get();
            var registry = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
            return {available: true, present: true, item: String(registry.getKey(stack.getItem())), count: Number(stack.getCount())};
        } catch (error) {
            return {available: false, error: String(error)};
        }
    };
    Probe.uiClickAt = function(x, y) {
        var point = {x: x, y: y}, press, release;
        try { press = this.pointer('press', point); }
        finally { release = this.pointer('release', point); }
        return {press: press, release: release};
    };
    Probe.uiAnyTargetAt = function(keys, x, y) {
        var screen = this.client().screen, found = [];
        if (screen === null || !screen.hasCommittedLayout()) return found;
        if (!screen.layoutNodes()) return found;
        for (var i = 0; i < keys.length; i++) {
            if (screen.isLayoutTarget(keys[i], x, y)) found.push(keys[i]);
        }
        return found;
    };
    Probe.uiScenarioSnapshot = function(table) {
        // @java static ScenarioClientProbe#snapshot(ResourceLocation) -> String
        return JSON.parse(String(this.scenarioBridge().snapshot(this.id(table))));
    };
    Probe.uiRevealRow = function(label, mod) {
        // @java static ScenarioClientProbe#revealRow(Minecraft,String,String) -> String
        return JSON.parse(String(this.scenarioBridge().revealRow(this.client(), label, mod)));
    };
    Probe.uiFindBlank = function(frameIndex) {
        var layout = this.layout(), nodes = layout.nodes, frame = nodes[frameIndex], clip = frame.clip;
        var desc = this.uiDescendants(frameIndex).map(function(entry) { return entry.node; })
            .filter(function(n) { return n.kind !== 'FRAME' && n.visible; });
        var screen = this.client().screen;
        for (var y = clip.y + 2; y < clip.y + clip.height - 2; y += 3) {
            for (var x = clip.x + 2; x < clip.x + clip.width - 10; x += 3) {
                var inside = false;
                for (var i = 0; i < desc.length; i++) {
                    var n = desc[i];
                    if (x >= n.x && x < n.x + n.width && y >= n.y && y < n.y + n.height) { inside = true; break; }
                }
                if (inside) continue;
                var hit = screen.inspectPointerHit(x, y);
                if (hit !== null && hit.focus() == null) return {x: x, y: y};
            }
        }
        return null;
    };
    Probe.uiFocusAction = function(max) {
        for (var i = 0; i <= max; i++) {
            var focused = this.layout().nodes.filter(function(n) { return n.focused; });
            if (focused.some(function(n) { return String(n.key).indexOf('lightbox/') === 0; })) {
                return {found: true, steps: i, key: focused[0].key};
            }
            if (i < max) this.key(258, 0);
        }
        return {found: false, steps: max};
    };
    Probe.uiFocusUntil = function(field, value, max) {
        for (var i = 0; i <= max; i++) {
            var focused = this.layout().nodes.filter(function(n) { return n.focused; });
            if (focused.some(function(n) { return String(n[field]) === value; })) {
                return {found: true, steps: i, focused: focused.map(function(n) {
                    return {key: n.key, name: n.name, x: n.x, y: n.y, clip: n.clip};
                })};
            }
            if (i < max) this.key(258, 0);
        }
        return {found: false, steps: max};
    };
    Probe.uiTabSequence = function(max, shift) {
        var first = null, sequence = [];
        for (var step = 0; step < max; step++) {
            this.key(258, shift ? 1 : 0);
            var focused = this.layout().nodes.filter(function(n) { return n.focused; }).map(function(n) {
                return {key: n.key, name: n.name, kind: n.kind, x: n.x, y: n.y};
            });
            var sig = focused.map(function(n) { return n.key + '/' + n.name; }).join('+');
            if (step === 0) first = sig;
            else if (sig === first) break;
            sequence.push(focused);
        }
        return sequence;
    };
    Probe.uiReadOnlyBurst = function(x, y, key, waitMillis) {
        var before = this.uiStateSummary();
        if (waitMillis > 0) this.type('java.lang.Thread').sleep(waitMillis);
        var mid = this.uiStateSummary();
        var screen = this.client().screen, hit = null, target = null;
        for (var i = 0; i < 6; i++) {
            hit = screen.inspectPointerHit(x, y);
            if (key) target = Boolean(screen.isLayoutTarget(key, x, y));
        }
        var cells = this.uiGridCells(), batch = this.uiGridPageBatch(), hovered = this.uiHoveredItem(x, y);
        var after = this.uiStateSummary();
        return {sameBeforeMid: before.hash === mid.hash, sameMidAfter: mid.hash === after.hash,
            before: before, mid: mid, after: after, thread: String(this.type('java.lang.Thread').currentThread().getName()),
            hitOwners: hit === null ? null : hit.owners().size(), target: target,
            cells: cells === null ? null : cells.cells.length, batch: batch === null ? null : batch.slots.length,
            hovered: hovered};
    };
    Probe.uiUncommittedRead = function() {
        var client = this.client(), screen = client.screen, window = client.getWindow();
        if (screen === null) return null;
        screen.resize(client, screen.width, screen.height);
        var cells = String(this.evolutionBridge().gridCells(client));
        var batch = String(this.evolutionBridge().gridPageBatch(client));
        var hovered = screen.getHoveredItemStack(1, 1);
        return {committed: Boolean(screen.hasCommittedLayout()), nodes: screen.layoutNodes().size(),
            hit: screen.inspectPointerHit(1, 1) === null ? null : 'non-null',
            cellsNull: cells === 'null', batchNull: batch === 'null', hoveredEmpty: !hovered.isPresent()};
    };
    Probe.uiRemovedRead = function() {
        var client = this.client(), screen = client.screen;
        if (screen === null) return null;
        client.setScreen(null);
        return {committed: Boolean(screen.hasCommittedLayout()), nodes: screen.layoutNodes().size(),
            hit: screen.inspectPointerHit(1, 1) === null ? null : 'non-null'};
    };
})();
'ui evolution installed';