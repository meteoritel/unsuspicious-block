// 读取复合 Debug 战利品表与活动界面的实际状态。

Probe.lootUiBlockTarget = function(x, y, z) {
    var client = this.client();
    var hit = client.hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return client.screen === null && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};

Probe.lootUiBrushState = function(x, y, z) {
    var level = this.player().serverLevel();
    var pos = new (this.type('net.minecraft.core.BlockPos'))(x, y, z);
    var state = level.getBlockState(pos);
    var blockId = String(this.type('net.minecraft.core.registries.BuiltInRegistries').BLOCK.getKey(state.getBlock()));
    var be = level.getBlockEntity(pos);
    var Brushable = this.type('net.minecraft.world.level.block.entity.BrushableBlockEntity');
    if (!(be instanceof Brushable)) {
        return {brushable: false, block: blockId, pending: false, lootTable: null, item: null};
    }
    var loot = be.unsuspiciousblock$getLootTableName();
    var stack = be.unsuspiciousblock$getItem();
    return {
        brushable: true,
        block: blockId,
        pending: be.unsuspiciousblock$pendingJournal().current() !== null,
        lootTable: loot === null ? null : String(loot),
        item: stack.isEmpty() ? null : String(this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.getKey(stack.getItem()))
    };
};

Probe.lootUiGiveBrushAndJournal = function() {
    var player = this.player();
    var modItems = this.type('com.meteorite.unsuspiciousblock.core.item.ModItems');
    var vanillaItems = this.type('net.minecraft.world.item.Items');
    var ItemStack = this.type('net.minecraft.world.item.ItemStack');
    player.getInventory().setItem(0, new ItemStack(vanillaItems.BRUSH));
    player.getInventory().setItem(1, new ItemStack(modItems.ARCHAEOLOGY_JOURNAL));
    player.getInventory().selected = 0;
    player.inventoryMenu.broadcastChanges();
    return true;
};

Probe.lootUiDroppedItems = function(x, y, z) {
    var level = this.player().serverLevel();
    var box = new (this.type('net.minecraft.world.phys.AABB'))(x - 1.5, y - 1, z - 1.5, x + 2.5, y + 3, z + 2.5);
    var entities = level.getEntitiesOfClass(this.type('net.minecraft.world.entity.item.ItemEntity'), box);
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var found = [];
    entities.forEach(function(entity) {
        var stack = entity.getItem();
        if (!stack.isEmpty()) found.push(String(items.getKey(stack.getItem())) + ':' + Number(stack.getCount()));
    });
    return found;
};

Probe.lootUiProbMeta = function(prob) {
    if (prob === null || prob === undefined) return {kind: 'NONE'};
    if (prob instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Exact')) {
        return {kind: 'Exact', lower: Number(prob.lowerBound()), upper: Number(prob.upperBound())};
    }
    if (prob instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Interval')) {
        return {kind: 'Interval', lower: Number(prob.lowerBound()), upper: Number(prob.upperBound())};
    }
    if (prob instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Baseline')) {
        return {kind: 'Baseline', lower: Number(prob.lowerBound()), upper: Number(prob.upperBound())};
    }
    if (prob instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Sampled')) {
        return {kind: 'Sampled', lower: Number(prob.lowerBound()), upper: Number(prob.upperBound())};
    }
    if (prob instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Unknown')) {
        return {kind: 'Unknown', reason: String(prob.reason())};
    }
    if (prob instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$NeedsCondition')) {
        return {kind: 'NeedsCondition'};
    }
    if (prob instanceof this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Excluded')) {
        return {kind: 'Excluded'};
    }
    return {kind: String(prob)};
};

Probe.lootUiStackSignature = function(stack) {
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var Components = this.type('net.minecraft.core.component.DataComponents');
    var id = String(items.getKey(stack.getItem()));
    var customName = stack.has(Components.CUSTOM_NAME) ? String(stack.get(Components.CUSTOM_NAME).getString()) : null;
    var potion = null;
    if (stack.has(Components.POTION_CONTENTS)) {
        var contents = stack.get(Components.POTION_CONTENTS);
        if (contents.potion().isPresent()) {
            potion = String(contents.potion().get().unwrapKey().map(function(k) { return String(k.location()); }).orElse('inline'));
        }
    }
    var enchants = {};
    var stored = stack.has(Components.STORED_ENCHANTMENTS) ? stack.get(Components.STORED_ENCHANTMENTS) : stack.get(Components.ENCHANTMENTS);
    if (stored !== null && !stored.isEmpty()) {
        stored.entrySet().forEach(function(e) {
            var eid = String(e.getKey().unwrapKey().map(function(k) { return String(k.location()); }).orElse('inline'));
            enchants[eid] = Number(e.getIntValue());
        });
    }
    return {
        id: id,
        name: customName,
        potion: potion,
        customModelData: stack.has(Components.CUSTOM_MODEL_DATA)
            ? Number(stack.get(Components.CUSTOM_MODEL_DATA).value()) : null,
        enchants: enchants,
        smeltedOrInstrument: stack.has(Components.INSTRUMENT) || stack.has(Components.SUSPICIOUS_STEW_EFFECTS) || stack.has(Components.CONTAINER)
    };
};

/* ===== 服务端能力 ===== */

Probe.lootUiCatalogSnapshot = function(tableIds) {
    var server = this.server();
    var Catalog = this.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    Catalog.ensureLoaded(server);
    var gen = Number(Catalog.currentGenerationId());
    var baseline = {};
    Catalog.baselineCounts().forEach(function(status, count) { baseline[String(status)] = Number(count); });
    var failures = {};
    Catalog.compileFailures().forEach(function(id, ex) { failures[String(id)] = String(ex); });
    var tables = {};
    var self = this;
    tableIds.forEach(function(raw) {
        var id = self.id(raw);
        var display = Catalog.displayTable(id);
        var statik = Catalog.staticTable(id);
        var def = display !== null ? display : statik;
        if (def === null) {
            tables[raw] = null;
            return;
        }
        var items = [];
        def.items().forEach(function(item) {
            var paths = item.acquisitionPaths();
            var firstConditions = [];
            var luckTrend = 'NONE', luckMin = null, bonusRollsGate = null;
            if (!paths.isEmpty()) {
                var p0 = paths.get(0);
                var gate = p0.luckGate();
                if (gate !== null) {
                    luckTrend = String(gate.trend());
                    if (gate.minLuck().isPresent()) luckMin = Number(gate.minLuck().getAsDouble());
                    if (gate.bonusRollsGate().isPresent()) bonusRollsGate = Number(gate.bonusRollsGate().getAsDouble());
                }
                p0.allConditions().forEach(function(c) {
                    var fidelity = c.metadata().get('analysis_fidelity');
                    firstConditions.push({
                        type: String(c.conditionType()),
                        fidelity: fidelity === null ? 'full' : String(fidelity),
                        kind: String(c.kind())
                    });
                });
            }
            items.push({
                id: String(item.id()),
                signature: String(item.signature().toStoredKey()),
                sigKind: String(item.signature().type()),
                probability: self.lootUiProbMeta(item.probability()),
                luckTrend: luckTrend,
                luckMin: luckMin,
                bonusRollsGate: bonusRollsGate,
                pathCount: Number(paths.size()),
                conditions: firstConditions
            });
        });
        var children = [];
        def.childTables().forEach(function(c) { children.push(String(c)); });
        var category = Catalog.catalogCategory(id);
        tables[raw] = {
            category: category === null ? null : String(category),
            evaluationStatus: String(def.evaluationStatus()),
            possibleUnlisted: Boolean(def.possibleUnlisted()),
            tracked: Boolean(Catalog.tracked(id)),
            children: children,
            items: items
        };
    });
    var worker = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker').get();
    return {generation: gen, busy: Boolean(worker.isBusy()), baselineCounts: baseline, compileFailures: failures, tables: tables};
};

Probe.lootUiGiveJournal = function() {
    var player = this.player();
    var items = this.type('com.meteorite.unsuspiciousblock.core.item.ModItems');
    var ItemStack = this.type('net.minecraft.world.item.ItemStack');
    player.getInventory().setItem(1, new ItemStack(items.ARCHAEOLOGY_JOURNAL));
    player.getInventory().selected = 0;
    player.inventoryMenu.broadcastChanges();
    return true;
};

Probe.lootUiSampleBatch = function(tableId, options, seeds) {
    var server = this.server();
    var player = this.player();
    var world = player.serverLevel();
    var registries = this.type('net.minecraft.core.registries.Registries');
    var BuiltInRegistries = this.type('net.minecraft.core.registries.BuiltInRegistries');
    var ResourceKey = this.type('net.minecraft.resources.ResourceKey');
    var key = ResourceKey.create(registries.LOOT_TABLE, this.id(tableId));
    var loot = server.reloadableRegistries().getLootTable(key);
    var paramSet = loot.getParamSet();
    var types = this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams');
    var posVec = options.pos ? new (this.type('net.minecraft.world.phys.Vec3'))(options.pos[0], options.pos[1], options.pos[2]) : player.position();
    var builder = new (this.type('net.minecraft.world.level.storage.loot.LootParams$Builder'))(world);
    if (paramSet.getAllowed().contains(types.ORIGIN)) {
        builder.withParameter(types.ORIGIN, posVec);
    }
    if (paramSet.getAllowed().contains(types.THIS_ENTITY)) {
        builder.withParameter(types.THIS_ENTITY, player);
    }
    if (paramSet.getAllowed().contains(types.BLOCK_STATE)) {
        var block = BuiltInRegistries.BLOCK.get(this.id(options.block || 'minecraft:suspicious_sand'));
        var blockState = block.defaultBlockState();
        builder.withParameter(types.BLOCK_STATE, blockState);
    }
    if (paramSet.getAllowed().contains(types.TOOL)) {
        var ItemStack = this.type('net.minecraft.world.item.ItemStack');
        var toolStack = options.tool ? new ItemStack(BuiltInRegistries.ITEM.get(this.id(options.tool))) : ItemStack.EMPTY;
        if (options.enchantments && !toolStack.isEmpty()) {
            var enchLookup = server.registryAccess().lookupOrThrow(registries.ENCHANTMENT);
            var selfEnch = this;
            Object.keys(options.enchantments).forEach(function(enchId) {
                var enchKey = ResourceKey.create(registries.ENCHANTMENT, selfEnch.id(enchId));
                var holder = enchLookup.getOrThrow(enchKey);
                toolStack.enchant(holder, Number(options.enchantments[enchId]));
            });
        }
        builder.withParameter(types.TOOL, toolStack);
    }
    var luck = options.luck !== undefined ? Number(options.luck) : Number(player.getLuck());
    builder.withLuck(luck);
    var params = builder.create(paramSet);
    var byItem = {};
    var byCustomName = {};
    var self = this;
    seeds.forEach(function(seed) {
        var counts = {};
        loot.getRandomItems(params, seed).forEach(function(stack) {
            if (stack.isEmpty()) return;
            var cnt = Number(stack.getCount());
            var info = self.lootUiStackSignature(stack);
            if (!byItem[info.id]) byItem[info.id] = {draws: 0, drops: 0, count: 0, quantities: {}, variants: {}};
            byItem[info.id].drops += 1;
            byItem[info.id].count += cnt;
            var variant = JSON.stringify(info);
            byItem[info.id].variants[variant] = (byItem[info.id].variants[variant] || 0) + cnt;
            counts[info.id] = (counts[info.id] || 0) + cnt;
            if (info.name) {
                byCustomName[info.name] = (byCustomName[info.name] || 0) + cnt;
            }
        });
        Object.keys(counts).forEach(function(id) {
            var item = byItem[id];
            var quantity = counts[id];
            item.draws++;
            item.quantities[quantity] = (item.quantities[quantity] || 0) + 1;
        });
    });
    return {
        draws: seeds.length,
        luck: luck,
        origin: [Number(posVec.x()), Number(posVec.y()), Number(posVec.z())],
        raining: Boolean(world.isRaining()),
        dayTime: Number(world.getDayTime() % 24000),
        byItem: byItem,
        byCustomName: byCustomName
    };
};

Probe.lootUiWorldEnvironment = function() {
    var player = this.player();
    var world = player.serverLevel();
    var pos = player.blockPosition();
    return {
        biome: String(world.getBiome(pos).getRegisteredName()),
        raining: Boolean(world.isRaining()),
        dayTime: Number(world.getDayTime() % 24000),
        luck: Number(player.getLuck()),
        position: [Number(player.getX()), Number(player.getY()), Number(player.getZ())]
    };
};

/* ===== 客户端真实 UI 渲染与排版度量 ===== */

Probe.lootUiSetAdvancedTooltips = function(enabled) {
    var client = this.client();
    client.options.advancedItemTooltips = Boolean(enabled);
    return Boolean(client.options.advancedItemTooltips);
};

Probe.lootUiSwitchLanguage = function(langCode) {
    var client = this.client();
    client.options.languageCode = String(langCode);
    client.getLanguageManager().setSelected(String(langCode));
    client.options.save();
    this.lootUiLangFuture = client.reloadResourcePacks();
    return true;
};

Probe.lootUiChestStacks = function() {
    var menu = this.client().player.containerMenu;
    var stacks = [];
    for (var i = 0; i < 27 && i < menu.slots.size(); i++) {
        var stack = menu.getSlot(i).getItem();
        if (!stack.isEmpty()) {
            var info = this.lootUiStackSignature(stack);
            info.slot = i;
            info.count = Number(stack.getCount());
            stacks.push(info);
        }
    }
    return stacks;
};

Probe.lootUiQuickTakeOpenChest = function() {
    var client = this.client();
    var player = client.player;
    var menu = player.containerMenu;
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

Probe.lootUiLanguageState = function() {
    var client = this.client();
    return {
        selected: String(client.getLanguageManager().getSelected()),
        overlay: client.getOverlay() !== null,
        done: this.lootUiLangFuture == null ? true : Boolean(this.lootUiLangFuture.isDone())
    };
};

Probe.lootUiFindGridCells = function() {
    var client = this.client();
    var screen = client.screen;
    if (screen === null) return null;
    var viewport = screen.viewport();
    var layout = this.type('com.meteorite.unsuspiciousblock.client.ui.layout.JournalLayout');
    var RightPage = this.type('com.meteorite.unsuspiciousblock.client.ui.panel.RightPageContainer');
    // @java static RightPageContainer#bookmarkWidth(Font) -> int
    // @java static JournalBookBackground#compute(int,int,int) -> BookLayout
    var book = this.type('com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground')
        .compute(viewport.logicalWidth(), viewport.logicalHeight(), RightPage.bookmarkWidth(client.font));
    var Grid = this.type('com.meteorite.meteosuikit.api.layout.UiGridMetrics');
    var UiRect = this.type('com.meteorite.meteosuikit.api.geometry.UiRect');
    var metrics = new Grid(layout.GRID_CELLS_PER_ROW, layout.GRID_CELL_WIDTH,
        layout.GRID_CELL_HEIGHT, layout.GRID_COLUMN_GAP, 0);
    var cells = [];
    for (var i = 0; i < layout.GRID_ITEMS_PER_PAGE; i++) {
        var r = metrics.cellBounds(i);
        var logicalRect = new UiRect(book.rightPageX() + layout.GRID_LEFT_PAD + r.x(),
            book.rightPageY() + layout.GRID_TOP + r.y(), r.width(), r.height());
        var projected = viewport.project(logicalRect);
        cells.push({
            index: i,
            x: Number(projected.x() + projected.width() / 2),
            y: Number(projected.y() + projected.height() / 2),
            bounds: {x: Number(projected.x()), y: Number(projected.y()), width: Number(projected.width()), height: Number(projected.height())}
        });
    }
    return {
        rightPage: {x: Number(book.rightPageX()), y: Number(book.rightPageY()), w: Number(book.rightPageWidth()), h: Number(book.rightPageHeight())},
        cells: cells
    };
};

Probe.lootUiScreenHitTest = function(screen, x, y) {
    if (screen === null) return null;
    var JournalScreenClass = this.type('com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen');
    if (screen instanceof JournalScreenClass) {
        // @java method ArchaeologyJournalScreen#inspectPointerHit(double,double) -> UiPointerHit
        return screen.inspectPointerHit(Number(x), Number(y));
    }
    return null;
};

Probe.lootUiReadGridPanelState = function(cellX, cellY) {
    var screen = this.client().screen;
    if (screen === null) return null;
    var hit = this.lootUiScreenHitTest(screen, cellX, cellY);
    if (hit === null) return null;
    var GridPanelClass = this.type('com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel');
    var gridPanel = null;
    hit.rows().forEach(function(row) {
        if (row.owner() instanceof GridPanelClass) gridPanel = row.owner();
    });
    if (gridPanel === null) return null;
    var slots = [];
    gridPanel.visibleCellSnapshots().forEach(function(cell) {
        slots.push({
            index: Number(cell.index()),
            key: String(cell.key()),
            unlocked: Boolean(cell.unlocked()),
            renderedName: cell.renderedName() === null ? null : String(cell.renderedName()),
            renderedProbability: cell.renderedProbability() === null ? null : String(cell.renderedProbability())
        });
    });
    var activeGroup = gridPanel.getActiveGroup();
    return {
        page: Number(gridPanel.getPage()),
        pageCount: Number(gridPanel.pageCount()),
        activeGroup: activeGroup === null ? null : String(activeGroup),
        slots: slots
    };
};

Probe.lootUiReadSequence = function(seq) {
    var FormattedCharSink = this.type('net.minecraft.util.FormattedCharSink');
    var StringBuilder = this.type('java.lang.StringBuilder');
    var sb = new StringBuilder();
    var colors = {};
    var italic = false;
    var bold = false;
    var sink = new FormattedCharSink({
        accept: function(pos, style, codePoint) {
            sb.appendCodePoint(codePoint);
            var col = style.getColor();
            if (col !== null) {
                var hex = ('000000' + (Number(col.getValue()) >>> 0).toString(16)).slice(-6);
                colors['#' + hex] = true;
            }
            if (style.isItalic()) italic = true;
            if (style.isBold()) bold = true;
            return true;
        }
    });
    seq.accept(sink);
    return {text: String(sb.toString()), colors: Object.keys(colors), italic: italic, bold: bold};
};

Probe.lootUiMeasureTooltipAt = function(x, y) {
    this.movePointer(x, y);
    var client = this.client();
    var screen = client.screen;
    if (screen === null) return {hasTooltip: false};
    var hit = this.lootUiScreenHitTest(screen, x, y);
    var Rich = this.type('com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip');
    // @java static JournalRichTooltip#extractSpec(UiPointerHit) -> UiRichTooltipSpec
    var spec = Rich.extractSpec(hit);
    if (spec === null) return {hasTooltip: false};

    var font = client.font;
    var guiWidth = client.getWindow().getGuiScaledWidth();
    var guiHeight = client.getWindow().getGuiScaledHeight();
    // @java static JournalRichTooltip#inspect(Font,UiRichTooltipSpec,int,int) -> LayoutSnapshot
    var layoutSnap = Rich.inspect(font, spec, guiWidth, guiHeight);
    if (layoutSnap === null) return {hasTooltip: false};

    var renderedRows = [];
    var maxRowWidth = 0;
    var self = this;
    layoutSnap.rows().forEach(function(row) {
        var kind = String(row.kind());
        var w = Number(row.width()), h = Number(row.height());
        if (w > maxRowWidth) maxRowWidth = w;
        if (kind === 'TEXT' || kind === 'ICON') {
            var seqInfo = self.lootUiReadSequence(row.sequence());
            renderedRows.push({
                type: kind === 'ICON' ? 'IconRow' : 'TextRow',
                text: seqInfo.text,
                width: w,
                height: h,
                colors: seqInfo.colors,
                italic: seqInfo.italic,
                bold: seqInfo.bold
            });
        } else if (kind === 'CHIP_FLOW') {
            var chips = [];
            row.chips().forEach(function(chip) {
                chips.push({
                    text: String(chip.text()),
                    pill: Boolean(chip.pill()),
                    width: Number(chip.width())
                });
            });
            renderedRows.push({type: 'ChipFlowRow', width: w, height: h, chips: chips});
        } else if (kind === 'SECTION_HEADER') {
            var sub = row.subtitle();
            renderedRows.push({
                type: 'PathHeaderRow',
                badge: String(row.badge()),
                subtitle: sub === null ? null : String(sub.getString()),
                width: w,
                height: h
            });
        } else {
            var typeMap = {DIVIDER: 'DividerRow', BLANK: 'BlankGap', IMAGE: 'ImageBlock'};
            renderedRows.push({type: typeMap[kind] || kind, width: w, height: h});
        }
    });
    // @java static JournalRichTooltip#overflowHintKey(UiRichTooltipSpec) -> String
    var overflowHintKey = Rich.overflowHintKey(spec);
    var TooltipBridge = this.type('com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge');
    // @java static ClientTooltipBridge#isExpandKeyDown() -> boolean
    var shiftDown = TooltipBridge.isExpandKeyDown();
    return {
        hasTooltip: true,
        advancedIds: Boolean(client.options.advancedItemTooltips),
        shiftDown: Boolean(shiftDown),
        guiScreen: [Number(guiWidth), Number(guiHeight)],
        budget: Number(layoutSnap.budget()),
        defaultBudget: Number(layoutSnap.defaultBudget()),
        wideBudget: Number(layoutSnap.wideBudget()),
        widened: Boolean(layoutSnap.widened()),
        clipped: Boolean(layoutSnap.clipped()),
        overflowHintKey: overflowHintKey === null ? null : String(overflowHintKey),
        maxRowWidth: maxRowWidth,
        totalHeight: Number(layoutSnap.contentHeight()),
        maxContentHeight: Number(layoutSnap.maxContentHeight()),
        renderedRows: renderedRows
    };
};

Probe.lootUiTurnGridPage = function(direction) {
    var cells = this.lootUiFindGridCells();
    if (cells === null || cells.cells.length === 0) return false;
    var c = cells.cells[0];
    return Boolean(this.client().screen.mouseScrolled(c.x, c.y, 0, Number(direction)));
};

Probe.lootUiScenarioSnapshot = function(tableId) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(tableId);
    var snapshot = session.snapshot(id);
    if (snapshot === null) return null;
    var choice = snapshot.choice();
    var params = choice.params();
    var structure = snapshot.structure();
    var measurement = snapshot.measurement();
    var self = this;
    var items = {};
    if (measurement !== null) {
        measurement.items().forEach(function(item) {
            items[String(item.signature().toStoredKey())] = {
                id: String(item.id()),
                probability: self.lootUiProbMeta(item.probability()),
                displayName: String(item.displayName().getString())
            };
        });
    }
    var notices = [];
    var owner = measurement !== null ? measurement : structure;
    owner.modifierNotices().notices().forEach(function(n) {
        notices.push({id: String(n.id()), impact: String(n.impact()), source: String(n.source().getString()),
            worldDependent: Boolean(n.worldDependent())});
    });
    var causes = [];
    if (measurement !== null) {
        measurement.causes().forEach(function(k, vals) {
            vals.forEach(function(v) {
                causes.push({reason: String(v.reason()), operation: String(v.operation()), stage: String(v.stage())});
            });
        });
    }
    var disabled = [];
    choice.disabledMods().forEach(function(m) { disabled.push(String(m)); });
    var activeConditions = [];
    choice.conditions().forEach(function(c) { activeConditions.push(String(c)); });
    var controllableMods = {};
    var conditionLabels = {};
    var desc = snapshot.descriptor();
    if (desc !== null && desc.options() !== null) {
        var controls = desc.options().controls();
        controls.mods().forEach(function(k, v) { controllableMods[String(k)] = String(v.getString()); });
        controls.conditions().forEach(function(opt) {
            conditionLabels[String(opt.id())] = String(opt.condition().description().getString());
        });
    }
    return {
        status: String(snapshot.status().key()),
        environment: String(choice.environment()),
        luck: Number(params.luck()),
        tool: String(params.toolId()),
        disabledMods: disabled,
        controllableMods: controllableMods,
        conditions: activeConditions,
        conditionLabels: conditionLabels,
        notes: snapshot.notes().stream().map(function(c) { return String(c.getString()); }).toList().toArray().map(String),
        measurementStatus: measurement === null ? null : String(measurement.evaluationStatus()),
        possibleUnlisted: measurement !== null ? Boolean(measurement.possibleUnlisted()) : Boolean(structure.possibleUnlisted()),
        items: items,
        notices: notices,
        causes: causes
    };
};

Probe.lootUiScenarioVisibleTextNodes = function() {
    var layout = this.layout();
    return layout.nodes.map(function(n) {
        return {key: n.key, kind: n.kind, text: n.text, name: n.name, enabled: n.enabled, visible: n.visible,
            x: n.x, y: n.y, width: n.width, height: n.height, clip: n.clip};
    });
};

Probe.lootUiReadControlTooltip = function(selector) {
    var nodes = this.layout().nodes.filter(function(n) {
        if (!n.visible || !n.enabled) return false;
        if (selector.key !== undefined && n.key !== selector.key) return false;
        if (selector.text !== undefined && n.text !== selector.text) return false;
        if (selector.name !== undefined && n.name !== selector.name) return false;
        return true;
    });
    if (nodes.length !== 1) return {found: nodes.length};
    var clip = nodes[0].clip;
    var cx = clip.x + clip.width / 2, cy = clip.y + clip.height / 2;
    var measured = this.lootUiMeasureTooltipAt(cx, cy);
    measured.found = 1;
    measured.control = nodes[0];
    return measured;
};

Probe.lootUiEditNumber = function(label, value, actionLabel) {
    return this.editNumber(label, value, actionLabel);
};
