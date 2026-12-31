"""按实机输入、观察面和原图索引证据，支持日志快筛、原文切片与人工复核写回。"""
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
from probelib.evidence import RunEvidence, evidence_path, observations
from probelib.execution import review_run
from probelib.log_scanner import decode_rpc_line, read_byte_slice
from probelib.report import render_html
from probelib.review import review_state


def _extract_outcomes(run: RunEvidence) -> dict:
    primary = run.record
    review = review_state(run)
    items = []
    for case in run.cases:
        entry = dict(
            name=case['name'], session=case['session'], language=case.get('language'),
            execution=case.get('execution'), mechanical=case.get('mechanical'),
            status=case['status'], executed=case.get('executed', True), message=case['message'],
        )
        for key in ('primaryStatus', 'primaryFailure', 'cleanupErrors', 'reportError', 'framePolicy', 'links',
                    'worldGroup', 'worldReason', 'coverageGaps', 'requiredChecks'):
            if key in case:
                entry[key] = case[key]
        entry['checks'] = case['checks']
        entry['assertions'] = case['assertions']
        entry['actions'] = list(case['actions'].values())
        if case['scenarioLogs']:
            entry['scenarioLogs'] = case['scenarioLogs']
        entry['steps'] = []
        for step in case['steps']:
            fields = ('id', 'label', 'purpose', 'actions', 'inputAction', 'dispatch', 'receipt', 'checks',
                      'observations', 'afterCapture', 'requiredFrames', 'frames', 'rpc', 'logs')
            entry['steps'].append({key: step[key] for key in fields if key in step})
        items.append(entry)
    return dict(
        runId=primary.get('runId', run.directory.name), primaryFile=run.filename,
        selected=primary.get('selected'), unselected=primary.get('unselected'),
        execution=primary.get('execution'), mechanical=primary.get('mechanical'),
        primaryStatus=primary.get('primaryStatus'), primaryFailure=primary.get('primaryFailure'),
        review=review, status=primary.get('status'), exitCode=primary.get('exitCode'),
        acceptable=review['status'] == 'accepted', reportError=primary.get('reportError'),
        items=items, sessions=run.sessions, cleanupErrors=primary.get('cleanupErrors', []),
    )


def build_digest(run_dir: Path, *, include_noise: bool = False) -> dict[str, Any]:
    """生成当前证据摘要，机器状态和日志索引保持发布时口径。"""
    run = RunEvidence.open(run_dir)
    logs = run.logs
    outcomes = _extract_outcomes(run)
    ui = dict(screenshots=run.screenshots,
              findings=[item for case in run.cases for item in case['findings']])

    triage_alerts: list[dict[str, Any]] = []
    if logs['crashes']:
        triage_alerts.append(dict(kind='crash_report', files=logs['crashes']))
    unknown_errors = [item for item in logs['unknownIssues'] if item['severity'] == 'ERROR']
    if unknown_errors:
        triage_alerts.append(dict(
            kind='hidden_runtime_errors' if outcomes.get('exitCode') == 0 else 'runtime_errors',
            clusters=[dict(clusterId=cluster['clusterId'], side=cluster['side'], logger=cluster['logger'],
                           count=cluster['count'], first=cluster['first'], sample=cluster['sample'][:220])
                      for cluster in unknown_errors],
        ))
    warnings = [item['clusterId'] for item in logs['unknownIssues'] if item['severity'] == 'WARN']
    if warnings:
        triage_alerts.append(dict(kind='unknown_warnings', clusters=warnings))
    if logs['missingLogs']:
        triage_alerts.append(dict(kind='missing_logs', details=logs['missingLogs']))
    notable_findings = [item for item in ui['findings'] if item.get('severity') in ('warn', 'error')]
    if notable_findings:
        triage_alerts.append(dict(kind='findings', items=notable_findings))
    if outcomes['review']['gaps']:
        triage_alerts.append(dict(kind='coverage_gaps', items=outcomes['review']['gaps']))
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
    if 'copies' in logs:
        log_summary['copies'] = logs['copies']

    return dict(
        runDir=str(run_dir.resolve()),
        outcomes=outcomes,
        logs=log_summary,
        ui=ui,
        triageAlerts=triage_alerts,
    )


def _windows(rows: list[dict]) -> str:
    return ', '.join(f'{row["file"]}:{row["byteOffset"]}+{row["byteLength"]}' for row in rows)


def format_markdown(digest: dict) -> str:
    outcomes = digest['outcomes']
    logs = digest['logs']
    ui = digest['ui']
    review = outcomes['review']
    lines = [
        f'# 探针运行摘要：{outcomes["runId"]}',
        '',
        f'- 主记录：`{outcomes["primaryFile"] or "缺失"}` · 状态：`{outcomes["status"]}` · 退出码：`{outcomes["exitCode"]}` · 可验收：`{outcomes["acceptable"]}`',
        '',
        '## 1. 实机输入与机械检查',
        f'- 执行：`{outcomes["execution"]}` · 机械检查：`{outcomes["mechanical"]}` · 当前完整性：`{review["integrity"]}` · 复核：`{review["status"]}`',
        f'- 构建（会话 / SHA-256）：`{review["binding"]["build"]}`',
    ]
    if outcomes['primaryStatus']:
        lines.append(f'- 首发判定：`{outcomes["primaryStatus"]}` {outcomes["primaryFailure"] or ""}')
    if review['reviewer']:
        lines.append(f'- 复核者：{review["reviewer"]}')
    for decision in (*review['items'], *review['childReviews']):
        if 'scenario' in decision:
            lines.append(f'- 子场景 `{decision["scenario"]}` · 复核者：{decision["reviewer"]}')
        refs = ', '.join(decision['evidence'])
        lines.append(f'  - `{decision["id"]}` **{decision["status"]}** {decision["reason"]} · 证据：`{refs}`')
        if decision['attribution']:
            lines.append(f'    - 归因：{decision["attribution"]}')
        if 'observed' in decision:
            lines.append(f'    - 输入：{decision["input"]} · 所见：{decision["observed"]}')
            lines.append(f'    - 预期：{decision["expected"]} · 差异：{decision["difference"]}')
        for note in decision['unexpected']:
            lines.append(f'    - 意外现象：{note}')
        if decision['next']:
            lines.append(f'    - 补证：{decision["next"]}')
    for item in outcomes['items']:
        scope = '/'.join(filter(None, dict.fromkeys((item['session'], item['name'], item['language']))))
        line = f'- `{scope}`: **{item["status"]}** · {item["execution"]} / {item["mechanical"]}'
        if item.get('executed') is False:
            line += ' (未执行)'
        if item.get('message'):
            line += f' — {item["message"]}'
        lines.append(line)
        if item.get('reportError'):
            lines.append(f'  - 报告发布失败：{item["reportError"]}')
        if item.get('framePolicy') == 'text-only':
            lines.append('  - 仅采集 Tooltip 文本，未审画面。')
        if 'worldGroup' in item:
            lines.append(f'  - 同档组 `{item["worldGroup"]}` · {item["worldReason"]}')
        if 'scenarioLogs' in item:
            lines.append(f'  - 场景日志：{_windows(item["scenarioLogs"])}')
        for action in item['actions']:
            lines.append(f'  - 动作 `{json.dumps(action, ensure_ascii=False)}`')
        for step in item['steps']:
            lines.append(f'  - `{step["id"]}` {step["label"]} · {step["purpose"]}')
            for field, label in (('observations', '检查与断言'), ('frames', '原图')):
                if step[field]:
                    lines.append(f'    - {label}：{", ".join(step[field])}')
            if 'inputAction' in step:
                lines.append(f'    - 投递 `{step.get("dispatch")}` · 接收 `{step.get("receipt")}`')
            if 'afterCapture' in step:
                lines.append(f'    - 截图后读回：`{json.dumps(step["afterCapture"], ensure_ascii=False)}`')
            rpc = dict.fromkeys(row['file'] for row in step['rpc'])
            if rpc:
                lines.append(f'    - RPC：{", ".join(rpc)}')
            if step['logs']:
                lines.append(f'    - 日志：{_windows(step["logs"])}')
        for ref, row in observations(item):
            lines.append(f'  - `{ref}` [{row["status"]}] {row.get("reason", "")} '
                         f'预期 `{row.get("expected")!r}` · 实测 `{row.get("actual")!r}`')
            for field, label in (('observation', '实际读回'), ('sample', '样本输出')):
                if field in row:
                    lines.append(f'    - {label}：`{json.dumps(row[field], ensure_ascii=False)}`')

    lines.extend(['', '## 2. 日志异常'])
    for source in logs['scannedFiles']:
        pid = f' PID {source["pid"]}' if source['pid'] else ''
        lines.append(f'- {source["side"]}{pid} / {source["kind"]} `{source["file"]}`')
    for path in logs['rpc']['files']:
        lines.append(f'- RPC `{path}`')
    for path in logs['shutdownJstacks']:
        lines.append(f'- 停机线程栈 `{path}`')
    for copy, original in logs.get('copies', {}).items():
        lines.append(f'- 同档副本 `{copy}` → `{original}`')
    for session in outcomes['sessions']:
        if 'plan' in session:
            lines.append(f'- 场景计划 `{session["plan"]}`')
        for error in session['cleanupErrors']:
            if error not in outcomes['cleanupErrors']:
                lines.append(f'- 会话 `{session["name"]}` 清理失败：{error}')
        for row in session['tailLogs']:
            lines.append(f'- 尾段 PID {row["pid"]} `{row["file"]}:{row["byteOffset"]}+{row["byteLength"]}`')
        for event in session['sessionNotifications']:
            lines.append(f'- 会话通知：`{json.dumps(event, ensure_ascii=False)}`')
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

    lines.extend(['', '## 3. 玩家界面'])
    if ui['screenshots']:
        for shot in ui['screenshots']:
            size = f'{shot["width"]}x{shot["height"]}' if shot.get('width') and shot.get('height') else ''
            tags = ' · '.join(filter(None, (shot['case'], shot['language'], shot['source'], shot['purpose'],
                                             shot.get('screen'), shot.get('stepId'), shot.get('sampleId'), size)))
            lines.append(f'- `{shot["relative"]}` ({tags})' + ('' if shot['available'] else ' **缺少原图**'))
    else:
        lines.append('- 无截图产物。')
    for finding in ui['findings']:
        lines.append(f'- **[{str(finding.get("severity", "info")).upper()}]** `{finding.get("case")}/{finding.get("id")}`: {finding.get("message", "")}')

    lines.extend(['', '## 4. 缺口与隐性告警'])
    for gap in review['gaps']:
        lines.append(f'- {gap}')
    for error in outcomes['cleanupErrors']:
        lines.append(f'- 清理失败：{error}')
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
    run = RunEvidence.open(run_dir)
    if args.step:
        print(json.dumps(run.step(args.step), ensure_ascii=False, indent=2))
        return 0
    if args.cluster:
        logs = run.logs
        pool = [*logs['unknownIssues'], *logs['expectedFixtureWarnings'], *logs['knownEnvNoise']]
        cluster = next((item for item in pool if item['clusterId'] == args.cluster), None)
        if cluster is None:
            print(f'未找到聚类 ID: {args.cluster}', file=sys.stderr)
            return 2
        if args.occurrence in ('first', 'last'):
            loc = cluster[args.occurrence]
        else:
            occurrence = int(args.occurrence)
            if not 1 <= occurrence <= len(cluster['locations']):
                raise ValueError(f'聚类出现序号越界: {occurrence}')
            loc = cluster['locations'][occurrence - 1]
        sliced = read_byte_slice(run_dir, loc['file'], loc['byteOffset'], loc['byteLength'],
                                 context_bytes=args.context_bytes)
        print(json.dumps(dict(cluster=cluster, slice=sliced), ensure_ascii=False, indent=2))
        return 0

    if args.rpc_id is not None:
        rpc_info = run.logs['rpc']
        paths = rpc_info['files']
        if args.file:
            original = run.logs.get('copies', {}).get(args.file, args.file)
            paths = [args.file] if original in paths else []
        matches = []
        for rel in paths:
            path = run_dir / evidence_path(run_dir, '', rel)
            with path.open('r', encoding='utf-8', errors='replace') as stream:
                for line_no, raw in enumerate(stream, start=1):
                    if not raw.strip():
                        continue
                    try:
                        decoded = decode_rpc_line(raw)
                    except ValueError:
                        continue  # 损坏行在 RPC 错误索引中按字节定位，继续寻找后续有效回执。
                    if str(decoded.get('id')) == str(args.rpc_id) or decoded.get('actionId') == args.rpc_id:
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

    p_sum = sub.add_parser('summary', help='输出运行目录的实机证据索引')
    p_sum.add_argument('run_dir', type=Path, help='探针运行目录')
    p_sum.add_argument('--format', choices=('md', 'json'), default='md')
    p_sum.add_argument('--include-noise', action='store_true', help='同时展开已知环境噪音聚类')

    p_tri = sub.add_parser('triage', help='快筛假绿灯与隐性异常（发现告警返回 1，无告警返回 0）')
    p_tri.add_argument('run_dir', type=Path, help='探针运行目录')

    p_refresh = sub.add_parser('refresh', help='按当前证据重绘 HTML，保留机器记录和 JUnit')
    p_refresh.add_argument('run_dir', type=Path, help='探针运行目录')

    p_review = sub.add_parser('review', help='导出复核模板或按模板写回判断并刷新 HTML')
    p_review.add_argument('run_dir', type=Path, help='探针运行目录')
    p_review.add_argument('--input', type=Path, help='填写完毕的 JSON 复核表，省略时输出模板')

    p_slc = sub.add_parser('slice', help='按步骤、聚类 ID、字节偏移或 RPC ID 拉取原文')
    p_slc.add_argument('--step', help='步骤 ID，显示回执、前后状态与分端原文位置')
    p_slc.add_argument('run_dir', type=Path, help='探针运行目录')
    p_slc.add_argument('--cluster', help='异常聚类 ID')
    p_slc.add_argument('--occurrence', default='first', help='first、last 或从 1 开始的聚类出现序号')
    p_slc.add_argument('--file', help='相对运行目录的文件路径')
    p_slc.add_argument('--byte-offset', type=int, help='起始字节偏移')
    p_slc.add_argument('--bytes', type=int, default=512, help='目标字节长度')
    p_slc.add_argument('--context-bytes', type=int, default=256, help='前后扩展上下文字节数')
    p_slc.add_argument('--rpc-id', help='按 RPC 序号或 actionId 解包对应 JSONL 行')

    args = parser.parse_args(argv)
    if not args.run_dir.is_dir():
        print(f'运行目录不存在: {args.run_dir}', file=sys.stderr)
        return 2
    try:
        if args.command == 'summary':
            return cmd_summary(args)
        if args.command == 'triage':
            return cmd_triage(args)
        if args.command == 'refresh':
            run = RunEvidence.open(args.run_dir)
            if not run.filename:
                raise ValueError('缺少运行主记录')
            render_html(run, review_state(run))
            print(run.directory / 'index.html')
            return 0
        if args.command == 'review':
            draft = json.loads(args.input.read_text(encoding='utf-8-sig')) if args.input else None
            print(json.dumps(review_run(args.run_dir, draft), ensure_ascii=False, indent=2))
            return 0
        return cmd_slice(args)
    except (OSError, ValueError) as error:
        print(f'{args.command}: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
