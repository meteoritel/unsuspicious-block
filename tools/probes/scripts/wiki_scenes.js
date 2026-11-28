var Intro = {};

Intro.itemId = function(stack) {
    return String(Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.getKey(stack.getItem()));
};

Intro.position = function(pos) {
    return [Number(pos.getX()), Number(pos.getY()), Number(pos.getZ())];
};

Intro.lookFrom = function(origin, target) {
    var dx = target[0] - origin[0], dy = target[1] - origin[1] - 1.62, dz = target[2] - origin[2];
    var yaw = Math.atan2(-dx, dz) * 180 / Math.PI;
    var pitch = -Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * 180 / Math.PI;
    Probe.command('tp UsbProbe ' + origin.map(function(value) { return value.toFixed(3); }).join(' ') + ' ' + yaw + ' ' + pitch);
    return {origin: origin, yaw: yaw, pitch: pitch};
};

Intro.dune = function(x, z, rx, rz, height) {
    var command = Probe.command.bind(Probe);
    for (var dx = -rx; dx <= rx; dx++) {
        for (var dz = -rz; dz <= rz; dz++) {
            var distance = dx * dx / (rx * rx) + dz * dz / (rz * rz);
            var h = Math.floor(height * Math.max(0, 1 - distance));
            if (h < 1) continue;
            command('fill ' + (x + dx) + ' 100 ' + (z + dz) + ' ' + (x + dx) + ' ' + (99 + h) + ' ' + (z + dz) + ' minecraft:sand');
        }
    }
    return true;
};

Intro.equipReader = function() {
    var player = Probe.player(), inventory = player.getInventory();
    var reader = Probe.type('com.meteorite.unsuspiciousblock.core.item.ModItems').SUSPICIOUS_READER.getDefaultInstance();
    Probe.type('com.meteorite.unsuspiciousblock.core.item.SuspiciousReaderItem').setScanLevel(reader, 3);
    inventory.clearContent();
    inventory.selected = 0;
    inventory.setItem(0, reader);
    player.inventoryMenu.broadcastChanges();
    return true;
};

Intro.desertDetails = function() {
    [[-10,5,3],[-14,12,3],[9,12,2],[15,5,3],[1,18,2],[8,-7,2]].forEach(function(cactus) {
        Probe.command('fill ' + cactus[0] + ' 100 ' + cactus[1] + ' ' + cactus[0] + ' ' + (99 + cactus[2]) + ' ' + cactus[1] + ' minecraft:cactus');
    });
    [[-6,8],[7,6],[10,1],[-4,10],[11,9],[-9,-2],[3,14]].forEach(function(bush) {
        Probe.command('setblock ' + bush[0] + ' 100 ' + bush[1] + ' minecraft:dead_bush');
    });
    return true;
};

Intro.hit = function() {
    var mc = Probe.client(), hit = mc.hitResult;
    if (!(hit instanceof Probe.type('net.minecraft.world.phys.BlockHitResult')) || String(hit.getType()) !== 'BLOCK') return null;
    var pos = hit.getBlockPos();
    return {pos: Intro.position(pos), face: String(hit.getDirection()), item: Intro.itemId(mc.player.getMainHandItem())};
};

Intro.scan = function() {
    var state = Probe.type('com.meteorite.unsuspiciousblock.client.state.ReaderScanHudState');
    var snap = state.snapshot(), focused = state.focusedTarget(), targets = [];
    for (var i = 0; i < snap.blocks().size(); i++) {
        var target = snap.blocks().get(i), entry = target.entry();
        targets.push({pos: Intro.position(target.pos()), id: entry.isEmpty() ? null : String(entry.itemId()), count: Number(entry.count())});
    }
    return {range: Boolean(snap.range()), alpha: Number(snap.alpha(state.now())), targets: targets,
        focused: focused === null ? null : Intro.position(focused.pos())};
};

Intro.carryEye = function() {
    var player = Probe.player();
    player.getInventory().clearContent();
    player.getInventory().selected = 0;
    player.getInventory().setItem(4, Probe.type('com.meteorite.unsuspiciousblock.core.item.ModItems').EYE_OF_CAT.getDefaultInstance());
    player.inventoryMenu.broadcastChanges();
    return true;
};

Intro.item = function(id, count, damage, cost, enchants) {
    var p = Probe.player();
    var registry = p.registryAccess().registryOrThrow(Probe.type('net.minecraft.core.registries.Registries').ENCHANTMENT);
    var components = Probe.type('net.minecraft.core.component.DataComponents');
    var item = Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(Probe.id(id)).getDefaultInstance();
    item.setCount(count);
    if (damage > 0) item.setDamageValue(damage);
    if (cost > 0) item.set(components.REPAIR_COST, new (Probe.type('java.lang.Integer'))(cost));
    enchants.forEach(function(pair) { item.enchant(registry.getHolder(Probe.id('minecraft:' + pair[0])).orElseThrow(), pair[1]); });
    return item;
};

Intro.enchantmentSeed = function() {
    var player = Probe.player();
    var stack = Intro.item('minecraft:fishing_rod', 1, 0, 0, []);
    var registry = player.registryAccess().registryOrThrow(Probe.type('net.minecraft.core.registries.Registries').ENCHANTMENT);
    var pool = registry.getTag(Probe.type('net.minecraft.tags.EnchantmentTags').IN_ENCHANTING_TABLE).orElseThrow();
    var helper = Probe.type('net.minecraft.world.item.enchantment.EnchantmentHelper');
    var random = Probe.type('net.minecraft.util.RandomSource');
    for (var attempt = 0; attempt < 1024; attempt++) {
        var seed = Number(player.getEnchantmentSeed());
        var chosen = helper.selectEnchantment(random.create((seed + 2) | 0), stack, 30, pool.stream());
        if (chosen.size() === 2) {
            var ids = [], bothLevelTwo = true;
            for (var i = 0; i < chosen.size(); i++) {
                var entry = chosen.get(i);
                ids.push(String(entry.enchantment.unwrapKey().orElseThrow().location()));
                bothLevelTwo = bothLevelTwo && Number(entry.level) === 2;
            }
            if (bothLevelTwo && ids.indexOf('unsuspiciousblock:mud_dredging') >= 0
                    && ids.indexOf('minecraft:luck_of_the_sea') >= 0) return ids;
        }
        player.onEnchantmentPerformed(stack, 0);
    }
    throw new Error('Fishing rod preview did not roll Mud Dredging II and Luck of the Sea II');
};

Intro.fillMenu = function(kind) {
    var menu = Probe.player().containerMenu, left, right;
    if (kind === 'anvil') {
        left = Intro.item('minecraft:bow', 1, 180, 3, [['power', 3], ['infinity', 1]]);
        right = Intro.item('minecraft:bow', 1, 295, 1, [['power', 3], ['punch', 1], ['mending', 1]]);
    } else if (kind === 'grindstone') {
        left = Intro.item('minecraft:diamond_pickaxe', 1, 920, 7, [['efficiency', 4], ['unbreaking', 3], ['vanishing_curse', 1]]);
        right = Intro.item('minecraft:diamond_pickaxe', 1, 1050, 3, [['efficiency', 2], ['fortune', 2]]);
    } else {
        left = Intro.item('minecraft:fishing_rod', 1, 0, 0, []);
        right = Intro.item('minecraft:lapis_lazuli', 3, 0, 0, []);
    }
    menu.getSlot(1).set(right);
    menu.getSlot(0).set(left);
    menu.broadcastChanges();
    return {menu: menu.containerId, left: Intro.itemId(left), right: Intro.itemId(right)};
};

Intro.menu = function() {
    var screen = Probe.client().screen;
    var name = Probe.screenName();
    if (!name || !/(Anvil|Grindstone|Enchantment)Screen$/.test(name)) return null;
    var menu = screen.getMenu();
    return {name: name, id: menu.containerId,
        left: Intro.itemId(menu.getSlot(0).getItem()), right: Intro.itemId(menu.getSlot(1).getItem())};
};

Intro.hoverSlot = function(index) {
    var screen = Probe.client().screen, slot = screen.getMenu().getSlot(index);
    return Probe.movePointer(Number(screen.getGuiLeft()) + Number(slot.x) + 14,
                             Number(screen.getGuiTop()) + Number(slot.y) + 4);
};

Intro.resultTooltip = function() {
    var mc = Probe.client(), screen = mc.screen, slot = screen.getMenu().getSlot(2);
    var hovered = screen.getSlotUnderMouse();
    if (hovered === null || hovered.index !== slot.index || slot.getItem().isEmpty()) return null;
    var TooltipContext = Probe.type('net.minecraft.world.item.Item$TooltipContext');
    var TooltipFlag = Probe.type('net.minecraft.world.item.TooltipFlag');
    var lines = slot.getItem().getTooltipLines(TooltipContext.of(mc.level), mc.player, TooltipFlag.NORMAL);
    var result = [];
    for (var i = 0; i < lines.size(); i++) result.push(String(lines.get(i).getString()));
    return result;
};

Intro.enchantmentOffer = function(index) {
    var mc = Probe.client(), screen = mc.screen, menu = screen.getMenu();
    var state = Probe.type('com.meteorite.unsuspiciousblock.client.enchantment.EnchantmentRevealClientState');
    var entries = state.getList(menu.containerId, index), result = [];
    if (entries === null) return null;
    for (var i = 0; i < entries.size(); i++) {
        var entry = entries.get(i);
        result.push({id: String(entry.enchantId()), level: Number(entry.level())});
    }
    return {cost: Number(menu.costs[index]), entries: result};
};

Intro.enchantHover = function(index) {
    var screen = Probe.client().screen;
    return Probe.movePointer(Number(screen.getGuiLeft()) + 165,
                             Number(screen.getGuiTop()) + 22 + 19 * index);
};

'Wiki screenshot scenes installed';
