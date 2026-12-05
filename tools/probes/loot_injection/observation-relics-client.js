Probe.observationScenario = function (id) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    var ref = session.visibleInvocation();
    var table = this.id(id);
    if (ref === null || !ref.address().tableId().equals(table)) return null;
    var snapshot = session.snapshot(table);
    if (snapshot === null) return null;
    var notes = [], noteKeys = [], conditions = [];
    var translatable = this.type('net.minecraft.network.chat.contents.TranslatableContents');
    snapshot.notes().forEach(function (component) {
        var content = component.getContents();
        notes.push(String(component.getString()));
        noteKeys.push(content instanceof translatable ? String(content.getKey()) : String(component.getString()));
    });
    snapshot.choice().conditions().forEach(function (condition) { conditions.push(String(condition)); });
    return {notes: notes, noteKeys: noteKeys, conditions: conditions, pending: snapshot.assistPending(),
        environment: String(snapshot.choice().environment()), status: String(snapshot.status()),
        input: String(snapshot.inputKey())};
};

Probe.observationResetControls = function (id) {
    var session = this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').scenario();
    session.resetControls(this.id(id));
};
