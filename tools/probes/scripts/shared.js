var Probe = {
    actions: {},
    action: function(id, execute) {
        if (Object.prototype.hasOwnProperty.call(this.actions, id)) return this.actions[id];
        // 同一端串行派发；下一个动作开始后，旧动作不会再被查询。
        this.actions = {};
        this.actions[id] = {state: 'running'};
        try {
            var value = execute(id);
            this.actions[id] = {state: 'done', value: value === undefined ? null : value};
        } catch (error) {
            this.actions[id] = {state: 'error', message: String(error)};
        }
        return this.actions[id];
    },
    type: function(name) { return Java.loadClass(name); }
};
'installed';

Probe.journalSample = function(table) {
    return {tick: this.ready().tick, journal: this.journal(table)};
};

Probe.playerPose = function(player) {
    return {dimension: String(player.level().dimension().location()),
        position: [Number(player.getX()), Number(player.getY()), Number(player.getZ())],
        rotation: [Number(player.getYRot()), Number(player.getXRot())],
        health: Number(player.getHealth())};
};
