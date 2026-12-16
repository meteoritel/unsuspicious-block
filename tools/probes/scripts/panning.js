Probe.preparePanning = function(variant) {
    if (this.panTarget && !this.panTarget.isRemoved()) this.panTarget.discard();
    if (this.panSecond && !this.panSecond.isRemoved()) this.panSecond.discard();
    this.panSecond = null;
    this.panTarget = this.panningBridge().prepare(this.player(), variant === 'water');
    return this.panningState();
};
Probe.prepareSecondPanningTarget = function() {
    this.panSecond = this.panningBridge().secondTarget(this.player());
    return this.panningState();
};
Probe.aimPanningAtSecond = function() {
    // 只改变服务端视线，客户端持续按键并停在原目标上。
    this.player().setYRot(-18.435);
    return true;
};
Probe.panningState = function() {
    var player = this.player(), target = this.panTarget;
    var result = this.journal('unsuspiciousblock:gameplay/panning/river');
    var gold = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.get(this.id('minecraft:gold_nugget'));
    var total = this.inventoryCount('minecraft:gold_nugget');
    var drops = player.serverLevel().getEntitiesOfClass(this.type('net.minecraft.world.entity.item.ItemEntity'),
            new (this.type('net.minecraft.world.phys.AABB'))(-6, 98, -6, 6, 107, 6)).iterator();
    while (drops.hasNext()) { var stack = drops.next().getItem(); if (stack.is(gold)) total += Number(stack.getCount()); }
    result.produced = total;
    var state = JSON.parse(String(this.panningBridge().state(player, target, this.panSecond)));
    Object.keys(state).forEach(function(key) { result[key] = state[key]; });
    return result;
};
Probe.panningClientState = function() {
    return JSON.parse(String(this.type('com.meteorite.tools.probe.client.PanningClientProbe').state(this.client().player)));
};
Probe.panningClientProgress = function() {
    var snapshot = this.journal('unsuspiciousblock:gameplay/panning/river');
    return {unlocked: snapshot.unlocked, claimed: snapshot.claimed, items: snapshot.items};
};
Probe.panningClientLogCount = function() {
    return this.journalBridge().logCount(this.id('unsuspiciousblock:gameplay/panning/river'));
};
Probe.cleanPanning = function() {
    this.player().releaseUsingItem();
    if (this.panTarget && !this.panTarget.isRemoved()) this.panTarget.discard();
    if (this.panSecond && !this.panSecond.isRemoved()) this.panSecond.discard();
    this.player().clearFire();
    return true;
};
Probe.panningGeneration = function() {
    var result = JSON.parse(String(this.panningBridge().generation(this.server().overworld())));
    this.panningExpiry = result.expiry;
    delete result.expiry;
    return result;
};
Probe.panningLedgerExpiry = function() {
    return JSON.parse(String(this.panningBridge().expiry(this.server().overworld(), this.panningExpiry)));
};
