// 读取复合 Debug 战利品表与活动界面的实际状态。

Probe.lootUiBlockTarget = function(x, y, z) {
    var client = this.client();
    var hit = client.hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return client.screen === null && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};

Probe.lootUiBrushState = function(x, y, z) {
    var pos = new (this.type('net.minecraft.core.BlockPos'))(x, y, z);
    // @java static ArchaeologyProbe#brushState(ServerLevel,BlockPos) -> String
    return JSON.parse(String(this.archaeologyBridge().brushState(this.player().serverLevel(), pos)));
};

Probe.lootUiGiveBrushAndJournal = function() {
    var player = this.player();
    var vanillaItems = this.type('net.minecraft.world.item.Items');
    var ItemStack = this.type('net.minecraft.world.item.ItemStack');
    player.getInventory().setItem(0, new ItemStack(vanillaItems.BRUSH));
    player.getInventory().setItem(1, this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id('unsuspiciousblock:archaeology_journal')).getDefaultInstance());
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
    var ids = new (this.type('java.util.ArrayList'))(), self = this;
    tableIds.forEach(function(id) { ids.add(self.id(id)); });
    // @java static LootCatalogProbe#uiCatalog(MinecraftServer,List) -> String
    return JSON.parse(String(this.lootCatalogBridge().uiCatalog(this.server(), ids)));
};

Probe.lootUiNaturalPresets = function(tableIds, preview) {
    var ids = new (this.type('java.util.ArrayList'))(), self = this;
    tableIds.forEach(function(id) { ids.add(self.id(id)); });
    // @java static LootCatalogProbe#naturalPresets(ServerPlayer,List,boolean) -> String
    return JSON.parse(String(this.lootCatalogBridge().naturalPresets(this.player(), ids, preview)));
};

Probe.lootUiGiveJournal = function() {
    var player = this.player();
    player.getInventory().setItem(1, this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id('unsuspiciousblock:archaeology_journal')).getDefaultInstance());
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

Probe.journalUiBridge = function() { return this.type('com.meteorite.tools.probe.client.JournalUiProbe'); };

Probe.lootUiFindGridCells = function() {
    // @java static JournalUiProbe#gridCells(Minecraft) -> String
    return JSON.parse(String(this.journalUiBridge().gridCells(this.client())));
};

Probe.lootUiReadGridPanelState = function(x, y) {
    // @java static JournalUiProbe#gridAt(Minecraft,double,double) -> String
    return JSON.parse(String(this.journalUiBridge().gridAt(this.client(), x, y)));
};

Probe.lootUiMeasureTooltipAt = function(x, y) {
    this.movePointer(x, y);
    // @java static JournalUiProbe#tooltipAt(Minecraft,double,double) -> String
    return JSON.parse(String(this.journalUiBridge().tooltipAt(this.client(), x, y)));
};

Probe.lootUiTurnGridPage = function(direction) {
    var cells = this.lootUiFindGridCells();
    if (cells === null || cells.cells.length === 0) return false;
    var c = cells.cells[0];
    return Boolean(this.client().screen.mouseScrolled(c.x, c.y, 0, Number(direction)));
};

Probe.lootUiScenarioSnapshot = function(tableId) {
    // @java static ScenarioClientProbe#snapshot(ResourceLocation) -> String
    return JSON.parse(String(this.scenarioBridge().snapshot(this.id(tableId))));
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
