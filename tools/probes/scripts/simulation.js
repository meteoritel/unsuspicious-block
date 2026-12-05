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

Probe.requestUnissuedTool = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), input = this.scenarioInput(state, id), unissued = this.id('minecraft:stick');
    var options = state.descriptor(id).options();
    if (options.tools().stream().anyMatch(function (tool) { return unissued.equals(tool.id()); }))
        throw new Error('拒绝用例需要目录未签发的工具');

    var Params = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams');
    var current = input.params();
    state.select(id, input.enabledConditions(), new Params(0.38, current.toolId(), current.toolEnchantments()));

    var Request = this.type('com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioSimulationPayload');
    var Selection = this.type('com.meteorite.unsuspiciousblock.core.network.payload.ScenarioSelection');
    var Consumer = this.type('java.util.function.Consumer');
    // @java field ScenarioSession#send() -> Consumer
    var sendField = state.getClass().getDeclaredField('send');
    sendField.setAccessible(true);
    var send = sendField.get(state);
    // 保留真实签发引用与待回执票据，只替换送上网络的工具值。
    sendField.set(state, new Consumer(function (payload) {
        if (payload instanceof Request) {
            var selected = payload.selection();
            payload = new Request(payload.requestId(), new Selection(selected.ref(), selected.enabledConditions(),
                    selected.disabledMods(), selected.luck(), unissued, selected.toolEnchantments(), selected.environment()));
        }
        send.accept(payload);
    }));
    try {
        state.request(id, true);
    } finally {
        sendField.set(state, send);
    }
    return this.simulationState(table);
};
