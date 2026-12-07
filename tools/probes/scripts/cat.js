Probe.catLedger = function() {
    // @java static CatProbe#ledger() -> String
    return JSON.parse(String(this.catBridge().ledger()));
};

Probe.prepareForeignToken = function() {
    // @java static CatProbe#prepareBinding(ServerPlayer,boolean) -> String
    return JSON.parse(String(this.catBridge().prepareBinding(this.player(), true)));
};
Probe.prepareBlankTokens = function() {
    // @java static CatProbe#prepareBinding(ServerPlayer,boolean) -> String
    return JSON.parse(String(this.catBridge().prepareBinding(this.player(), false)));
};
Probe.bindingState = function() {
    // @java static CatProbe#binding(ServerPlayer) -> String
    return JSON.parse(String(this.catBridge().binding(this.player())));
};
Probe.prepareCatJourney = function() {
    this.resetCat();
    var player = this.player(), level = player.serverLevel();
    this.feedCat = this.type('net.minecraft.world.entity.EntityType').CAT.create(level);
    this.feedCat.setTame(true, false);
    this.feedCat.setOwnerUUID(player.getUUID());
    this.feedCat.setNoAi(true);
    this.feedCat.setNoGravity(true);
    this.feedCat.setPos(0.5, 100, 1.5);
    this.feedCat.setHealth(5);
    if (!level.addFreshEntity(this.feedCat)) throw new Error('喂食目标未加入世界');
    player.getInventory().selected = 0;
    player.getInventory().setItem(0, new (this.type('net.minecraft.world.item.ItemStack'))(this.type('net.minecraft.world.item.Items').COD, 3));
    player.inventoryMenu.broadcastChanges();
    return this.catJourneyState();
};
Probe.cleanCatJourney = function() {
    if (this.feedCat && !this.feedCat.isRemoved()) this.feedCat.discard();
    return this.resetCat();
};
Probe.carryCatToken = function() {
    this.player().getInventory().setItem(2, this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id('unsuspiciousblock:hand_of_cat')).getDefaultInstance());
    this.player().inventoryMenu.broadcastChanges();
    return true;
};
Probe.catJourneyState = function() {
    // @java static CatProbe#journey(ServerPlayer) -> String
    var result = JSON.parse(String(this.catBridge().journey(this.player())));
    result.target = String(this.feedCat.getUUID());
    result.owner = String(this.feedCat.getOwnerUUID());
    result.health = this.feedCat.getHealth();
    result.food = this.inventoryCount('minecraft:cod');
    return result;
};
Probe.injureFeedCat = function() {
    this.feedCat.setHealth(5);
    return this.catJourneyState();
};
