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
