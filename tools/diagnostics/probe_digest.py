"""面向 Agent 与开发者的探针运行目录机械解析工具，输出低 Token 摘要、按偏移切片与隐性异常快筛。"""
import argparse
import json
from pathlib import Path
import sys
from typing import Any

TOOLS_DIR = Path(__file__).resolve().parents[1]
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))
if str(TOOLS_DIR / 'probes') not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR / 'probes'))

from toolslib.cli import configure_console
from probelib.log_scanner import decode_rpc_line, read_byte_slice, scan_run_logs


_PRIMARY_CANDIDATES = (
    'probe-run.json',
    'batch.json',
    'result.json',
    'benchmark.json',
    'tooltip-report.json',
)


def _load_primary(run_dir: Path) -> tuple[str | None, dict[str, Any]]:
    for filename in _PRIMARY_CANDIDATES:
        candidate = run_dir / filename
        if candidate.is_file():
            return filename, json.loads(candidate.read_text(encoding='utf-8'))
    return None, {}


def _discover_bases(run_dir: Path, primary_name: str | None, primary: dict[str, Any]) -> list[Path]:
    bases: list[Path] = []
    if primary_name == 'probe-run.json':
        for session in primary.get('sessions', ()):
            if isinstance(session, dict) and session.get('name'):
                bases.append(run_dir / session['name'])
    elif primary_name == 'batch.json':
        for item in primary.get('items', ()):
            if isinstance(item, dict) and item.get('name'):
                bases.append(run_dir / item['name'])
    elif primary_name == 'tooltip-report.json':
        for loc in primary.get('locales', ()):
            if isinstance(loc, dict) and loc.get('lang'):
                bases.append(run_dir / loc['lang'])
    else:
        for child in sorted(run_dir.iterdir()):
            if child.is_dir() and (child / 'manifest.json').is_file():
                bases.append(child)
    return bases


def _extract_ui_findings(primary: dict[str, Any]) -> dict[str, Any]:
    """提取 UI 文本/布局问题、缺失卡片与空可控模组等隐性异常信号。"""
    text_issues: list[dict[str, Any]] = []
    missing_cards: list[dict[str, Any]] = []
    empty_controllable: list[str] = []
    screenshots: list[dict[str, Any]] = []

    def inspect_case(name: str, payload: dict[str, Any]):
        for shot in payload.get('screenshots', ()):
            if isinstance(shot, dict):
                screenshots.append(dict(
                    case=name,
                    relative=shot.get('relative') or shot.get('path'),
                    screen=shot.get('screen'),
                    width=shot.get('width'),
                    height=shot.get('height'),
                    diagnostic=bool(shot.get('diagnostic', False)),
                ))
        obs = payload.get('observations')
        if not isinstance(obs, dict):
            return
        for key in ('textAndLayoutIssues', 'reloadedTextIssues'):
            issues = obs.get(key)
            if isinstance(issues, list) and issues:
                text_issues.append(dict(case=name, phase=key, issues=issues))
        for obs_key, obs_val in obs.items():
            if isinstance(obs_val, dict) and 'missingCard' in obs_val:
                missing_cards.append(dict(case=name, target=obs_key, missingCard=obs_val['missingCard']))
        glm_before = obs.get('glmBefore')
        if isinstance(glm_before, dict) and 'controllableMods' in glm_before and not glm_before['controllableMods']:
            empty_controllable.append(name)

    if isinstance(primary.get('cases'), list):
        for case in primary['cases']:
            if isinstance(case, dict):
                inspect_case(case.get('name', 'case'), case)
    else:
        inspect_case(primary.get('name', 'run'), primary)

    return dict(
        screenshots=screenshots,
        textAndLayoutIssues=text_issues,
        missingCards=missing_cards,
        emptyControllableMods=empty_controllable,
    )


def _extract_outcomes(primary_name: str | None, primary: dict[str, Any]) -> dict[str, Any]:
    items = []
    gaps = []
    cleanup_errors = list(primary.get('cleanupErrors') or ())

    def add_case(case: dict[str, Any]):
        status = case.get('status', 'unknown')
        entry = dict(
            name=case.get('name', 'unknown'),
            status=status,
            executed=case.get('executed', True),
            message=case.get('message') or case.get('failure') or case.get('reason', ''),
        )
        if case.get('primaryStatus'):
            entry['primaryStatus'] = case['primaryStatus']
            entry['primaryFailure'] = case.get('primaryFailure') or case.get('primaryMessage', '')
        failed_checks = [
            dict(
                id=c.get('id'),
                phase=c.get('phase'),
                status=c.get('status') or ('pass' if c.get('passed') else 'fail'),
                reason=c.get('reason', ''),
                expected=c.get('expected'),
                actual=c.get('actual'),
            )
            for c in case.get('checks', ())
            if isinstance(c, dict) and (c.get('passed') is False or c.get('status') in ('fail', 'blocked', 'not_covered'))
        ]
        failed_assertions = [
            dict(
                id=a.get('id') or a.get('label'),
                phase=a.get('phase'),
                status=a.get('status') or ('pass' if a.get('passed') else 'fail'),
                reason=a.get('reason', ''),
                expected=a.get('expected'),
                actual=a.get('actual'),
            )
            for a in case.get('assertions', ())
            if isinstance(a, dict) and (a.get('passed') is False or a.get('status') in ('fail', 'blocked', 'not_covered'))
        ]
        if failed_checks:
            entry['failedChecks'] = failed_checks
        if failed_assertions:
            entry['failedAssertions'] = failed_assertions
        items.append(entry)

        if entry['executed'] is False or status in ('skipped', 'not_covered'):
            gaps.append(dict(kind='skipped' if status == 'skipped' else 'not_covered',
                             name=entry['name'], reason=entry['message']))
        for gap in case.get('coverageGaps') or case.get('incompleteCoverage') or ():
            if isinstance(gap, dict):
                gaps.append(dict(kind='coverage_gap', **gap))
        cleanup_errors.extend(case.get('cleanupErrors') or ())

    if primary_name == 'probe-run.json':
        for case in primary.get('cases', ()):
            if isinstance(case, dict):
                add_case(case)
    elif primary_name == 'batch.json':
        for item in primary.get('items', ()):
            if isinstance(item, dict):
                add_case(item)
    elif primary_name is not None:
        add_case(primary)

    derived_status = primary.get('status')
    if derived_status is None and items:
        statuses = [entry['status'] for entry in items]
        derived_status = (
            'error' if 'error' in statuses or cleanup_errors
            else 'fail' if 'fail' in statuses
            else 'not_covered' if 'not_covered' in statuses
            else 'pass'
        )
    derived_acceptable = primary.get('acceptable')
    if derived_acceptable is None and derived_status is not None:
        derived_acceptable = derived_status == 'pass' and not gaps and not cleanup_errors

    return dict(
        primaryFile=primary_name,
        status=derived_status,
        exitCode=primary.get('exitCode'),
        acceptable=derived_acceptable,
        reportError=primary.get('reportError'),
        items=items,
        gaps=gaps,
        cleanupErrors=cleanup_errors,
    )


def build_digest(run_dir: Path, *, include_noise: bool = False) -> dict[str, Any]:
    """生成运行目录的紧凑结构化摘要，供 Agent 或报告消费。"""
    primary_name, primary = _load_primary(run_dir)
    bases = _discover_bases(run_dir, primary_name, primary)
    logs = scan_run_logs(run_dir, bases)
    outcomes = _extract_outcomes(primary_name, primary)
    ui = _extract_ui_findings(primary)

    triage_alerts: list[dict[str, Any]] = []
    if logs['crashes']:
        triage_alerts.append(dict(kind='crash_report', files=logs['crashes']))
    unknown_errors = [item for item in logs['unknownIssues'] if item['severity'] == 'ERROR']
    if unknown_errors:
        triage_alerts.append(dict(
            kind='hidden_runtime_errors' if outcomes.get('exitCode') == 0 else 'runtime_errors',
            clusters=[dict(clusterId=c['clusterId'], side=c['side'], logger=c['logger'],
                           count=c['count'], first=c['first'], sample=c['sample'][:220])
                      for c in unknown_errors],
        ))
    if logs['missingLogs']:
        triage_alerts.append(dict(kind='missing_logs', details=logs['missingLogs']))
    if ui['textAndLayoutIssues']:
        triage_alerts.append(dict(kind='ui_text_layout_issues', items=ui['textAndLayoutIssues']))
    if ui['missingCards']:
        triage_alerts.append(dict(kind='ui_missing_cards', items=ui['missingCards']))
    if ui['emptyControllableMods']:
        triage_alerts.append(dict(kind='empty_controllable_mods', cases=ui['emptyControllableMods']))
    if outcomes['gaps']:
        triage_alerts.append(dict(kind='coverage_gaps', items=outcomes['gaps']))
    if outcomes['cleanupErrors']:
        triage_alerts.append(dict(kind='cleanup_errors', items=outcomes['cleanupErrors']))
    if logs['rpc']['errors']:
        triage_alerts.append(dict(kind='rpc_errors', items=logs['rpc']['errors'][:10]))

    log_summary = dict(
        scannedFiles=logs['scannedFiles'],
        missingLogs=logs['missingLogs'],
        crashes=logs['crashes'],
        shutdownJstacks=logs['shutdownJstacks'],
        ticksBehindCount=len(logs['ticksBehind']),
        unknownIssues=logs['unknownIssues'],
        expectedFixtureWarnings=logs['expectedFixtureWarnings'],
        knownEnvNoiseCount=sum(item['count'] for item in logs['knownEnvNoise']),
        rpc=dict(
            files=logs['rpc']['files'],
            totalCalls=logs['rpc']['totalCalls'],
            errorCount=len(logs['rpc']['errors']),
            errors=logs['rpc']['errors'][:10],
            slowCalls=logs['rpc']['slowCalls'][:10],
        ),
    )
    if include_noise:
        log_summary['knownEnvNoise'] = logs['knownEnvNoise']

    return dict(
        runDir=str(run_dir.resolve()),
        outcomes=outcomes,
        logs=log_summary,
        ui=ui,
        triageAlerts=triage_alerts,
    )


def format_markdown(digest: dict[str, Any]) -> str:
    outcomes = digest['outcomes']
    logs = digest['logs']
    ui = digest['ui']
    lines = [
        f'# 探针运行摘要：{Path(digest["runDir"]).name}',
        '',
        f'- 主记录：`{outcomes["primaryFile"] or "缺失"}` · 状态：`{outcomes["status"]}` · 退出码：`{outcomes["exitCode"]}` · 可验收：`{outcomes["acceptable"]}`',
        '',
        '## 1. 改动结果',
    ]
    for item in outcomes['items']:
        line = f'- `{item["name"]}`: **{item["status"]}**'
        if item.get('executed') is False:
            line += ' (未执行)'
        if item.get('message'):
            line += f' — {item["message"]}'
        lines.append(line)
        for fail in item.get('failedChecks', ()) + item.get('failedAssertions', ()):
            lines.append(
                f'  - `[{fail["status"].upper()}]` {fail.get("phase") or ""}/{fail.get("id")}: '
                f'{fail.get("reason") or ""} (expected={fail.get("expected")!r}, actual={fail.get("actual")!r})'
            )

    lines.extend(['', '## 2. 日志异常'])
    if logs['crashes']:
        lines.append(f'- **崩溃报告**：{", ".join(logs["crashes"])}')
    if logs['unknownIssues']:
        for cluster in logs['unknownIssues']:
            first = cluster['first']
            lines.append(
                f'- **[{cluster["severity"]}]** `{cluster["clusterId"]}` ({cluster["side"]}/{cluster["logger"]}, '
                f'x{cluster["count"]}, 阶段={",".join(cluster["phases"])}) '
                f'→ `{first["file"]}:{first["lineStart"]}` `bytes={first["byteOffset"]}+{first["byteLength"]}`'
            )
            lines.append(f'  - 样本：`{cluster["sample"].splitlines()[0][:180]}`')
    else:
        lines.append('- 未发现未知 WARN/ERROR。')
    lines.append(f'- 已折叠已知环境噪音累计：`{logs["knownEnvNoiseCount"]}` 条（传 `--include-noise` 展开）。')
    if logs['rpc']['errorCount'] or logs['rpc']['slowCalls']:
        lines.append(f'- RPC 异常 `{logs["rpc"]["errorCount"]}` 条，慢调用 `{len(logs["rpc"]["slowCalls"])}` 条。')

    lines.extend(['', '## 3. 玩家界面（需人工复核视觉效果）'])
    if ui['screenshots']:
        for shot in ui['screenshots']:
            meta = f'{shot.get("screen") or ""} {shot.get("width") or ""}x{shot.get("height") or ""}'.strip()
            lines.append(f'- `{shot["relative"]}` ({meta})' + (' [诊断图]' if shot['diagnostic'] else ''))
    else:
        lines.append('- 无截图产物。')
    if ui['textAndLayoutIssues']:
        lines.append(f'- 文本/布局告警：{ui["textAndLayoutIssues"]}')
    if ui['missingCards']:
        lines.append(f'- 缺失卡片：{ui["missingCards"]}')

    lines.extend(['', '## 4. 缺口与隐性告警'])
    if digest['triageAlerts']:
        for alert in digest['triageAlerts']:
            lines.append(f'- **{alert["kind"]}**')
    else:
        lines.append('- 未检出覆盖缺口或隐性告警。')
    return '\n'.join(lines) + '\n'


def cmd_summary(args) -> int:
    digest = build_digest(args.run_dir, include_noise=args.include_noise)
    if args.format == 'json':
        print(json.dumps(digest, ensure_ascii=False, indent=2))
    else:
        print(format_markdown(digest), end='')
    return 0


def cmd_triage(args) -> int:
    digest = build_digest(args.run_dir, include_noise=False)
    alerts = digest['triageAlerts']
    payload = dict(
        runDir=digest['runDir'],
        exitCode=digest['outcomes']['exitCode'],
        status=digest['outcomes']['status'],
        alertCount=len(alerts),
        alerts=alerts,
    )
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return 1 if alerts else 0


def cmd_slice(args) -> int:
    run_dir = args.run_dir
    if args.cluster:
        digest = build_digest(run_dir, include_noise=True)
        pool = (
            digest['logs']['unknownIssues']
            + digest['logs']['expectedFixtureWarnings']
            + digest['logs'].get('knownEnvNoise', [])
        )
        cluster = next((item for item in pool if item['clusterId'] == args.cluster), None)
        if cluster is None:
            print(f'未找到聚类 ID: {args.cluster}', file=sys.stderr)
            return 2
        loc = cluster['last'] if args.occurrence == 'last' else cluster['first']
        sliced = read_byte_slice(run_dir, loc['file'], loc['byteOffset'], loc['byteLength'],
                                 context_bytes=args.context_bytes)
        print(json.dumps(dict(cluster=cluster, slice=sliced), ensure_ascii=False, indent=2))
        return 0

    if args.rpc_id is not None:
        primary_name, primary = _load_primary(run_dir)
        bases = _discover_bases(run_dir, primary_name, primary)
        rpc_info = scan_run_logs(run_dir, bases)['rpc']
        matches = []
        for rel in rpc_info['files']:
            if args.file and rel != args.file:
                continue
            with (run_dir / rel).open('r', encoding='utf-8', errors='replace') as stream:
                for line_no, raw in enumerate(stream, start=1):
                    if not raw.strip():
                        continue
                    decoded = decode_rpc_line(raw)
                    if str(decoded.get('id')) == str(args.rpc_id) or decoded.get('actionId') == args.rpc_id:
                        decoded.pop('body', None)
                        matches.append(dict(file=rel, line=line_no, record=decoded))
        if not matches:
            print(f'未找到 RPC 记录: {args.rpc_id}', file=sys.stderr)
            return 2
        print(json.dumps(matches, ensure_ascii=False, indent=2))
        return 0

    if not args.file or args.byte_offset is None:
        print('slice 需要指定 --cluster、--rpc-id 或同时指定 --file 与 --byte-offset', file=sys.stderr)
        return 2
    sliced = read_byte_slice(run_dir, args.file, args.byte_offset, args.bytes, context_bytes=args.context_bytes)
    print(json.dumps(sliced, ensure_ascii=False, indent=2))
    return 0


def main(argv=None) -> int:
    configure_console()
    parser = argparse.ArgumentParser(prog='probe_digest.py', description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)

    p_sum = sub.add_parser('summary', help='输出运行目录的单屏紧凑摘要')
    p_sum.add_argument('run_dir', type=Path, help='探针运行目录')
    p_sum.add_argument('--format', choices=('md', 'json'), default='md')
    p_sum.add_argument('--include-noise', action='store_true', help='同时展开已知环境噪音聚类')

    p_tri = sub.add_parser('triage', help='快筛假绿灯与隐性异常（发现告警返回 1，无告警返回 0）')
    p_tri.add_argument('run_dir', type=Path, help='探针运行目录')

    p_slc = sub.add_parser('slice', help='按聚类 ID、字节偏移或 RPC ID 精准拉取局部原文切片')
    p_slc.add_argument('run_dir', type=Path, help='探针运行目录')
    p_slc.add_argument('--cluster', help='异常聚类 ID')
    p_slc.add_argument('--occurrence', choices=('first', 'last'), default='first')
    p_slc.add_argument('--file', help='相对运行目录的文件路径')
    p_slc.add_argument('--byte-offset', type=int, help='起始字节偏移')
    p_slc.add_argument('--bytes', type=int, default=512, help='目标字节长度')
    p_slc.add_argument('--context-bytes', type=int, default=256, help='前后扩展上下文字节数')
    p_slc.add_argument('--rpc-id', help='按 RPC 序号或 actionId 解包对应 JSONL 行')

    args = parser.parse_args(argv)
    if not args.run_dir.is_dir():
        print(f'运行目录不存在: {args.run_dir}', file=sys.stderr)
        return 2
    if args.command == 'summary':
        return cmd_summary(args)
    if args.command == 'triage':
        return cmd_triage(args)
    return cmd_slice(args)


if __name__ == '__main__':
    raise SystemExit(main())
