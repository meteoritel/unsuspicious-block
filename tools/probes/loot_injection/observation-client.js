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
        return [Number(evidence.lowerBound()), Number(evidence.upperBound())];
    }
    measurement.items().forEach(function (item) {
        var key = String(item.id()), range = bounds(item.probability());
        variants.push({item: key, name: String(item.displayName().getString()),
            signature: String(item.signature().toStoredKey()), probability: range});
        var current = items[key];
        if (current === undefined) items[key] = range;
        else items[key] = [Math.max(current[0], range[0]), Math.min(1, current[1] + range[1])];
    });
    measurement.childProbabilities().forEach(function (item) {
        children[String(item.tableId())] = bounds(item.probability());
    });
    var path = [];
    ref.address().path().forEach(function (site) {
        path.push({source: String(site.source()), target: String(site.target()), position: String(site.position()),
            kind: String(site.kind())});
    });
    return {id: String(id), mode: String(ref.address().mode()), path: path, generation: Number(ref.generation()),
        input: String(snapshot.inputKey()), status: String(measurement.evaluationStatus()), items: items, children: children,
        variants: variants, screen: this.layout().screen};
};
