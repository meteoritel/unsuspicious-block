Probe.scenarioInput = function(state, id) {
    var dto = state.table(id), selection = state.selection(id);
    if (dto === null || dto.options() === null || selection === null) return null;
    // @java method SimulationOptions#controls() -> ScenarioControls
    // @java method SimulationOptions#resolve(List,List,ScenarioParams,Environment) -> Optional
    return dto.options().resolve(selection.conditions(), selection.disabledMods(), selection.params(),
            selection.environment()).orElseThrow();
};

Probe.simulationState = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), input = this.scenarioInput(state, id);
    if (input === null) return null;
    var dto = state.table(id), key = input.key(), result = state.result(id, key);
    var calculation = state.calculation(id, key);
    var Failed = this.type('com.meteorite.unsuspiciousblock.client.state.ScenarioSession$Failed');
    return {generation: Number(dto.options().generation()), hash: String(dto.hash()), input: String(key),
            luck: Number(input.params().luck()),
            status: String(calculation.status().key()), failure: calculation instanceof Failed ? String(calculation.reason()) : null,
            evaluation: result === null ? null : String(result.evaluationStatus()), name: result === null ? null : String(result.displayName().getString()), revision: Number(state.projectionRevision())};
};
Probe.requestUnissuedTool = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), dto = state.table(id), options = dto.options();
    var tools = new (this.type('java.util.ArrayList'))(options.tools());
    var component = this.type('net.minecraft.network.chat.Component');
    tools.add(new (this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.ToolOption'))(
            this.id('minecraft:stick'), component.literal('Probe unissued tool'), component.empty()));
    // @java new SimulationOptions(long,ScenarioControls,List,Map,boolean,boolean,ScenarioWorldConstraints)
    var altered = new (this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions'))(
            options.generation(), options.controls(), tools, options.enchantments(),
            options.budgetExhausted(), options.toolSelectionAllowed(), options.worldConstraints());
    var Catalog = this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto');
    var input = new Catalog(dto.id(), dto.hash(), dto.displayName(), dto.type(), dto.evaluationStatus(), dto.childTables(),
            dto.items(), dto.childProbabilities(), altered, dto.branches(), dto.projectionCoverage(), dto.possibleUnlisted(),
            dto.sourceGroups(), dto.modifierNotices());
    // 在公开目录接收 Interface 构造不可信客户端输入；服务端目录保持真实签发集合。
    state.catalog(this.type('java.util.List').of(input));
    var Params = this.type('com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams');
    state.select(id, this.type('java.util.List').of(), new Params(0.37, this.id('minecraft:stick'), this.type('java.util.Map').of()));
    state.request(id, true);
    return this.simulationState(table);
};
Probe.simulationReplies = function(table, oldGeneration) {
    var live = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var id = this.id(table), dto = live.table(id), key = this.scenarioInput(live, id).key();
    var result = live.result(id, key);
    var Catalog = this.type('com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto');
    var Component = this.type('net.minecraft.network.chat.Component');
    var Payload = this.type('com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioResultPayload');
    var Request = this.type('com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioSimulationPayload');
    var Session = this.type('com.meteorite.unsuspiciousblock.client.state.ScenarioSession');
    var List = this.type('java.util.List'), Map = this.type('java.util.Map');
    var request = null;
    // 捕获公开发送接口上的真实票据，使回执顺序独立于网络响应时机。
    // @java new ScenarioSession(Consumer,LongSupplier,Runnable)
    var state = new Session(function(payload) {
        if (payload instanceof Request) request = payload;
    }, function() { return 0; }, function() {});
    state.catalog(List.of(dto));
    var unsolicited = new Session(function() {}, function() { return 0; }, function() {});
    unsolicited.catalog(List.of(dto));
    if (String(this.scenarioInput(state, id).key()) !== String(key) ||
            String(this.scenarioInput(unsolicited, id).key()) !== String(key) || state.result(id, key) !== null)
        throw new Error('回执对照需要与场景页一致且尚未计算的非基准输入');
    // @java method ScenarioSession#request(ResourceLocation,boolean) -> void
    state.request(id, true);
    if (request === null || String(state.calculation(id, key).status().key()) !== 'pending')
        throw new Error('未通过发送接口建立在途模拟票据');
    var ticket = request.requestId(), selection = request.selection();
    var base = Map.of(id, dto.toTableDefinition());
    function observe(session) {
        var stored = session.result(id, key);
        return {status: String(session.calculation(id, key).status().key()),
            result: stored === null ? null : String(stored.displayName().getString()),
            view: String(session.overlay(base).get(id).displayName().getString())};
    }
    function deliver(session, generation, name) {
        var row = new Catalog(result.id(), result.hash(), Component.literal(name), result.type(), result.evaluationStatus(),
                result.childTables(), result.items(), result.childProbabilities(), result.options(), result.branches(),
                result.projectionCoverage(), result.possibleUnlisted(), result.sourceGroups(), result.modifierNotices());
        // @java new SyncScenarioResultPayload(long,boolean,long,String,String,CatalogTableDto)
        // @java method ScenarioSession#receive(SyncScenarioResultPayload) -> void
        session.receive(new Payload(ticket, true, generation, selection.tableHash(), key, row));
        return observe(session);
    }
    var baseline = observe(unsolicited), pending = observe(state);
    var stale = deliver(state, oldGeneration, 'Old generation reply');
    var noTicket = deliver(unsolicited, selection.generation(), 'Unsolicited reply');
    var accepted = deliver(state, selection.generation(), 'Current reply');
    return {baseline: baseline, pending: pending, stale: stale, unsolicited: noTicket, accepted: accepted};
};
