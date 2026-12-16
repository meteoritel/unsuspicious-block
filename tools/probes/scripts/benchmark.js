Probe.clockSample = function(work) {
    var system = this.type('java.lang.System'), started = system.nanoTime();
    var result = work();
    return {ns: Number(system.nanoTime() - started), result: result};
};

Probe.benchmarkEnvironment = function() {
    var system = this.type('java.lang.System');
    var mx = this.type('java.lang.management.ManagementFactory');
    var args = mx.getRuntimeMXBean().getInputArguments().iterator(), flags = [];
    while (args.hasNext()) {
        var flag = String(args.next());
        if (!/^-D(autojs\.port|legacyClassPath\.file|log4j2\.configurationFile)=/.test(flag)) flags.push(flag);
    }
    return {java: String(system.getProperty('java.runtime.version')), vm: String(system.getProperty('java.vm.name')),
            args: flags, processors: this.type('java.lang.Runtime').getRuntime().availableProcessors(),
            tickRate: this.server().tickRateManager().tickrate()};
};

Probe.codecSample = function() {
    return JSON.parse(String(this.benchmarkBridge().codecSample(this.server())));
};

Probe.simulationWorkload = function(tableIds) {
    return JSON.parse(String(this.benchmarkBridge().simulationWorkload(JSON.stringify(tableIds))));
};

Probe.ledgerSample = function(entries) {
    return JSON.parse(String(this.benchmarkBridge().ledgerSample(this.server(), entries)));
};
