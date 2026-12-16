"""按会话启动需求推导隔离环境的服务端/客户端选项与 JVM 属性。"""
import json


def view_distance(needs) -> int:
    return 9 if needs.wiki_desert else 3


def generator_settings(needs) -> str:
    if not needs.wiki_desert:
        return ''
    # 沙面延伸到布景以外，远景仍由同一高度的沙地填满。
    desert = dict(biome='minecraft:desert', lakes=False, features=False, layers=[
        dict(block='minecraft:bedrock', height=1),
        dict(block='minecraft:sandstone', height=159),
        dict(block='minecraft:sand', height=4),
    ])
    return f'generator-settings={json.dumps(desert, separators=(",", ":"))}\n'


def server_properties(needs, *, game_port: int) -> str:
    level_type = 'normal' if needs.normal_world else 'flat'
    return (
        f'server-ip=127.0.0.1\nserver-port={game_port}\nonline-mode=false\n'
        f'level-type=minecraft:{level_type}\nlevel-seed=1\nspawn-protection=0\n'
        f'view-distance={view_distance(needs)}\n'
        'simulation-distance=3\n'
        'max-players=1\nallow-flight=true\ngamemode=survival\ndifficulty=peaceful\n'
        f'function-permission-level=2\n{generator_settings(needs)}'
    )


def client_options(needs) -> str:
    presentation = 'renderClouds:"false"\nshowAutosaveIndicator:false\nbobView:false\nattackIndicator:0\n'
    return (
        'pauseOnLostFocus:false\nguiScale:2\n'
        f'renderDistance:{view_distance(needs)}\nmaxFps:30\nfullscreen:false\n'
        'onboardAccessibility:false\ntutorialStep:none\n'
        f'lang:{needs.language}\n'
        + (presentation if needs.wiki_desert else '')
    )


def jvm_properties(needs, loot_profile) -> tuple[str, ...]:
    properties = []
    if loot_profile is not None:
        properties.extend(['-Xlog:gc=info', '-Dusb.loot.profile=' + loot_profile])
    if needs.loot_debug:
        properties.append('-Dusb.loot.debug=true')
    return tuple(properties)


def tracking_settings(settings: dict, needs) -> dict:
    rules = settings.get('additional_tracking_rules', [])
    settings['additional_tracking_rules'] = list(dict.fromkeys([*rules, *needs.tracked_tables]))
    return settings
