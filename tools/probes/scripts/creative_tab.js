Probe.creativeTabPages = function() {
    var screen = this.client().screen, Button = this.type('net.minecraft.client.gui.components.Button');
    var tabs = this.type('net.minecraft.core.registries.BuiltInRegistries').CREATIVE_MODE_TAB;
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var previous = null, next = null, children = screen.children().iterator();
    while (children.hasNext()) {
        var widget = children.next();
        if (!(widget instanceof Button)) continue;
        var label = String(widget.getMessage().getString());
        if (label === '<') previous = widget;
        if (label === '>') next = widget;
    }
    function turn(button) {
        if (button === null) return false;
        var page = screen.getCurrentPage();
        var pos = {x: button.getX() + button.getWidth() / 2, y: button.getY() + button.getHeight() / 2};
        this.movePointer(pos.x, pos.y);
        this.pointer('press', pos);
        this.pointer('release', pos);
        return page !== screen.getCurrentPage();
    }
    var self = this;
    while (turn.call(self, previous)) {}
    var pages = [], visible, found = null;
    do {
        visible = [];
        var iterator = screen.getCurrentPage().getVisibleTabs().iterator();
        while (iterator.hasNext()) {
            var tab = iterator.next();
            var key = String(tabs.getKey(tab));
            visible.push(key);
            if (key === 'unsuspiciousblock:main') {
                var displayed = [], it = tab.getDisplayItems().iterator();
                while (it.hasNext()) displayed.push(String(items.getKey(it.next().getItem())));
                found = {
                    key: key,
                    visible: tab.shouldDisplay(),
                    title: String(tab.getDisplayName().getString()),
                    icon: String(items.getKey(tab.getIconItem().getItem())),
                    itemCount: displayed.length,
                    hasJournal: displayed.indexOf('unsuspiciousblock:archaeology_journal') >= 0
                };
            }
        }
        pages.push(visible);
    } while (found === null && turn.call(self, next));
    return {pages: pages, found: found};
};
