Probe.scenarioInput = function(state, id) {
    var descriptor = state.descriptor(id), selection = state.selection(id);
    if (descriptor === null || descriptor.options() === null || selection === null) return null;
    // @java method LootInvocationCatalog.Descriptor#options() -> SimulationOptions
    // @java method SimulationOptions#resolve(List,List,ScenarioParams,Environment) -> Optional
    return descriptor.options().resolve(selection.conditions(), selection.disabledMods(), selection.params(),
            selection.environment()).orElseThrow();
};

Probe.simulationState = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), input = this.scenarioInput(state, id);
    if (input === null) return null;
    var reference = state.descriptor(id).ref(), key = input.key(), result = state.result(id, key);
    var calculation = state.calculation(id, key);
    var Failed = this.type('com.meteorite.unsuspiciousblock.client.state.ScenarioSession$Failed');
    var itemProbs = {};
    if (result !== null) {
        result.items().forEach(function(item) {
            var p = item.probability();
            itemProbs[String(item.id())] = {lower: Number(p.lowerBound()), upper: Number(p.upperBound()), kind: String(p).split('[')[0]};
        });
    }
    return {generation: Number(reference.generation()), input: String(key), luck: Number(input.params().luck()),
            status: String(calculation.status().key()), failure: calculation instanceof Failed ? String(calculation.reason()) : null,
            evaluation: result === null ? null : String(result.evaluationStatus()),
            name: result === null ? null : String(result.displayName().getString()),
            items: itemProbs, revision: Number(state.projectionRevision())};
};
