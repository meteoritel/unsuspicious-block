Probe.observationGreed = function () {
    var player = this.player();
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    var curios = this.type('top.theillusivec4.curios.api.CuriosApi').getCuriosInventory(player).orElseThrow();
    var ring = items.get(this.id('relics:ring_of_the_seven_deadly_sins'));
    var result = curios.findFirstCurio(ring);
    if (result.isEmpty()) return null;
    var stack = result.get().stack();
    var relic = ring.getRelicData(player, stack);
    var leveling = relic.getLevelingData();
    var ability = relic.getAbilitiesData().getAbilityData('greed');
    return {slot: String(result.get().slotContext().identifier()), usable: ability.canPlayerUse(player),
        chance: Number(ability.getStatData('chance').getValue()),
        experience: Number(leveling.getExperience()), sourceExperience: Number(leveling.getTotalSourceExperience()),
        nullified: Number(ability.getStatisticData().getMetricData('nullified_tables').getValue())};
};

Probe.observationEquipHeldRing = function () {
    var player = this.player(), held = player.getMainHandItem();
    var items = this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM;
    if (String(items.getKey(held.getItem())) !== 'relics:ring_of_the_seven_deadly_sins')
        throw new Error('主手缺少实际 Relics 戒指');
    var curios = this.type('top.theillusivec4.curios.api.CuriosApi').getCuriosInventory(player).orElseThrow();
    curios.setEquippedCurio('ring', 0, held.copy());
    return this.observationGreed();
};

Probe.observationClearRing = function () {
    var curios = this.type('top.theillusivec4.curios.api.CuriosApi').getCuriosInventory(this.player()).orElseThrow();
    curios.setEquippedCurio('ring', 0, this.type('net.minecraft.world.item.ItemStack').EMPTY);
};

Probe.observationGreedDraws = function (table, seeds, swords) {
    var before = this.observationGreed();
    var raw = this.observationDraws(table, seeds, true);
    var full = this.observationDraws(table, seeds, false);
    var cleared = [], clearedSword = [], observedSword = 0;
    raw.forEach(function (row, index) {
        var sword = row.some(function (stack) { return swords.indexOf(stack.item) >= 0; });
        if (sword) observedSword++;
        if (row.length && !full[index].length) {
            cleared.push(seeds[index]);
            if (sword) clearedSword.push(seeds[index]);
        }
    });
    return {before: before, after: this.observationGreed(), draws: raw.length, observedSword: observedSword,
        cleared: cleared, clearedSword: clearedSword};
};
