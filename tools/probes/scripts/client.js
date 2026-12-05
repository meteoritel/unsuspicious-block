Probe.client = function() { return this.type('net.minecraft.client.Minecraft').getInstance(); };
Probe.screenName = function() { return this.client().screen === null ? null : JSON.parse(String(AutoJS.ui())).screen['class']; };
Probe.ready = function() {
    var client = this.client();
    return {player: client.player !== null && client.level !== null,
            uuid: client.player === null ? null : String(client.player.getUUID()),
            screen: this.screenName(), tick: client.player === null ? 0 : client.player.tickCount};
};
'client installed';

Probe.id = function(value) { return this.type('net.minecraft.resources.ResourceLocation').parse(value); };
Probe.clientSceneState = function() {
    var client = this.client();
    if (client.player === null || client.level === null) return null;
    var state = this.playerPose(client.player);
    state.loading = client.getOverlay() !== null;
    return state;
};
Probe.closeScreen = function() {
    this.client().setScreen(null);
    this.client().options.keyUse.setDown(false);
    this.client().player.getInventory().selected = 0;
    return true;
};
Probe.use = function() {
    var client = this.client();
    if (client.screen !== null) throw new Error('普通右键需要关闭 Screen');
    this.type('net.minecraft.client.KeyMapping').click(this.type('com.mojang.blaze3d.platform.InputConstants$Type').MOUSE.getOrCreate(1));
    client.options.keyUse.setDown(false);
    return {tick: client.player.tickCount};
};
Probe.scanInputReady = function() {
    var client = this.client(), hit = client.hitResult;
    var items = this.type('com.meteorite.unsuspiciousblock.core.item.ModItems');
    return client.screen === null && client.getOverlay() === null
            && client.player.getMainHandItem().is(items.SUSPICIOUS_READER)
            && client.player.getOffhandItem().is(items.ARCHAEOLOGICAL_SHOVEL)
            && hit instanceof this.type('net.minecraft.world.phys.BlockHitResult')
            && String(hit.getType()) === 'BLOCK'
            && hit.getBlockPos().equals(new (this.type('net.minecraft.core.BlockPos'))(0, 100, 1))
            && client.level.getBlockState(hit.getBlockPos()).is(this.type('net.minecraft.world.level.block.Blocks').SUSPICIOUS_SAND);
};
Probe.entityInput = function() {
    var client = this.client(), hit = client.hitResult;
    return {ready: client.screen === null && client.getOverlay() === null,
        target: hit instanceof this.type('net.minecraft.world.phys.EntityHitResult') ? String(hit.getEntity().getUUID()) : null,
        item: String(this.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.getKey(client.player.getMainHandItem().getItem()))};
};
Probe.catMirror = function() {
    var state = this.type('com.meteorite.unsuspiciousblock.client.state.HandOfCatClientState');
    return {bond: state.getCachedCatBond(), lives: state.getCachedNineLivesCount(), relationship: state.isRelationshipEstablished()};
};
Probe.holdUse = function() {
    var client = this.client();
    if (client.screen !== null) throw new Error('持续右键需要关闭 Screen');
    this.type('net.minecraft.client.KeyMapping').click(this.type('com.mojang.blaze3d.platform.InputConstants$Type').MOUSE.getOrCreate(1));
    client.options.keyUse.setDown(true);
    return {tick: client.player.tickCount};
};
Probe.openJournal = function() {
    var client = this.client();
    client.setScreen(null);
    client.player.getInventory().selected = 1;
    return this.use();
};
Probe.journal = function(table) {
    var state = this.type('com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState').getState();
    var mirror = this.journalMirror(), id = this.id(table), summary = mirror.summary(id);
    var result = this.progress(state, table);
    if (summary !== null) {
        var tag = summary.toTag();
        result.history = {retentionLimit: summary.retention(),
            firstUnlock: {gameTime: tag.contains('first_game') ? this.longTag(tag.get('first_game')) : null,
                dayTime: tag.contains('first_day') ? this.longTag(tag.get('first_day')) : null,
                source: summary.firstSource() === null ? null : String(summary.firstSource().id())}};
    }
    if (mirror.isDisplaying(id) && String(mirror.status()) === 'READY') result.logs = this.logEntries(mirror.history());
    return result;
};
Probe.journalMirror = function() {
    return this.type('com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection').log();
};
Probe.pressF2 = function() {
    var client = this.client(), window = client.getWindow().getWindow();
    var glfw = this.type('org.lwjgl.glfw.GLFW');
    var screen = this.screenName();
    client.keyboardHandler.keyPress(window, glfw.GLFW_KEY_F2, 0, glfw.GLFW_PRESS, 0);
    client.keyboardHandler.keyPress(window, glfw.GLFW_KEY_F2, 0, glfw.GLFW_RELEASE, 0);
    return {screen: screen, tick: client.player === null ? null : Number(client.player.tickCount)};
};
Probe.capture = function(path) {
    this.captureFuture = this.type('com.meteorite.meteosuikit.api.render.UiFrameCapture').capture(
            this.type('java.nio.file.Path').of(path));
    return true;
};
Probe.dismissNotifications = function() {
    this.client().getToasts().clear();
    return true;
};
Probe.captureResult = function() {
    var future = this.captureFuture;
    if (!future.isDone()) return null;
    var result = future.join();
    return {path: String(result.path()), width: result.width(), height: result.height(), frame: Number(result.frame()),
            screen: String(result.screen()), dimension: String(result.dimension())};
};
Probe.resize = function(width, height) {
    var window = this.client().getWindow();
    this.type('org.lwjgl.glfw.GLFW').glfwSetWindowSize(window.getWindow(), width, height);
    return true;
};
Probe.guiScale = function(scale) {
    this.client().options.guiScale().set(new (this.type('java.lang.Integer'))(scale));
    this.client().resizeDisplay();
    return true;
};
Probe.releaseInput = function() {
    var client = this.client();
    client.options.keyUse.setDown(false);
    client.options.keyAttack.setDown(false);
    if (client.player !== null && client.player.isUsingItem()) client.gameMode.releaseUsingItem(client.player);
    if (this.captureFuture && !this.captureFuture.isDone()) this.captureFuture.cancel(false);
    return true;
};
Probe.environment = function() {
    var system = this.type('java.lang.System'), window = this.client().getWindow();
    return {java: String(system.getProperty('java.version')), os: String(system.getProperty('os.name')),
            renderer: String(this.type('com.mojang.blaze3d.platform.GlUtil').getRenderer()),
            framebuffer: [window.getWidth(), window.getHeight()], guiScale: window.getGuiScale()};
};
Probe.presentation = function() {
    var client = this.client(), window = client.getWindow();
    return {width: window.getScreenWidth(), height: window.getScreenHeight(), scale: client.options.guiScale().get()};
};
Probe.restorePresentation = function(value) {
    this.releaseInput(); this.closeScreen();
    this.guiScale(value.scale); this.resize(value.width, value.height);
    return true;
};
