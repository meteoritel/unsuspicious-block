"""物品 Tooltip 巡检：单会话切换语种，核对容器槽位和实际悬停状态。"""
from dataclasses import dataclass, replace
import argparse
import json
from pathlib import Path
import time

from toolslib.repo import repo_root
from .cases import Case
from .verdicts import wait_for
from .environment import DEFAULT_CONFIG_PATH, add_session_arguments, apply_cli_overrides, load_environment
from .execution import PASSED, ExecutionResult
from .runtime import Runtime, read_artifact
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT
from .fixtures import ARENA, fixture_files
from .scenes import build_scene, move_player, require_blocks, stage_arena
from .screenshots import capture_frame
from .workspace import resolve_run_directory


NEEDS = LaunchNeeds(
    WITH_CLIENT,
    fixtures=fixture_files(ARENA, extra=('data/usb_probe/function/arena/tooltip.mcfunction',)),
    own_world=True, own_world_reason='在独立容器中巡检双语物品提示',
    modules=(
        ScriptModule('both', 'scripts/tooltip_inspect.js'),
        ScriptModule('client', 'scripts/loot_ui_inspect.js'),
    ),
)


@dataclass(frozen=True, slots=True)
class TooltipTarget:
    id: str
    slot: int
    item: str
    components: str


def _sample_id(lang, item_id, shift):
    mode = 'down' if shift else 'up'
    return f'{lang}/{item_id}/{mode}'


def _switch_language_in_session(case: Case, lang: str) -> None:
    current = case.client.evaluate('String(Probe.client().getLanguageManager().getSelected())')
    if current == lang:
        return
    case.action('client', f'Probe.lootUiSwitchLanguage({json.dumps(lang)})')
    wait_for(
        lambda: case.client.evaluate('Probe.lootUiLanguageState()'),
        lambda state: state['done'] and not state['overlay'] and state['selected'] == lang,
        timeout=60,
    )


def _inspect_sample(case, target, lang, shift):
    sample_id = _sample_id(lang, target.id, shift)
    expected = dict(hovered=True, lang=lang, slot=target.slot, item=target.item,
                    shiftObserved=shift, components=target.components)
    with case.step(label=sample_id, purpose='observation') as step:
        step['checks'].append(sample_id)
        actual = case.client.evaluate('Probe.hoveredTooltipInput()')
        if actual != expected or actual['shiftObserved'] is not shift:
            case.record['coverageGaps'].append(dict(
                phase=lang, id=sample_id, reason='悬停输入与指定样本不符',
                expected=expected, actual=actual, stepId=step['id'],
            ))
            return

        stem = target.id + ('_shift' if shift else '')
        screenshot = f'screenshots/{lang}/{stem}.png'
        step['requiredFrames'].append(screenshot)
        capture = capture_frame(case, case.runtime.directory / screenshot)
        after = case.client.evaluate('Probe.hoveredTooltipInput()')
        matched = after == actual and after['shiftObserved'] is shift
        capture.update(relative=screenshot, language=actual['lang'], sampleId=sample_id, scene='natural',
                       actionId=case.last_action, stepId=step['id'],
                       purpose='acceptance' if matched else 'diagnostic')
        step['frames'].append(screenshot)
        case.record['screenshots'].append(capture)
        if not matched:
            case.record['coverageGaps'].append(dict(
                phase=lang, id=sample_id, reason='截图期间悬停输入改变',
                expected=expected, before=actual, actual=after, stepId=step['id'],
            ))
            return
        step['afterCapture'] = after

        case.record['checks'].append(dict(
            id=sample_id, stepId=step['id'], source='container-tooltip',
            basis='截图前后的语种、槽位、物品组件与 Shift 均匹配指定样本',
            passed=matched, expected=expected, actual=actual, actionIds=step['actions'],
            evidence=[screenshot],
        ))


def run_shared_session(
    case: Case,
    artifact: Path,
    langs: list[str],
    items_filter: set[str],
    shift_modes: list[bool],
) -> None:
    """在单次双端会话内完成全部语种的 Tooltip 巡检，避免按语种重复启停 JVM。"""
    record = case.record
    case.runtime.prepare(artifact)
    case.runtime.start('server')
    client = case.client
    stage_arena(case)
    build_scene(case, 'function usb_probe:arena/tooltip')
    require_blocks(case, ((0, 100, 1), 'minecraft:chest'), ((1, 100, 1), 'minecraft:chest'))
    move_player(case, (0.5, 100, -0.5), (0, 35))
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    case.defer('server', '(Probe.player().closeContainer(), true)')
    slots = case.action('server', 'Probe.openTooltipChest()')
    targets = [TooltipTarget(**slot) for slot in slots]
    ids = {target.id for target in targets}
    chosen = [target for target in targets if not items_filter or target.id in items_filter]
    requested = [target.id for target in chosen]
    missing = sorted(items_filter - ids)
    record['selection'] = dict(languages=langs, shiftModes=shift_modes, requested=sorted(items_filter),
                               selected=requested)
    for lang in langs:
        for item_id in [*requested, *missing]:
            for shift in shift_modes:
                sample_id = _sample_id(lang, item_id, shift)
                record['requiredChecks'].append(sample_id)
                if item_id in missing:
                    record['coverageGaps'].append(dict(phase=lang, id=sample_id, reason=f'样本箱无此选择项：{item_id}'))
    if not chosen:
        return

    wait_for(lambda: client.evaluate(f'Probe.containerReady({len(slots)})'), bool)
    for lang in langs:
        _switch_language_in_session(case, lang)
        for target in chosen:
            with case.step(label=f'准备 {lang}/{target.id}', purpose='setup'):
                case.action('client', f'Probe.hoverContainerSlot({target.slot})')
                # 指针位置要到下一帧才反映在活动槽位上；到时仍未命中则逐项保留实际输入。
                deadline = time.monotonic() + 10
                wait_for(lambda: client.evaluate('Probe.hoveredTooltipInput()'),
                         lambda view: view.get('slot') == target.slot or time.monotonic() >= deadline)
            for shift in shift_modes:
                _inspect_sample(case, target, lang, shift)


def main(argv) -> int:
    parser = argparse.ArgumentParser(prog='run.py inspect-tooltips', description=__doc__)
    add_session_arguments(parser, include_heap=True)
    parser.add_argument('--lang', choices=('zh_cn', 'en_us', 'both'), default='both', help='检查语种')
    parser.add_argument('--shift', choices=('up', 'down', 'both'), default='up', help='Shift 展开模式（仅在真实按键可达时观测）')
    parser.add_argument('--items', help='逗号分隔的精确样本 ID')
    args = parser.parse_args(argv)
    items_filter = {item.strip() for item in args.items.split(',')} if args.items is not None else set()
    if '' in items_filter:
        parser.error('--items 需要非空的精确样本 ID')

    root = repo_root()
    base_dir = resolve_run_directory(root, args.run_dir, prefix='tooltip-')
    config, _ = load_environment(args.config or root / DEFAULT_CONFIG_PATH, WITH_CLIENT)
    apply_cli_overrides(config, args)
    artifact_path = (args.artifact or root / 'build/probes/artifact.json').resolve()
    read_artifact(artifact_path)

    base_dir.mkdir(parents=True)

    langs = ['zh_cn', 'en_us'] if args.lang == 'both' else [args.lang]
    shift_modes = [False, True] if args.shift == 'both' else [args.shift == 'down']

    report = dict(name='neoforge-inspect-tooltips', artifactDir=str(base_dir), artifact=str(artifact_path),
                  framePolicy='required', requiredChecks=[], checks=[], assertions=[], actions=[], screenshots=[],
                  coverageGaps=[], cleanupErrors=[])
    runtime = Runtime(root, base_dir, config, replace(NEEDS, language=langs[0]))
    case = Case(runtime, report)
    failure = None
    try:
        run_shared_session(case, artifact_path, langs, items_filter, shift_modes)
    except BaseException as error:
        failure = error

    gap_count = len(report['coverageGaps'])
    if failure is None and not gap_count:
        report['status'] = PASSED
    execution = ExecutionResult(report, 'gui', 'tooltip-report.json', dict(gapCount=gap_count))
    code = execution.finish_session(failure, case=case)
    print(f'Tooltip 巡检完成：{base_dir}（缺口 {gap_count} 条，退出码 {code}）')
    return code
