Probe.fixtureCatalog = function(tables, structure) {
    var members = {}, roots = {};
    var rows = tables.iterator();
    while (rows.hasNext()) {
        var table = rows.next(), id = table.id();
        if (String(id.getNamespace()) !== 'usb_probe') continue;
        var children = [], iterator = table.childTables().iterator();
        while (iterator.hasNext()) children.push(String(iterator.next()));
        members[String(id)] = children.sort();
    }
    var entries = structure.rootCategories().entrySet().iterator();
    while (entries.hasNext()) {
        var root = entries.next();
        if (String(root.getKey().getNamespace()) === 'usb_probe')
            roots[String(root.getKey())] = String(root.getValue());
    }
    return {members: members, roots: roots};
};

Probe.catalogSnapshot = function(table) {
    var catalog = this.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var display = catalog.displayTables(), row = display.get(this.id(table));
    var roots = this.type('java.util.LinkedHashMap');
    var categories = new roots(), rootIds = catalog.rootTableIds().iterator();
    while (rootIds.hasNext()) {
        var root = rootIds.next();
        categories.put(root, catalog.catalogCategory(root));
    }
    return {generation: Number(catalog.currentGenerationId()), measured: row === null ? null : String(row.evaluationStatus()),
            fixtures: this.fixtureCatalog(display.values(), {rootCategories: function() { return categories; }}),
            busy: this.catalogProgress(table).busy};
};

Probe.rebuildColdCatalog = function() {
    var catalog = this.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var previous = Number(catalog.currentGenerationId());
    this.command('usb journal catalog rebuild');
    if (Number(catalog.currentGenerationId()) === previous) throw new Error('目录重建失败');
    return Number(catalog.currentGenerationId());
};

Probe.catalogProgress = function(table) {
    var worker = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker').get();
    var catalog = this.type('com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog');
    var display = catalog.displayTable(this.id(table));
    return {generation: Number(catalog.currentGenerationId()), busy: worker.isBusy(),
            measured: display !== null && String(display.evaluationStatus()) === 'COMPLETE'};
};

Probe.catalogView = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState');
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), tables = state.getCatalog(), dto = session.table(id), entry = tables.get(id);
    var references = session.entries(id), descriptor = session.descriptor(id);
    if (dto === null || references === null || entry === null) return null;
    var snapshot = session.snapshot(id), measurement = snapshot === null ? null : snapshot.measurement();
    var items = [], iterator = (measurement === null ? dto.items() : measurement.items()).iterator();
    var Unknown = this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Unknown');
    var Exact = this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Exact');
    var Baseline = this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability$Baseline');
    while (iterator.hasNext()) {
        var item = iterator.next(), probability = item.probability();
        var kind = probability instanceof Unknown ? String(probability.reason())
                : probability instanceof Exact ? 'EXACT' : probability instanceof Baseline ? 'BASELINE' : String(probability);
        var view = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability');
        items.push({id: String(item.id()), state: kind, card: String(view.card(probability).getString())});
    }
    var branches = [], children = [];
    if (descriptor !== null) descriptor.branches().forEach(function (branch) {
        var conditions = [];
        branch.conditions().forEach(function (condition) { conditions.push(String(condition.description().getString())); });
        var requirements = [];
        branch.requirements().forEach(function (requirement) {
            var value = {type: String(requirement.conditionType()), label: String(requirement.description().getString())};
            var chance = requirement.metadata().get('declared_chance_min');
            if (chance !== null) value.chance = Number(chance);
            requirements.push(value);
        });
        branches.push({kind: String(branch.kind()), target: String(branch.target()),
                       source: String(branch.injectionSource()), conditions: conditions, requirements: requirements});
    });
    var childEntries = measurement === null ? entry.childTableProbabilities() : measurement.childProbabilities();
    childEntries.forEach(function (child) {
        var conditions = [];
        child.conditions().forEach(function (condition) { conditions.push(String(condition.description().getString())); });
        children.push({target: String(child.tableId()), conditions: conditions,
                       lower: Number(child.probability().lowerBound()), upper: Number(child.probability().upperBound())});
    });
    var notices = [];
    var noticesOwner = measurement === null ? dto : measurement;
    noticesOwner.modifierNotices().notices().forEach(function (notice) {
        notices.push({id: String(notice.id()), impact: String(notice.impact()), source: String(notice.source().getString())});
    });
    var preferred = references.defaultRef();
    return {notices: notices, ready: state.isReadingReady(), generation: Number(references.previewRef().generation()),
            entryIndex: references.entryRefs().indexOf(preferred) + 1, described: descriptor !== null,
            preferred: descriptor !== null && descriptor.ref().equals(preferred),
            measured: String(measurement === null ? dto.evaluationStatus() : measurement.evaluationStatus()),
            shared: String(dto.evaluationStatus()), items: items,
            branches: branches, children: children,
            fixtures: this.fixtureCatalog(tables.values(), state.getCatalogStructure()), logs: this.journalMirror().totals().count()};
};

Probe.legacyMapProgress = function() {
    var Progress = this.type('com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState$TableProgress');
    var Signature = this.type('com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature');
    var Kind = this.type('com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature$SignatureType');
    var Tag = this.type('net.minecraft.nbt.CompoundTag');
    var Patch = this.type('net.minecraft.core.component.DataComponentPatch');
    var Components = this.type('net.minecraft.core.component.DataComponents');
    var Component = this.type('net.minecraft.network.chat.Component');
    var MapId = this.type('net.minecraft.world.level.saveddata.maps.MapId');
    var JsonOps = this.type('com.mojang.serialization.JsonOps');
    var table = new Tag(), items = new Tag();
    var map = this.id('minecraft:filled_map');
    function signature(name, id) {
        var patch = Patch.builder().set(Components.CUSTOM_NAME, Component.literal(name))
                .set(Components.MAP_ID, new MapId(id)).build();
        var encoded = Patch.CODEC.encodeStart(JsonOps.INSTANCE, patch).getOrThrow();
        return new Signature(map, Kind.COMPONENT_EXACT, String(encoded));
    }
    [['Keep', 1, 2], ['Keep', 2, 3], ['Tower', 3, 7]].forEach(function(row) {
        var entry = new Tag();
        entry.putBoolean('unlocked', true);
        entry.putInt('count', row[2]);
        items.put(signature(row[0], row[1]).toStoredKey(), entry);
    });
    table.put('items', items);
    var loaded = Progress.fromTag(table), keys = loaded.getItemSignatures();
    var counts = [];
    for (var i = 0; i < keys.size(); i++) counts.push(Number(loaded.getItemCount(keys.get(i))));
    return counts.sort(function(left, right) { return left - right; });
};

Probe.viewProbeInvocation = function(table) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    session.viewInvocation(this.id(table), null);
};
