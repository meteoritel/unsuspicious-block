"""普通函数表达核心链路，准备场景与断言保持同一层控制流。"""
from pathlib import Path
import json
import math
import shutil
import time

from .autojs import ProbeError
from .runtime import digest, write_json
from .scenes import ARENA_POSITION, move_player, stage_arena
from .screenshots import capture_f2, capture_frame
from .verdicts import Verdict, wait_for


def catalog_generation(control):
    """读取服务端目录代次，供 reload 重建 AutoJS 作用域期间轮询。"""
    # @java static LootCatalogProbe#generation() -> String
    return int(control.evaluate(
        'String(Java.loadClass("com.meteorite.tools.probe.server.LootCatalogProbe").generation())'
    ))


class Case:
    def __init__(self, runtime, record, required=()):
        self.runtime, self.record = runtime, record
        self.verdict = Verdict(required)
        self.cleanups = []
        self.client_baseline = None
        self.tables = set()
        self.scene_owned = False
        self.original_op = None
        self.player_baseline = None

    @property
    def server(self):
        return self.runtime.controls['server']

    @property
    def client(self):
        if 'client' not in self.runtime.controls:
            entry = self._record_action('client', 'start client')
            self.runtime.start('client')
            with self.runtime.metrics.measure('client.playerReady'):
                server = wait_for(lambda: self.server.evaluate('Probe.ready()'), lambda value: value['player'])
                client = wait_for(lambda: self.runtime.controls['client'].evaluate('Probe.ready()'),
                                  lambda value: value['player'])
            self.equal('两端玩家身份', client['uuid'], server['uuid'])
            entry['result'] = client
            self.runtime.manifest.setdefault('clientEnvironments', []).append(self.runtime.controls['client'].evaluate('Probe.environment()'))
            write_json(self.runtime.directory / 'manifest.json', self.runtime.manifest)
        control = self.runtime.controls['client']
        if self.client_baseline is None:
            self.client_baseline = control.evaluate('Probe.presentation()')
            self.record['presentationBefore'] = self.client_baseline
            self.defer('client', f'Probe.restorePresentation({json.dumps(self.client_baseline)})')
        return control

    def defer(self, side, expression):
        self.cleanups.append((side, expression))

    def own_scene(self):
        if not self.scene_owned:
            self.player_baseline = self.server.evaluate('Probe.capturePlayerState()')
            self.record['playerBefore'] = self.player_baseline
            self.defer('server', f'Probe.restorePlayerState({json.dumps(self.player_baseline)})')
            was_op = self.server.evaluate('Probe.server().getPlayerList().isOp(Probe.player().getGameProfile())')
            self.original_op = was_op
            self.record['opBefore'] = was_op
            self.defer('server', 'Probe.command("' + ('op' if was_op else 'deop') + ' UsbProbe")')
            self.scene_owned = True

    def own_table(self, table):
        if table not in self.tables:
            self.own_scene()
            expression = f'Probe.command({json.dumps("execute as UsbProbe run usb journal reset " + table)})'
            self.defer('server', expression)
            self.action('server', expression)
            self.expect('清空本场景表并自然同步', lambda: self.client.evaluate(f'Probe.journal({json.dumps(table)})'),
                        lambda value: not value['unlocked'] and value['history'] is None,
                        expected='未解锁且无历史')
            self.tables.add(table)
            self.record['ownedTables'] = sorted(self.tables)

    def cleanup(self):
        errors = self.record.setdefault('cleanupErrors', [])
        # 清理只使用已启动且当前有效的连接；重启不会留下旧 control。
        if 'client' in self.runtime.controls:
            try:
                self.runtime.controls['client'].evaluate('(Probe.releaseInput(), Probe.closeScreen())')
            except Exception as error:
                errors.append(f'释放输入: {error}')
        for side, expression in reversed(self.cleanups):
            try:
                self.runtime.controls[side].evaluate(expression)
            except Exception as error:
                errors.append(f'{side} {expression}: {error}')
        if self.client_baseline is not None and 'client' in self.runtime.controls:
            try:
                self.record['presentationAfter'] = wait_for(
                    lambda: self.runtime.controls['client'].evaluate('Probe.presentation()'),
                    lambda value: value == self.client_baseline, timeout=10)
            except Exception as error:
                errors.append(f'恢复窗口: {error}')
        if self.player_baseline is not None:
            try:
                actual = self.server.evaluate('Probe.capturePlayerState()')
                self.record['playerAfter'] = actual
                if not self._player_states_match(actual, self.player_baseline):
                    errors.append(f'恢复玩家状态: expected={self.player_baseline}, actual={actual}')
            except Exception as error:
                errors.append(f'恢复玩家状态: {error}')
        if self.original_op is not None:
            try:
                actual = self.server.evaluate('Probe.server().getPlayerList().isOp(Probe.player().getGameProfile())')
                self.record['opAfter'] = actual
                if actual != self.original_op:
                    errors.append(f'恢复权限: expected={self.original_op}, actual={actual}')
            except Exception as error:
                errors.append(f'恢复权限: {error}')
        return errors

    def equal(self, label, actual, expected):
        self.record['phase'] = 'assert'
        self.record['assertions'].append(dict(label=label, expected=expected, actual=actual, passed=actual == expected))
        if actual != expected:
            raise AssertionError(f'{label}: expected={expected!r}, actual={actual!r}')

    def check(self, check_id, actual, expected, *, actions=(), observation=None):
        self.record['phase'] = 'assert'
        self.verdict.check(check_id, actual, expected, actions=actions, observation=observation)

    def await_check(self, check_id, observe, expected, *, timeout=45, actions=()):
        self.record['phase'] = 'assert'
        self.verdict.wait(check_id, observe, expected, timeout, actions=actions)

    def expect(self, label, query, accept, *, expected, timeout=45):
        self.record['phase'] = 'assert'
        deadline = time.monotonic() + timeout
        actual = None
        while True:
            actual = query()
            passed = bool(accept(actual))
            if passed or time.monotonic() >= deadline:
                self.record['assertions'].append(dict(label=label, expected=expected, actual=actual, passed=passed))
                if not passed:
                    raise AssertionError(f'{label}: expected={expected!r}, actual={actual!r}')
                return actual
            time.sleep(.15)

    def action(self, side, expression):
        self.record['phase'] = side + '-action'
        control = self.client if side == 'client' else self.server
        entry = self._record_action(side, expression, channel='autojs.action')
        key = entry['id']
        try:
            value = control.action(key, expression)
        except Exception as error:
            entry.update(status='error', failureClass='tool', error=str(error), completedAt=time.time())
            raise
        entry.update(result=value, status='completed', completedAt=time.time())
        return value

    def commands(self, *commands):
        self.record['phase'] = 'server-command'
        entry = self._record_action('server', list(commands), channel='console')
        try:
            self.runtime.console.command(*commands)
        except Exception as error:
            entry.update(status='error', failureClass='tool', error=str(error), completedAt=time.time())
            raise
        entry.update(status='submitted', completedAt=time.time())
        return entry['id']

    @property
    def last_action(self):
        return self.record['actions'][-1]['id']

    def _record_action(self, side, expression, *, channel='autojs'):
        actions = self.record.setdefault('actions', [])
        entry = dict(id=f'{self.record["name"]}/{len(actions)}', side=side, expression=expression,
                     channel=channel, status='pending', submittedAt=time.time())
        actions.append(entry)
        return entry

    def restart_server(self, *, fresh_client=False):
        self.record['phase'] = 'server-restart'
        entry = self._record_action('server', 'restart server')
        if 'client' in self.runtime.processes:
            self.runtime.stop('client')
        before = self.runtime.processes['server'].pid
        self.runtime.stop('server')
        if fresh_client:
            self.runtime.fresh_client()
        self.runtime.start('server')
        entry['result'] = dict(before=before, after=self.runtime.processes['server'].pid, freshClient=fresh_client)
        return entry['id']

    @staticmethod
    def _player_states_match(actual, expected):
        return (actual['dimension'] == expected['dimension']
                and actual['gameMode'] == expected['gameMode']
                and actual['health'] == expected['health']
                and all(abs(current - original) < 0.01
                        for current, original in zip(actual['position'], expected['position']))
                and all(abs(math.remainder(current - original, 360)) < 0.1
                        for current, original in zip(actual['rotation'], expected['rotation'])))

    def stable_layout(self):
        previous = None
        def stable(value):
            nonlocal previous
            same = value == previous
            previous = value
            return same
        return wait_for(lambda: self.client.evaluate('Probe.layout()'), stable)

    def click(self, key):
        self.stable_layout()
        return self.action('client', f'Probe.click({json.dumps(key)})')

    def resize(self, width, height):
        self.action('client', f'Probe.resize({width},{height})')
        return wait_for(lambda: self.client.evaluate('Probe.layout()'),
                        lambda layout: layout['window'] == [width, height])

    def hover(self, key):
        self.stable_layout()
        self.action('client', f'Probe.hover({json.dumps(key)})')
        wait_for(lambda: self.client.evaluate(f'Probe.hovered({json.dumps(key)})'), bool)

    def screenshot(self, name):
        self.record['phase'] = 'capture'
        path = self.runtime.directory / f'{self.record["name"]}-{name}.png'
        result = capture_f2(self.runtime.directory / 'client/screenshots', path, timeout=30,
                            press=lambda: self.action('client', 'Probe.pressF2()'))
        result['relative'] = path.name
        self.record['screenshots'].append(result)
        return result

    def diagnostic_screenshot(self):
        if 'client' not in self.runtime.controls:
            return
        path = self.runtime.directory / f'{self.record["name"]}-failure.png'
        phase = self.record.get('phase', 'capture')
        try:
            result = capture_frame(self, path, timeout=10)
            result.update(relative=path.name, diagnostic=True)
            self.record['screenshots'].append(result)
        except (ProbeError, OSError, ValueError) as error:
            self.record['diagnosticCaptureError'] = str(error)
        finally:
            self.record['phase'] = phase


def creative_tab(case):
    case.client
    case.own_scene()
    case.action('server', 'Probe.command("gamemode creative UsbProbe")')
    case.expect('玩家进入创造模式', lambda: case.client.evaluate(
        'Probe.client().gameMode.hasInfiniteItems()'), bool, expected=True)
    case.action('client', 'Probe.closeScreen()')
    opened = case.action('client', 'Probe.openInventory()')
    case.expect('通过背包快捷键打开创造栏', lambda: case.client.evaluate('Probe.screenName()'),
                lambda name: name == 'net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen',
                expected='net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen')
    expression = """(function() {
        var tabs = Probe.type('net.minecraft.core.registries.BuiltInRegistries').CREATIVE_MODE_TAB;
        var id = Probe.id('unsuspiciousblock:main');
        var tab = tabs.get(id);
        if (tab === null) return {registered: false, items: []};
        var items = [], iterator = tab.getDisplayItems().iterator();
        while (iterator.hasNext()) items.push(String(Probe.type('net.minecraft.core.registries.BuiltInRegistries')
            .ITEM.getKey(iterator.next().getItem())));
        return {registered: true, visible: tab.shouldDisplay(), title: String(tab.getDisplayName().getString()),
            icon: String(Probe.type('net.minecraft.core.registries.BuiltInRegistries').ITEM.getKey(tab.getIconItem().getItem())),
            items: items};
    })()"""
    snapshot = case.client.evaluate(expression)
    case.check('creative-tab-items', snapshot, dict(
        registered=True, visible=True, title='Unsuspicious Block', icon='unsuspiciousblock:archaeology_journal',
        items=['unsuspiciousblock:archaeology_journal', 'unsuspiciousblock:unsuspicious_sand',
               'unsuspiciousblock:unsuspicious_gravel', 'unsuspiciousblock:pottery_wheel',
               'unsuspiciousblock:unfired_decorated_pot', 'unsuspiciousblock:unfired_decorated_sherd',
               'unsuspiciousblock:suspicious_reader', 'unsuspiciousblock:archaeological_shovel',
               'unsuspiciousblock:copper_pan', 'unsuspiciousblock:gold_pan', 'unsuspiciousblock:obsidian_pan',
               'unsuspiciousblock:ancient_coin', 'unsuspiciousblock:lost_page', 'unsuspiciousblock:base_page',
               'unsuspiciousblock:spark_dust', 'unsuspiciousblock:rewind_dust', 'unsuspiciousblock:eye_of_cat',
               'unsuspiciousblock:specimen_box', 'unsuspiciousblock:hand_of_cat',
               'unsuspiciousblock:purrmint', 'unsuspiciousblock:purrmint_seeds', 'unsuspiciousblock:purrmint_sprig']),
               actions=(opened,))
    pages = case.action('client', """(function() {
        var screen = Probe.client().screen, Button = Probe.type('net.minecraft.client.gui.components.Button');
        var tabs = Probe.type('net.minecraft.core.registries.BuiltInRegistries').CREATIVE_MODE_TAB;
        var previous = null, next = null, children = screen.children().iterator();
        while (children.hasNext()) {
            var widget = children.next();
            if (!(widget instanceof Button)) continue;
            var label = String(widget.getMessage().getString());
            if (label === '<') previous = widget;
            if (label === '>') next = widget;
        }
        function turn(button) {
            if (button === null) return false;
            var page = screen.getCurrentPage();
            var pos = {x: button.getX() + button.getWidth() / 2, y: button.getY() + button.getHeight() / 2};
            Probe.movePointer(pos.x, pos.y);
            Probe.pointer('press', pos);
            Probe.pointer('release', pos);
            return page !== screen.getCurrentPage();
        }
        while (turn(previous)) {}
        var pages = [], visible;
        do {
            visible = [];
            var iterator = screen.getCurrentPage().getVisibleTabs().iterator();
            while (iterator.hasNext()) visible.push(String(tabs.getKey(iterator.next())));
            pages.push(visible);
        } while (visible.indexOf('unsuspiciousblock:main') < 0 && turn(next));
        return pages;
    })()""")
    case.record['creativeTabPages'] = pages
    case.equal('创造栏当前页可见本模组标签', 'unsuspiciousblock:main' in pages[-1], True)
    case.action('client', 'Probe.dismissNotifications()')
    path = case.runtime.directory / 'creative-tab.png'
    capture = capture_frame(case, path)
    case.equal('创造栏截图 Screen', capture['screen'], 'net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen')
    case.equal('截图世界', capture['dimension'], 'minecraft:overworld')
    capture['relative'] = path.name
    case.record['screenshots'].append(capture)


def runtime_artifact(case):
    runtime = case.runtime
    artifact = case.server.evaluate('Probe.artifact()')
    path = Path(artifact['path']).resolve(strict=True)
    expected = runtime.manifest['dependencies'][0]
    case.equal('发布 JAR 来源', str(path.parent), str(runtime.directory / 'server/mods'))
    case.check('artifact-digest', digest(path), expected['sha256'], observation=artifact)
    case.equal('Minecraft 版本', artifact['minecraft'], runtime.launch['minecraft'])


def core_architecture_inventory(case):
    _ = case.client
    stage_arena(case)
    case.server.install((case.runtime.root / 'tools/probes/scripts/core_architecture.js').read_text(encoding='utf-8'))
    move_player(case, ARENA_POSITION)
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    case.defer('server', '(Probe.player().closeContainer(), true)')
    wait_for(lambda: case.server.evaluate('Number(Probe.player().tickCount)'), lambda ticks: ticks > 60)

    for hand_name, offhand in (('specimen-box-mainhand', 'false'), ('specimen-box-offhand', 'true')):
        case.action('client', 'Probe.closeScreen()')
        case.action('server', f'Probe.archPrepareBox({offhand})')
        hand_expr = ('!Probe.client().player.getOffhandItem().isEmpty()'
                     if offhand == 'true' else '!Probe.client().player.getMainHandItem().isEmpty()')
        wait_for(lambda: case.client.evaluate(hand_expr), bool)
        dispatched = case.action('client', 'Probe.use()')
        use_action = case.last_action
        case.expect('通过真实右键打开指定手标本箱',
                    lambda: case.server.evaluate('Probe.player().containerMenu.getSlot(0).hasItem()'),
                    bool, expected=True)
        result = case.action('server', 'Probe.archConsumeBoxTotem()')
        case.check(hand_name, result, dict(alive=True, consumed=True, moved=True, invalid=True),
                   actions=(use_action, case.last_action))
        wait_for(lambda: case.client.evaluate('Probe.ready().tick'),
                 lambda tick: tick >= dispatched['tick'] + 4)

    smithing_results = {}
    smithing_actions = []
    for mode in ('QUICK_MOVE', 'PICKUP', 'SWAP'):
        case.equal('锻造配方生成预览', case.action('server', 'Probe.archOpenSmithing(false)'), True)
        smithing_results[mode] = case.action('server', f'Probe.archTakeSmithing("{mode}")')
        smithing_actions.append(case.last_action)
    case.check('smithing-delivery-modes', smithing_results,
               {mode: dict(enchanted=True, emptyInputs=True, pending=False) for mode in ('QUICK_MOVE', 'PICKUP', 'SWAP')},
               actions=smithing_actions)
    case.equal('满背包仍可预览配方', case.action('server', 'Probe.archOpenSmithing(true)'), True)
    case.check('full-inventory-smithing', case.action('server', 'Probe.archTakeSmithing("QUICK_MOVE")'),
               dict(enchanted=False, emptyInputs=False, pending=True), actions=(case.last_action,))
    case.action('server', '(Probe.player().closeContainer(), true)')

    bone_results = {}
    bone_actions = []
    for enchanted in ('false', 'true'):
        bone_results[enchanted] = case.action('server', f'Probe.archBreakBone({enchanted})')
        bone_actions.append(case.last_action)
    case.check('natural-bone-mining', bone_results, {
        'false': dict(broken=True, cleared=True, emptyTool=False, bonus=False),
        'true': dict(broken=True, cleared=True, emptyTool=True, bonus=True),
    }, actions=bone_actions)

    sherd = 'unsuspiciousblock:unfired_decorated_sherd'
    preview = case.action('server', 'Probe.archPottery()')
    preview_action = case.last_action
    settled = case.expect('实际产物和预览一致，材料扣除且返还空瓶',
                          lambda: case.server.evaluate('Probe.archPotteryResult()'),
                          lambda result: result == dict(output=sherd, water='minecraft:glass_bottle', clayEmpty=True),
                          expected={'output': sherd, 'water': 'minecraft:glass_bottle', 'clayEmpty': True})
    case.check('pottery-wheel-settlement', {'preview': preview, **settled},
               dict(preview=sherd, output=sherd, water='minecraft:glass_bottle', clayEmpty=True),
               actions=(preview_action,))

    prepared = case.action('server', 'Probe.archPrepareMerchant()')
    merchant_action = case.last_action
    expired = case.expect('无人加载旧商人时到期释放占位',
                          lambda: case.server.evaluate('Probe.archMerchantOccupied()'), lambda value: not value, expected=False)
    case.check('merchant-unload-expiry', dict(prepared=prepared, occupiedAfterExpiry=expired),
               dict(prepared=dict(spawned=True, unloaded=True, occupied=True), occupiedAfterExpiry=False),
               actions=(merchant_action,))

    registered = case.action('server', 'Probe.archLedgerDeadline()')
    ledger_action = case.last_action
    ledger_expired = case.expect('到期点释放配额并留下标记',
                                 lambda: case.server.evaluate('Probe.archLedgerExpired()'), bool, expected=True)
    case.check('shimmer-ledger-expiry', dict(registered=registered, expired=ledger_expired),
               dict(registered=True, expired=True), actions=(ledger_action,))


def write_graph_fixtures(pack):
    def graph(path, entries):
        write_json(pack / ('loot_table/architecture_graph/' + path + '.json'),
                   {'type': 'minecraft:generic', 'pools': [{'rolls': 1, 'entries': entries}]})

    def reference(path, **fields):
        return {'type': 'minecraft:loot_table', 'value': 'usb_probe:architecture_graph/' + path, **fields}

    graph('leaf', [{'type': 'minecraft:item', 'name': 'minecraft:stone'}])
    for layer in range(1, 13):
        below = [reference(f'{layer-1}_{side}') for side in ('a', 'b')] if layer > 1 else [reference('leaf')]
        for side in ('a', 'b'):
            graph(f'{layer}_{side}', below)
    graph('different', [
        reference('leaf', conditions=[{'condition': 'minecraft:random_chance', 'chance': 0.5}]),
        reference('leaf', functions=[{'function': 'minecraft:set_count', 'count': 2}]),
    ])
    graph('different_root', [reference('different')])
    for entry in ('leaf', '4_a', '9_a', '12_a', 'different_root'):
        write_json(pack / f'unsuspiciousblock/loot_invocation_entries/arch_graph_{entry}.json',
                   {'schema_version': 1, 'table': f'usb_probe:architecture_graph/{entry}', 'host': 'minecraft:chest'})


def _write_architecture_fixtures(case):
    pack = case.runtime.directory / 'server/world/datapacks/usb_probe/data/usb_probe'
    def loot(path, entries, kind='minecraft:generic'):
        write_json(pack / ('loot_table/' + path + '.json'),
                   {'type': kind, 'pools': [{'rolls': 1, 'entries': entries}]})

    def item(name, **fields):
        return {'type': 'minecraft:item', 'name': f'minecraft:{name}', **fields}

    def reference(value):
        return {'type': 'minecraft:loot_table', 'value': value}

    def composite(kind, *entries):
        return {'type': f'minecraft:{kind}', 'children': entries}

    miss = [{'condition': 'minecraft:random_chance', 'chance': 0}]
    leaf = 'usb_probe:archaeology/architecture_leaf'
    loot('archaeology/architecture_leaf', [item('diamond')], 'minecraft:archaeology')
    ordered = [
        composite('alternatives', item('iron_ingot', conditions=miss), item('apple')),
        composite('sequence', item('book'), item('emerald', conditions=miss), item('gold_ingot')),
        composite('group', item('feather', weight=0), item('coal')),
        reference({'pools': [{'rolls': 1, 'entries': [reference(leaf)]}]}),
    ]
    write_json(pack / 'loot_table/archaeology/architecture_ordered.json',
               {'type': 'minecraft:archaeology', 'pools': [{'rolls': 1, 'entries': [entry]} for entry in ordered]})
    gated = [{'condition': 'minecraft:weather_check', 'raining': True}]
    loot('archaeology/architecture_conditional', [
        composite('alternatives', item('iron_ingot', conditions=gated), item('apple')),
        composite('sequence', item('book'), item('emerald', conditions=gated), item('gold_ingot')),
    ], 'minecraft:archaeology')

    write_graph_fixtures(pack)
    config = case.runtime.directory / 'server/world/serverconfig/unsuspiciousblock-loot-tracking.json'
    config.parent.mkdir(parents=True, exist_ok=True)
    settings = json.loads(config.read_text(encoding='utf-8')) if config.exists() else {'schema_version': 1}
    rules = settings.get('additional_tracking_rules', [])
    extra_roots = [f'usb_probe:architecture_graph/{entry}' for entry in ('leaf', '4_a', '9_a', '12_a', 'different_root')]
    settings['additional_tracking_rules'] = list(dict.fromkeys([*rules, *extra_roots]))
    write_json(config, settings)

def core_architecture_catalog(case):
    from .journal_cases import ensure_discovered_table

    _write_architecture_fixtures(case)
    before = catalog_generation(case.server)
    case.action('server', 'Probe.command("reload")')
    case.expect('数据包实际发布新目录', lambda: catalog_generation(case.server), lambda value: value > before,
                expected={'generationGreaterThan': before}, timeout=90)
    case.runtime.install('server')
    case.server.install((case.runtime.root / 'tools/probes/scripts/core_architecture.js').read_text(encoding='utf-8'))
    ensure_discovered_table(case, 'usb_probe:archaeology/architecture_ordered')
    case.expect('基准测量已缓存', lambda: case.server.evaluate('Probe.archCatalogState()'),
                lambda state: state['cached'] and not state['busy'],
                expected={'cached': True, 'busy': False})
    result = case.action('server', 'Probe.archCatalogTable("usb_probe:archaeology/architecture_ordered")')
    case.check('ordered-loot', result['drops'],
               ['minecraft:apple', 'minecraft:book', 'minecraft:coal', 'minecraft:diamond'],
               actions=(case.last_action,))
    case.equal('内联表中的具名引用成为目录子表', result['child'], True)
    case.equal('零权重零质量条目被静态剔除', 'minecraft:feather' not in result['staticItems'], True)
    case.equal('常量失败前项折叠后回退分支无需否定条件',
               'minecraft:iron_ingot' not in result['staticItems']
               and 'NOT' not in result['staticItems']['minecraft:apple']['gating'], True)
    case.equal('序列遇到常量失败条件即短路停止并剪除后项',
               'minecraft:emerald' not in result['staticItems']
               and 'minecraft:gold_ingot' not in result['staticItems'], True)
    for dropped in ('minecraft:apple', 'minecraft:book', 'minecraft:coal', 'minecraft:diamond'):
        case.equal(f'真实掉落项 {dropped} 具备有效正概率',
                   result['staticItems'][dropped]['upper'] > 0, True)

    conditional = case.action('server', 'Probe.archCatalogTable("usb_probe:archaeology/architecture_conditional")')
    case.equal('动态条件回退分支继承前项否定条件',
               'NOT' in conditional['staticItems']['minecraft:apple']['gating'], True)
    case.equal('动态条件序列后项继承前项成功条件',
               'LEAF' in conditional['staticItems']['minecraft:gold_ingot']['gating'], True)

    for name in ('leaf', '4_a', '9_a', '12_a'):
        result = case.server.evaluate(f'Probe.archProjectGraph("usb_probe:architecture_graph/{name}")')
        case.equal(f'共享后缀 {name} 的物品集合', result['items'], ['minecraft:stone'])
        case.equal(f'共享后缀 {name} 的获取路径', result['paths'], 1 if name == 'leaf' else 2)
    different = case.server.evaluate('Probe.archProjectGraph("usb_probe:architecture_graph/different_root")')
    case.equal('继承条件或函数不同的路径各自保留', different['paths'], 2)

    _verify_catalog_rebuild_failure(case)
    before = catalog_generation(case.server)
    case.action('server', 'Probe.command("usb journal catalog rebuild")')
    case.expect('强制重建发布新目录', lambda: catalog_generation(case.server), lambda value: value > before,
                expected={'generationGreaterThan': before})

def merchant_trade_pool(case):
    script = case.runtime.root / 'tools/probes/scripts/core_architecture.js'
    case.server.install(script.read_text(encoding='utf-8'))
    offers = set(case.action('server', 'Probe.archTradeOffers()'))
    fixture_items = {'minecraft:end_stone', 'minecraft:amethyst_shard', 'minecraft:air', 'minecraft:barrier'}
    case.check('merchant-valid-offers', sorted(offers.intersection(fixture_items)),
               ['minecraft:amethyst_shard', 'minecraft:end_stone'],
               actions=(case.last_action,), observation=sorted(offers))


def _verify_catalog_rebuild_failure(case):
    query = 'Probe.archCatalogState()'
    healthy = case.expect('基准测量已缓存', lambda: case.server.evaluate(query),
                          lambda state: state['cached'] and not state['busy'],
                          expected={'cached': True, 'busy': False})
    failure = case.runtime.directory / 'server/world/datapacks/usb_probe/data/usb_probe/journal_categories/too_long.json'
    # 分类仍能读入，但目录 wire codec 会拒绝超过 writeUtf 长度的文本。
    write_json(failure, {'fallback': 'x' * 32768})
    # @java static LootCatalogProbe#rebuildFailed() -> boolean
    failed = 'Java.loadClass("com.meteorite.tools.probe.server.LootCatalogProbe").rebuildFailed()'
    try:
        case.action('server', 'Probe.command("reload")')
        case.expect('候选目录构建确实失败', lambda: case.server.evaluate(failed), bool, expected=True)
        case.runtime.install('server')
        case.server.install((case.runtime.root / 'tools/probes/scripts/core_architecture.js').read_text(encoding='utf-8'))
        expected = dict(healthy, canExecute=False, failed=True)
        case.equal('资源已切换，保留快照和概率缓存', case.server.evaluate(query), expected)
        case.action('server', 'Probe.command("usb journal catalog rebuild")')
        case.equal('强制重建失败保留相同快照和缓存', case.server.evaluate(query), expected)
    finally:
        failure.unlink()
    case.action('server', 'Probe.command("reload")')
    case.expect('移除坏资源后恢复目录', lambda: catalog_generation(case.server),
                lambda value: value > healthy['generation'], expected={'generationGreaterThan': healthy['generation']})
    for side in ('server', 'client'):
        case.runtime.install(side)
    case.server.install((case.runtime.root / 'tools/probes/scripts/core_architecture.js').read_text(encoding='utf-8'))


def core_architecture_storage(case):
    script = (case.runtime.root / 'tools/probes/scripts/core_architecture.js').read_text(encoding='utf-8')
    case.server.install(script)
    fixtures = case.runtime.directory / 'architecture_legacy'
    fixtures.mkdir()
    case.action('server', f'Probe.archWriteLegacyState({json.dumps(str(fixtures))})')
    if 'client' in case.runtime.controls:
        case.runtime.stop('client')
    case.runtime.stop('server')
    world_data = case.runtime.directory / 'server/world/data'
    for fixture in fixtures.iterdir():
        shutil.copyfile(fixture, world_data / fixture.name)
    case.runtime.start('server')
    case.server.install(script)
    migrated = case.action('server', 'Probe.archReadLegacyState()')
    case.equal('旧档商人和淘洗点恢复有效截止时间',
               migrated['occupied'] and min(migrated['merchantDeadline'], migrated['shimmerDeadline']) > migrated['time'], True)
    restarted = case.restart_server()
    case.server.install(script)
    restored = case.action('server', 'Probe.archReadLegacyState()')
    deadlines = ('merchantDeadline', 'shimmerDeadline')
    case.check('restored-deadlines', {key: restored[key] for key in deadlines}, {key: migrated[key] for key in deadlines},
               actions=(restarted, case.last_action))
