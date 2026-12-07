Probe.nativeFishing = function(table, count, enchantmentLevel) {
    var player = this.player(), level = player.serverLevel();
    var key = this.type('net.minecraft.resources.ResourceKey').create(
        this.type('net.minecraft.core.registries.Registries').LOOT_TABLE, this.id(table));
    var loot = this.server().reloadableRegistries().getLootTable(key);
    var ItemStack = this.type('net.minecraft.world.item.ItemStack');
    var rod = new ItemStack(this.type('net.minecraft.world.item.Items').FISHING_ROD);
    var registries = this.type('net.minecraft.core.registries.Registries');
    if (enchantmentLevel > 0) {
        var enchantment = this.type('net.minecraft.resources.ResourceKey').create(registries.ENCHANTMENT, this.id('unsuspiciousblock:mud_dredging'));
        rod.enchant(level.registryAccess().registryOrThrow(registries.ENCHANTMENT).getHolderOrThrow(enchantment), enchantmentLevel);
    }
    var Param = this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParams');
    var Sets = this.type('net.minecraft.world.level.storage.loot.parameters.LootContextParamSets');
    var Builder = this.type('net.minecraft.world.level.storage.loot.LootParams$Builder');
    var previousHook = player.fishing;
    var hook = new (this.type('net.minecraft.world.entity.projectile.FishingHook'))(player, level, 0, 0);
    var params = new Builder(level).withParameter(Param.ORIGIN, player.position())
        .withParameter(Param.TOOL, rod).withOptionalParameter(Param.THIS_ENTITY, hook).create(Sets.FISHING);
    var registry = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM, items = {};
    try {
        for (var i = 1; i <= count; i++) {
            loot.getRandomItems(params, i).forEach(function(stack) {
                var id = String(registry.getKey(stack.getItem()));
                items[id] = (items[id] || 0) + Number(stack.getCount());
            });
        }
    } finally {
        player.fishing = previousHook;
    }
    return items;
};
Probe.nativeLootr = function(table) {
    var player = this.player(), level = player.serverLevel();
    var pos = player.blockPosition().east();
    var state = this.type('net.minecraft.core.registries.BuiltInRegistries').BLOCK
        .get(this.id('lootr:lootr_chest')).defaultBlockState();
    level.setBlockAndUpdate(pos, state);
    var provider = level.getBlockEntity(pos);
    var key = this.type('net.minecraft.resources.ResourceKey').create(
        this.type('net.minecraft.core.registries.Registries').LOOT_TABLE, this.id(table));
    provider.setLootTable(key, 125);
    var api = this.type('noobanidus.mods.lootr.common.api.LootrAPI');
    var first = api.getInventory(provider, player), again = api.getInventory(provider, player);
    var registry = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var identity = this.type('java.lang.System').identityHashCode;
    var found = [];
    for (var slot = 0; slot < first.getContainerSize(); slot++) {
        var stack = first.getItem(slot);
        if (!stack.isEmpty()) found.push(String(registry.getKey(stack.getItem())));
    }
    // @java static ArchaeologyProbe#tracksGeneratedLoot(Container) -> boolean
    return {items: found, same: identity(first) === identity(again),
            tracking: this.archaeologyBridge().tracksGeneratedLoot(first),
            journal: this.journal(table)};
};
