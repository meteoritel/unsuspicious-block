"""共享的 Wiki 场景施工、镜头定位与帧采集。"""
import math

from .scenes import OVERWORLD, build_scene, load_area, move_player
from .screenshots import capture_frame
from .verdicts import wait_for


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
    case.record['screenshots'].append(dict(frame, relative=path.name, purpose='asset', actionId=case.last_action))
    case.equal('截图世界', frame['dimension'], OVERWORLD)
    case.equal('截图画幅', [frame['width'], frame['height']], size)
    return frame['screen'].rsplit('.', 1)[-1]
