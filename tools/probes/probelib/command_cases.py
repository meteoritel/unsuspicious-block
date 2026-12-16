"""使用 Minecraft 命令输出判定真实玩家场景。"""
import re
from uuid import uuid4

from .autojs import ProbeError
from .definition import ProbeSpec
from .fixtures import CAT_BOND, fixture_files
from .runtime import LaunchNeeds
from .verdicts import Check


CAT_BOND_FUNCTION = 'data/usb_probe/function/cat_bond_command.mcfunction'
CAT_BOND_STORAGE = 'usb_probe:cat_bond_command'
PLAYER_JOINED = re.compile(r'\]: ([A-Za-z0-9_]{1,16}) joined the game$')
SNBT_FIELD = re.compile(r'([a-zA-Z]+):\s*(?:"([a-zA-Z0-9-]+)"|([a-zA-Z0-9-]+))')
STORAGE_REPLY = re.compile(rf'\b{CAT_BOND_STORAGE} has the following contents: (.+)$')


def cat_bond_command(case):
    console = case.runtime.console
    run_id = uuid4().hex
    name = case.record['name']
    case.record['phase'] = 'player-join'
    print(f'请用 Minecraft 1.21.1 NeoForge 客户端进入 127.0.0.1:{case.runtime.config["gamePort"]}，等待羁绊命令验证。',
          flush=True)
    joined = console.wait(lambda line, _: PLAYER_JOINED.search(line), timeout=300, description='等待玩家进服')
    player = joined.group(1)
    case.record['phase'] = 'console'
    log = dict(relative=console.log.name, runId=run_id, player=player, lines=[])
    case.artifact('command-log', '命令日志', log['relative'])
    storage = f'storage {CAT_BOND_STORAGE} observation'
    action = case.commands(
        f'data modify {storage} set value {{run:"{run_id}",case:"{name}",phase:"begin"}}',
        f'data get {storage}',
        f'execute as {player} run function usb_probe:cat_bond_command',
        f'data get {storage}',
        f'data get {storage}.run',
    )
    actual = None

    def observe(line, offset):
        nonlocal actual
        reply = STORAGE_REPLY.search(line)
        if reply is None:
            return None
        payload = reply.group(1)
        log['lines'].append(dict(byteOffset=offset, text=line))
        if payload == f'"{run_id}"':
            if actual is None:
                raise ProbeError(f'命令日志缺少结束观察: {line}')
            return actual
        fields = {key: quoted or plain for key, quoted, plain in SNBT_FIELD.findall(payload)}
        if fields.get('run') != run_id or fields.get('case') != name:
            raise ProbeError(f'命令日志身份不符: {line}')
        expected_phase = 'begin' if len(log['lines']) == 1 else 'end'
        if fields.get('phase') != expected_phase or len(log['lines']) > 2:
            raise ProbeError(f'命令日志阶段无效或重复: {line}')
        if expected_phase == 'begin':
            return None
        if any(fields.get(key) != '1' for key in ('setOk', 'addOk', 'getOk')):
            raise ProbeError(f'羁绊命令执行失败: {line}')
        actual = int(fields['bond'])
        return None

    actual = console.wait(observe, timeout=15, description='等待羁绊命令返回值')
    case.check('bond-command-result', actual, 22, actions=(action,), observation=log)


PROBES = {
    'cat-bond-command': ProbeSpec(
        cat_bond_command, 'server', '真实玩家羁绊命令的日志回显',
        (Check('bond-command-result', '真实玩家羁绊设置 17 后增加 5', '服务端控制台的函数存储读回'),),
        LaunchNeeds(fixtures=fixture_files(CAT_BOND), own_world=True,
                    own_world_reason='需真实玩家手动进服并独立采集命令日志', autojs=()),
        manual=True,
    ),
}
