/* 物品 Tooltip 巡检：服务端容器样本与客户端悬停读回。 */

Probe.openTooltipChest = function() {
    var pos = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1);
    var player = this.player();
    var ids = JSON.parse(String(this.type('com.meteorite.tools.probe.server.TooltipProbe').openChest(player, pos))).slots;
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    return ids.map(function(id, slot) {
        var stack = player.containerMenu.getSlot(slot).getItem();
        return {
            id: id, slot: slot, item: String(items.getKey(stack.getItem())),
            components: String(stack.saveOptional(player.registryAccess()).getCompound('components'))
        };
    });
};

/* ===== 客户端能力 ===== */

Probe.containerReady = function(expectedSlots) {
    var screen = this.client().screen;
    var AbstractContainerScreen = this.type('net.minecraft.client.gui.screens.inventory.AbstractContainerScreen');
    if (screen === null || !(screen instanceof AbstractContainerScreen)) return false;
    var menu = screen.getMenu();
    for (var i = 0; i < expectedSlots; i++) {
        if (menu.getSlot(i).getItem().isEmpty()) return false;
    }
    return true;
};

Probe.hoveredTooltipInput = function() {
    var client = this.client();
    var screen = client.screen;
    var input = {
        hovered: false,
        lang: String(client.getLanguageManager().getSelected()),
        shiftObserved: Boolean(this.type('net.minecraft.client.gui.screens.Screen').hasShiftDown())
    };
    var AbstractContainerScreen = this.type('net.minecraft.client.gui.screens.inventory.AbstractContainerScreen');
    if (screen === null || !(screen instanceof AbstractContainerScreen)) {
        input.reason = 'no_container_screen';
        return input;
    }
    var hovered = screen.getSlotUnderMouse();
    if (hovered === null) {
        input.reason = 'slot_not_hovered';
        return input;
    }
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var stack = hovered.getItem();
    input.hovered = true;
    input.slot = Number(hovered.index);
    input.item = String(items.getKey(stack.getItem()));
    input.components = String(stack.saveOptional(client.player.registryAccess()).getCompound('components'));
    return input;
};

Probe.hoverContainerSlot = function(slotIndex) {
    var client = this.client();
    var screen = client.screen;
    var slot = screen.getMenu().getSlot(Number(slotIndex));
    var x = Number(screen.getGuiLeft()) + Number(slot.x) + 8;
    var y = Number(screen.getGuiTop()) + Number(slot.y) + 8;
    var window = client.getWindow();
    var px = x * window.getScreenWidth() / window.getGuiScaledWidth();
    var py = y * window.getScreenHeight() / window.getGuiScaledHeight();
    this.movePointer(x, y);
    return { slot: Number(slotIndex), x: x, y: y, px: px, py: py };
};
