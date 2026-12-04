Probe.observationPage = function () {
    var journal = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection');
    var session = journal.scenario();
    var ref = session.visibleInvocation();
    if (ref === null) return null;
    var id = ref.address().tableId();
    var snapshot = session.snapshot(id);
    if (snapshot === null || snapshot.measurement() === null) return null;
    var measurement = snapshot.measurement();
    var items = {};
    var children = {};
    var variants = [];
    function bounds(evidence) {
        return {range: [Number(evidence.lowerBound()), Number(evidence.upperBound())],
            kind: String(evidence).split('[')[0]};
    }
    function pathOf(address) {
        var path = [];
        address.path().forEach(function (site) {
            path.push({source: String(site.source()), target: String(site.target()), position: String(site.position()),
                kind: String(site.kind())});
        });
        return path;
    }
    measurement.identities().forEach(function (id, evidence) { items[String(id)] = bounds(evidence); });
    measurement.items().forEach(function (item) {
        variants.push({item: String(item.id()), name: String(item.displayName().getString()),
            signature: String(item.signature().toStoredKey()), components: item.signature().data(),
            probability: bounds(item.probability())});
    });
    measurement.childProbabilities().forEach(function (item) {
        var calls = [];
        item.calls().forEach(function (address, evidence) {
            calls.push({path: pathOf(address), probability: bounds(evidence)});
        });
        children[String(item.tableId())] = {probability: bounds(item.probability()), calls: calls};
    });
    var causes = {};
    measurement.causes().forEach(function (key, values) {
        var entries = [];
        values.forEach(function (value) {
            entries.push({reason: String(value.reason()), stage: String(value.stage()), operation: String(value.operation())});
        });
        causes[String(key)] = entries;
    });
    return {id: String(id), mode: String(ref.address().mode()), path: pathOf(ref.address()), generation: Number(ref.generation()),
        input: String(snapshot.inputKey()), status: String(measurement.evaluationStatus()), items: items, children: children,
        variants: variants, causes: causes, luck: Number(snapshot.choice().params().luck()), screen: this.screenName()};
};

Probe.observationChestTarget = function (x, y, z) {
    var hit = this.client().hitResult;
    var type = this.type('net.minecraft.world.phys.BlockHitResult');
    var pos = this.type('net.minecraft.core.BlockPos');
    return this.client().screen === null && hit instanceof type && hit.getBlockPos().equals(new pos(x, y, z));
};
