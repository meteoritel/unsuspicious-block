"""在真实客户端采集 Wiki 工作台和扫描场景。"""
import json
import math

from .scenes import OVERWORLD, build_scene, load_area, move_player, require_blocks
from .screenshots import capture_f2, capture_frame
from .verdicts import Check, wait_for
from .definition import ProbeSpec, ScriptModule
from .fixtures import WIKI_SCAN, WIKI_WORKSHOP, fixture_files
from .runtime import LaunchNeeds, WITH_CLIENT


STATIONS = {
    'anvil': (19, 'AnvilScreen'),
    'enchanting': (26, 'EnchantmentScreen'),
    'grindstone': (34, 'GrindstoneScreen'),
}
TOOLTIP_TITLES = {
    'zh_cn': {'anvil': '铁砧预览', 'grindstone': '砂轮预览'},
    'en_us': {'anvil': 'Anvil Preview', 'grindstone': 'Grindstone Preview'},
}
SCAN_TARGETS = {
    (0, 103, 2): ('unsuspiciousblock:ancient_coin', 3),
    (-2, 105, 5): ('minecraft:emerald', 1),
    (2, 105, 1): ('minecraft:archer_pottery_sherd', 1),
    (-2, 101, 1): ('unsuspiciousblock:ancient_coin', 1),
    (2, 101, 1): ('minecraft:diamond', 1),
    (1, 105, 5): ('unsuspiciousblock:ancient_coin', 2),
    (-1, 103, 5): ('minecraft:prize_pottery_sherd', 1),
    (2, 103, 1): ('minecraft:archer_pottery_sherd', 1),
    (0, 101, 1): ('unsuspiciousblock:ancient_coin', 1),
}


def prepare_scene(case, scene, size, fov, bounds, *commands):
    client = case.client
    case.own_scene()
    language = client.evaluate('String(Probe.client().getLanguageManager().getSelected())')
    case.equal('客户端语言', language, case.runtime.needs.language)
    case.record['language'] = language
    load_area(case, *bounds)
    build_scene(case, f'function usb_probe:wiki/{scene}', *commands)
    case.action('client', f'(Probe.client().options.fov().set(new (Probe.type("java.lang.Integer"))({fov})), true)')
    case.action('client', f'Probe.resize({size[0]}, {size[1]})')
    case.action('client', 'Probe.guiScale(4)')
    case.expect('画幅与 GUI 比例', lambda: case.client.evaluate('Probe.environment()'),
                lambda value: value['framebuffer'] == size and value['guiScale'] == 4,
                expected={'framebuffer': size, 'guiScale': 4})
    return language


def move_camera(case, origin, target):
    dx = target[0] - origin[0]
    dy = target[1] - origin[1] - 1.62
    dz = target[2] - origin[2]
    rotation = (math.degrees(math.atan2(-dx, dz)), -math.degrees(math.atan2(dy, math.hypot(dx, dz))))
    move_player(case, origin, rotation)


def look_at(case, origin, target, *, face=None, reader=False):
    move_camera(case, origin, target)
    pos = [int(target[0] // 1), int(target[1] // 1), int(target[2] // 1)]
    case.record['phase'] = 'scene-hit'
    wait_for(lambda: case.client.evaluate('Intro.hit()'),
             lambda hit: hit is not None and hit['pos'] == pos
             and (face is None or hit['face'] == face)
             and (not reader or hit['item'] == 'unsuspiciousblock:suspicious_reader'))


def capture_screen(case, name, size):
    path = case.runtime.directory / name
    case.record['phase'] = 'capture'
    frame = capture_frame(case, path)
    case.record['screenshots'].append(dict(frame, relative=path.name))
    case.equal('截图世界', frame['dimension'], OVERWORLD)
    case.equal('截图画幅', [frame['width'], frame['height']], size)
    return frame['screen'].rsplit('.', 1)[-1]


def workshop_screenshot(case):
    size = [1784, 1224]
    language = prepare_scene(case, 'workshop', size, 60, (16, -5, 37, 7))
    require_blocks(case, ((19, 100, 0), 'minecraft:anvil'),
                   ((26, 100, 0), 'minecraft:enchanting_table'), ((34, 100, 0), 'minecraft:grindstone'))
    observed = []
    opened = []
    for name, (x, screen) in STATIONS.items():
        case.action('server', 'Intro.carryEye()')
        if name == 'enchanting':
            rolls = case.action('server', 'Intro.enchantmentSeed()')
        look_at(case, [x + .5, 100, -2.6], [x + .5, 100.55, .5])
        case.action('client', 'Probe.use()')
        opened.append(case.last_action)
        menu = lambda: case.client.evaluate('Intro.menu()')
        case.expect('打开真实工作台', menu, lambda value: value is not None and value['name'].endswith(screen),
                    expected=screen)
        active = case.action('server', f'Intro.fillMenu({json.dumps(name)})')
        case.expect('客户端同步工作台输入槽', menu, lambda value: value is not None
                    and (value['id'], value['left'], value['right']) == (active['menu'], active['left'], active['right']),
                    expected=active)
        if name == 'enchanting':
            case.expect('猫之瞳揭示真实附魔候选', lambda: case.client.evaluate('Intro.enchantmentOffer(2)'),
                        lambda offer: offer is not None and offer['cost'] == 30
                        and sorted(entry['id'] for entry in offer['entries']) == sorted(rolls), expected=rolls)
            case.action('client', 'Intro.enchantHover(2)')
        else:
            case.action('client', 'Intro.hoverSlot(2)')
            title = TOOLTIP_TITLES[language][name]
            case.expect('输出槽出现猫之瞳预览', lambda: case.client.evaluate('Intro.resultTooltip()'),
                        lambda lines: lines is not None and title in lines, expected=title)
        case.action('client', 'Probe.dismissNotifications()')
        observed.append(capture_screen(case, f'eye_of_cat_{name}.png', size))
        case.action('server', '(Probe.player().closeContainer(), true)')
        wait_for(lambda: case.client.evaluate('Probe.ready()'), lambda value: value['screen'] is None)
    case.check('workshop-screens', observed, [screen for _, screen in STATIONS.values()], actions=opened)


def scan_screenshot(case):
    size = [1920, 1120]
    prepare_scene(case, 'scan', size, 55, (-24, -24, 24, 30))
    case.action('server', 'Intro.equipReader()')
    case.action('server', 'Intro.dune(-7, -8, 7, 6, 6)')
    case.action('server', 'Intro.dune(-15, 12, 7, 9, 4)')
    case.action('server', 'Intro.dune(15, 14, 10, 8, 5)')
    case.action('server', 'Intro.dune(1, 24, 10, 8, 4)')
    require_blocks(case, *((pos, 'minecraft:suspicious_sand') for pos in SCAN_TARGETS))
    look_at(case, [0.5, 102, -3.5], [0.5, 103.5, 0], face='north', reader=True)
    case.action('client', 'Probe.use()')
    scan = lambda: case.client.evaluate('Intro.scan()')
    snapshot = case.expect('收到范围扫描结果', scan,
                           lambda value: value['range'] and len(value['targets']) == len(SCAN_TARGETS),
                           expected='全部埋藏目标')
    seen = [[entry['pos'], entry['id'], entry['count']] for entry in snapshot['targets']]
    expected = [[list(pos), item, count] for pos, (item, count) in SCAN_TARGETS.items()]
    case.check('scan-targets', sorted(seen), sorted(expected), actions=(case.last_action,), observation=snapshot)
    move_camera(case, (-6.5, 106, -7.5), (0.5, 103.73, 2.5))
    case.expect('扫描画面聚焦古代金币', scan, lambda value: value['focused'] == [0, 103, 2] and value['alpha'] >= .95,
                expected=[0, 103, 2])
    case.action('client', 'Probe.dismissNotifications()')
    path = case.runtime.directory / 'suspicious_reader_scan.png'
    case.record['phase'] = 'capture'
    frame = capture_f2(case.runtime.directory / 'client/screenshots', path, timeout=25,
                       press=lambda: case.action('client', 'Probe.pressF2()'))
    case.record['screenshots'].append(dict(frame, relative=path.name))
    case.equal('F2 截取世界画面', frame['screen'], None)
    case.equal('F2 后扫描 HUD 仍可见', scan()['alpha'] > 0, True)
    case.equal('截图画幅', [frame['width'], frame['height']], size)


PROBES = {
    'wiki-workshop-screenshot': ProbeSpec(
        workshop_screenshot, 'gui', '猫之瞳铁砧、附魔台和砂轮截图',
        (Check('workshop-screens', '三个独立工作台的界面类型', 'UI Kit 的实际 Screen 回执'),),
        LaunchNeeds(WITH_CLIENT, fixture_files(WIKI_WORKSHOP), own_world=True,
                    own_world_reason='固定沙漠布景与纯净无干扰工作台截图场景', wiki_desert=True),
        asset=True,
        modules=(ScriptModule('both', 'scripts/wiki_scenes.js'),),
    ),
    'wiki-reader-screenshot': ProbeSpec(
        scan_screenshot, 'gui', '可疑读取器范围扫描 HUD 截图',
        (Check('scan-targets', '场景中固定坐标、物品和数量', '客户端实际范围扫描结果'),),
        LaunchNeeds(WITH_CLIENT, fixture_files(WIKI_SCAN), own_world=True,
                    own_world_reason='固定沙漠布景与高视野干净扫描截图场景', wiki_desert=True),
        asset=True,
        modules=(ScriptModule('both', 'scripts/wiki_scenes.js'),),
    ),
}
