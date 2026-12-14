"""纯检查物品 Tooltip 的可复用 NeoForge 探针模板：校验双语文案、配色、行宽并采集悬停截图。"""
import argparse
import json
from pathlib import Path

from toolslib.repo import repo_root
from .cases import Case, wait_for
from .environment import DEFAULT_CONFIG_PATH, add_session_arguments, apply_cli_overrides, load_environment
from .preparation import PreparationBatch
from .report import render_subcommand
from .runtime import LaunchNeeds, Runtime, WITH_CLIENT, read_artifact, write_json
from .scenes import ARENA_FIXTURES, build_scene, move_player, require_blocks, stage_arena
from .screenshots import capture_frame
from .workspace import resolve_run_directory

DEFAULT_MAX_LINE_PX = 240
CAT_STATES = [
    ('acquainted', 0, 0),
    ('trusted', 45, 0),
    ('best_friend', 100, 9),
]


def check_sample_issues(sample_id: str, shift: bool, cat_tag: str | None, data: dict, max_line_px: int) -> list[str]:
    """检查单条 Tooltip 的未翻译键与超宽风险。"""
    issues = []
    for line in data['lines']:
        text = line['text']
        if ('unsuspiciousblock.' in text or 'key.unsuspiciousblock.' in text) and not text.startswith('['):
            issues.append(f'疑似未翻译键: {text}')
        if line['widthPx'] > max_line_px:
            issues.append(f'行宽超限 ({line["widthPx"]}px > {max_line_px}px): {text}')
    label = sample_id + (f'_{cat_tag}' if cat_tag else '') + ('_shift' if shift else '')
    return [f'[{label}] {msg}' for msg in issues]


def run_locale(root: Path, config: dict, artifact: Path, base_dir: Path, lang: str,
               items_filter: set[str] | None, shift_modes: list[bool],
               take_screenshots: bool, max_line_px: int, batch) -> dict:
    """在独立全新目录运行单一语种的 Tooltip 全量检查。"""
    run_dir = (base_dir / lang).resolve()
    run_dir.mkdir(parents=True)
    fixtures = (*ARENA_FIXTURES, 'data/usb_probe/function/arena/tooltip.mcfunction')
    runtime = Runtime(root, run_dir, config, LaunchNeeds(WITH_CLIENT, fixtures, own_world=True, language=lang),
                      batch=batch)
    record = dict(name=f'tooltip-{lang}', phase='prepare', actions=[], assertions=[], screenshots=[])
    case = Case(runtime, record)
    results = []
    warnings = []
    try:
        runtime.prepare(artifact)
        runtime.start('server')
        script_path = root / 'tools/probes/scripts/tooltip_inspect.js'
        script = script_path.read_text(encoding='utf-8')
        runtime.controls['server'].install(script)

        case.client
        runtime.controls['client'].install(script)

        stage_arena(case)
        build_scene(case, 'function usb_probe:arena/tooltip')
        require_blocks(case, ((0, 100, 1), 'minecraft:chest'), ((1, 100, 1), 'minecraft:chest'))
        move_player(case, (0.5, 100, -0.5), (0, 35))
        case.action('server', 'Probe.command("gamemode survival UsbProbe")')
        chest_info = case.action('server', 'Probe.openTooltipChest()')
        case.defer('server', '(Probe.player().closeContainer(), true)')
        slots = chest_info['slots']
        wait_for(lambda: case.client.evaluate(f'Probe.containerReady({len(slots)})'), bool)

        for idx, sample_id in enumerate(slots):
            if items_filter and sample_id not in items_filter and not any(sample_id.startswith(f) for f in items_filter):
                continue

            cat_variants = CAT_STATES if sample_id == 'hand_of_cat_self' else [(None, 0, 0)]
            for cat_tag, favor, lives in cat_variants:
                if cat_tag is not None:
                    case.client.evaluate(f'Probe.setCatClientState({favor}, {lives}, true)')
                else:
                    case.client.evaluate('Probe.setCatClientState(0, 0, false)')

                for shift in shift_modes:
                    case.client.evaluate(f'Probe.setTooltipShift({"true" if shift else "false"})')
                    tooltip_data = case.client.evaluate(f'Probe.inspectSlotTooltip({idx}, false)')
                    issues = check_sample_issues(sample_id, shift, cat_tag, tooltip_data, max_line_px)
                    warnings.extend(issues)

                    screenshot_rel = None
                    if take_screenshots:
                        suffix = (f'_{cat_tag}' if cat_tag else '') + ('_shift' if shift else '')
                        png_path = base_dir / 'screenshots' / lang / f'{sample_id}{suffix}.png'
                        case.client.evaluate(f'Probe.hoverContainerSlot({idx})')
                        wait_for(lambda: case.client.evaluate(f'Probe.isContainerSlotHovered({idx})'), bool, timeout=10)
                        case.action('client', 'Probe.dismissNotifications()')
                        capture_frame(case, png_path)
                        screenshot_rel = f'screenshots/{lang}/{png_path.name}'

                    results.append(dict(
                        id=sample_id,
                        lang=lang,
                        catState=cat_tag,
                        shift=shift,
                        hasTooltipImage=tooltip_data['hasTooltipImage'],
                        lines=tooltip_data['lines'],
                        issues=issues,
                        screenshot=screenshot_rel,
                    ))
        return dict(lang=lang, count=len(results), warnings=warnings, samples=results)
    finally:
        try:
            case.cleanup()
        finally:
            cleanup_errors = runtime.close() + record.get('cleanupErrors', [])
        if cleanup_errors:
            warnings.extend([f'[{lang} cleanup] {err}' for err in cleanup_errors])


def render_markdown(report: dict) -> str:
    """生成便于人工审阅的 Markdown Tooltip 巡检报告。"""
    lines = [
        '# 物品 Tooltip 巡检报告',
        '',
        f'- 产物：`{report["artifact"]}`',
        f'- 最大行宽阈值：`{report["maxLinePx"]} px`',
        f'- 总样本数：`{sum(len(loc["samples"]) for loc in report["locales"])}`',
        f'- 告警数：`{len(report["warnings"])}`',
        '',
    ]
    if report['warnings']:
        lines.append('## 告警清单')
        lines.append('')
        for w in report['warnings']:
            lines.append(f'- {w}')
        lines.append('')

    for loc in report['locales']:
        lines.append(f'## 语言：{loc["lang"]}')
        lines.append('')
        for sample in loc['samples']:
            tag = sample['id']
            if sample['catState']:
                tag += f' ({sample["catState"]})'
            if sample['shift']:
                tag += ' [Shift]'
            lines.append(f'### `{tag}`')
            if sample['hasTooltipImage']:
                lines.append('- 富组件：`TooltipComponent` 图像预览存在')
            if sample['screenshot']:
                lines.append(f'- 截图：`{sample["screenshot"]}`')
            lines.append('')
            lines.append('| # | 宽度(px) | 文本 | 颜色片段 |')
            lines.append('|---:|---:|---|---|')
            for line in sample['lines']:
                spans = ', '.join(
                    f'`{s["hex"] or "default"}{"*" if s["italic"] else ""}`:{s["text"]}'
                    for s in line['spans']
                )
                lines.append(f'| {line["index"]} | {line["widthPx"]} | {line["text"]} | {spans} |')
            lines.append('')
    return '\n'.join(lines)


def main(argv) -> int:
    parser = argparse.ArgumentParser(prog='run.py inspect-tooltips', description=__doc__)
    add_session_arguments(parser, include_heap=True)
    parser.add_argument('--lang', choices=('zh_cn', 'en_us', 'both'), default='both', help='检查语种')
    parser.add_argument('--shift', choices=('up', 'down', 'both'), default='both', help='Shift 展开模式')
    parser.add_argument('--items', help='逗号分隔的样本 ID 或前缀过滤')
    parser.add_argument('--screenshots', dest='screenshots', action='store_true', default=True, help='采集容器悬停 PNG')
    parser.add_argument('--no-screenshots', dest='screenshots', action='store_false', help='只检查文本/色值/宽度，不截 PNG')
    parser.add_argument('--max-line-px', type=int, default=DEFAULT_MAX_LINE_PX, help='单行最大像素宽度告警阈值')
    args = parser.parse_args(argv)

    root = repo_root()
    base_dir = resolve_run_directory(root, args.run_dir, prefix='tooltip-')
    config, _ = load_environment(args.config or root / DEFAULT_CONFIG_PATH, WITH_CLIENT)
    apply_cli_overrides(config, args)
    artifact_path = (args.artifact or root / 'build/probes/artifact.json').resolve()
    read_artifact(artifact_path)

    base_dir.mkdir(parents=True)

    langs = ['zh_cn', 'en_us'] if args.lang == 'both' else [args.lang]
    shift_modes = [False, True] if args.shift == 'both' else [args.shift == 'down']
    items_filter = {s.strip() for s in args.items.split(',') if s.strip()} if args.items else None

    locales = []
    batch = PreparationBatch(base_dir / 'prepared') if len(langs) > 1 else None
    all_warnings = []
    for lang in langs:
        loc_result = run_locale(root, config, artifact_path, base_dir, lang, items_filter,
                                shift_modes, args.screenshots, args.max_line_px, batch)
        locales.append(loc_result)
        all_warnings.extend(loc_result['warnings'])

    report = dict(
        artifact=str(artifact_path),
        maxLinePx=args.max_line_px,
        warnings=all_warnings,
        locales=locales,
    )
    write_json(base_dir / 'tooltip-report.json', report)
    (base_dir / 'tooltip-report.md').write_text(render_markdown(report), encoding='utf-8')
    exit_code = 1 if all_warnings else 0
    cases = [
        dict(
            name=f'inspect-tooltips-{loc["lang"]}',
            surface='gui',
            session=loc['lang'],
            status='fail' if loc['warnings'] else 'pass',
            message='; '.join(loc['warnings'][:5]),
            assertions=[dict(label=warning, expected=[], actual=warning, passed=False) for warning in loc['warnings']],
            checks=[dict(id=f'tooltip-{loc["lang"]}', basis='双语文案、行宽与富组件检查',
                         source='container-tooltip', passed=not loc['warnings'])],
            screenshots=[dict(relative=f'../{s["screenshot"]}') for s in loc['samples'] if s.get('screenshot')],
        )
        for loc in locales
    ]
    render_subcommand(
        base_dir,
        title='neoforge-inspect-tooltips',
        exit_code=exit_code,
        primary_file='tooltip-report.json',
        cases=cases,
        extra_dirs=[base_dir / lang for lang in langs],
        summary=dict(maxLinePx=args.max_line_px, warningCount=len(all_warnings)),
    )
    print(f'Tooltip 巡检完成：{base_dir}（告警 {len(all_warnings)} 条）')
    return exit_code
