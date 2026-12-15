/* 纯检查物品 Tooltip 的可复用探针辅助脚本（服务端真实状态同步 + 客户端真实槽位悬停提取）。 */

Probe.openTooltipChest = function() {
    var pos = new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1);
    // @java static TooltipProbe#openChest(ServerPlayer,BlockPos) -> String
    return JSON.parse(String(this.type('com.meteorite.tools.probe.server.TooltipProbe').openChest(this.player(), pos)));
};

Probe.setServerCatState = function(bond, lives, established) {
    // @java static TooltipProbe#setCatState(ServerPlayer,int,int,boolean) -> String
    return JSON.parse(String(this.type('com.meteorite.tools.probe.server.TooltipProbe')
        .setCatState(this.player(), Number(bond), Number(lives), Boolean(established))));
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
    this.client().getToasts().clear();
    return true;
};

Probe.inspectHoveredSlotTooltip = function(slotIndex, advanced) {
    var client = this.client();
    var screen = client.screen;
    var AbstractContainerScreen = this.type('net.minecraft.client.gui.screens.inventory.AbstractContainerScreen');
    if (screen === null || !(screen instanceof AbstractContainerScreen)) {
        return { hovered: false, reason: 'no_container_screen', lines: [] };
    }
    var target = screen.getMenu().getSlot(Number(slotIndex));
    var hovered = screen.getSlotUnderMouse();
    if (hovered === null || hovered !== target) {
        return { hovered: false, reason: 'slot_not_hovered', lines: [] };
    }
    var stack = hovered.getItem();
    var TooltipContext = this.type('net.minecraft.world.item.Item$TooltipContext');
    var TooltipFlag = this.type('net.minecraft.world.item.TooltipFlag');
    var StyledConsumer = this.type('net.minecraft.network.chat.FormattedText$StyledContentConsumer');
    var Style = this.type('net.minecraft.network.chat.Style');
    var Optional = this.type('java.util.Optional');
    var Screen = this.type('net.minecraft.client.gui.screens.Screen');
    var flag = advanced ? TooltipFlag.ADVANCED : TooltipFlag.NORMAL;
    var lines = stack.getTooltipLines(TooltipContext.of(client.level), client.player, flag);
    var font = client.font;
    var result = [];
    for (var i = 0; i < lines.size(); i++) {
        var line = lines.get(i);
        var spans = [];
        line.visit(new StyledConsumer({
            accept: function(style, part) {
                var color = style.getColor();
                var hex = null;
                var colorName = null;
                if (color !== null) {
                    colorName = String(color.serialize());
                    hex = '#' + ('000000' + (Number(color.getValue()) & 0xFFFFFF).toString(16)).slice(-6);
                }
                spans.push({
                    text: String(part),
                    color: colorName,
                    hex: hex,
                    italic: Boolean(style.isItalic()),
                    bold: Boolean(style.isBold())
                });
                return Optional.empty();
            }
        }), Style.EMPTY);
        result.push({
            index: i,
            text: String(line.getString()),
            widthPx: Number(font.width(line)),
            spans: spans
        });
    }
    return {
        hovered: true,
        shiftObserved: Boolean(Screen.hasShiftDown()),
        item: String(stack.getItem()),
        hasTooltipImage: Boolean(stack.getTooltipImage().isPresent()),
        lines: result
    };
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
    client.getToasts().clear();
    return { slot: Number(slotIndex), x: x, y: y, px: px, py: py };
};

Probe.isContainerSlotHovered = function(slotIndex) {
    var client = this.client();
    var screen = client.screen;
    if (screen === null) return false;
    var target = screen.getMenu().getSlot(Number(slotIndex));
    var hovered = screen.getSlotUnderMouse();
    return hovered !== null && hovered === target;
};
