"""统一的分端进程日志、RPC JSONL 与崩溃产物单遍顺序扫描器。"""
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re
from typing import Any


# 匹配 NeoForge / Fabric / Log4j 常见日志头，统一提取线程、级别、Logger 与正文。
_LOG_LINE = re.compile(
    r'^(?:\[[^\]]+\]\s+)?'
    r'\[(?P<thread>[^/\]]+)/(?P<level>TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\]\s*'
    r'(?:\[(?P<neo_logger>[^\]]*)\]|\((?P<fab_logger>[^)]*)\))?:?\s*'
    r'(?P<message>.*)$'
)
_STATUS_WARN = re.compile(r'^(?P<level>WARN|ERROR)\s+(?P<logger>StatusConsoleListener)\s+(?P<message>.*)$')
_STACK_CONT = re.compile(r'^(?:\s+at\s+|\s*\.\.\.\s+\d+\s+more|Caused by:|Suppressed:|\t)')
_EXCEPTION_LINE = re.compile(r'^[a-zA-Z0-9_.$]+(?:Exception|Error)(?::\s*.*)?$')

# 阶段与代次切换锚点，避免将跨重载代次或跨重启的日志串接到同一动作窗口。
_READY_MARKER = re.compile(r'Done \([\d.]+s\)! For help, type "help"')
_RELOAD_MARKER = re.compile(r'(?:^|: )Reloading(?:!$| ResourceManager:)')
_CATALOG_GEN = re.compile(r'Server catalog published:\s+generation=(\d+)')
_STOPPING_MARKER = re.compile(r'Stopping the server|Minecraft\]: Stopping!')

# 统一收编的协议线缆日志正则（包含 rejected 事件）。
WIRE_LINE = re.compile(r'\[usb-journal-wire\] (request|fragment|cancel|measurement|rejected) (.+)')
WIRE_KV = re.compile(r'(\w+)=(\S+)')
TICKS_BEHIND = re.compile(r'Running (\d+)ms or (\d+) ticks behind')

# 已知环境基线噪音（可折叠但不删除，完整保留字节区间供复核）。
_KNOWN_ENV_NOISE: tuple[tuple[str, re.Pattern[str]], ...] = (
    ('log4j_terminal', re.compile(r'Advanced terminal features are not available in this environment')),
    ('mixin_refmap', re.compile(r"Reference map '[^']+' for [^\s]+ could not be read")),
    ('oshi_perfmon', re.compile(r'Invalid registry value type detected for PerfOS counters')),
    ('vanilla_command_ambiguity', re.compile(r'Ambiguity between arguments \[')),
    ('vanilla_assets_schema', re.compile(r"Assets URL 'union:/.*' uses unexpected schema")),
    ('offline_mode', re.compile(r'SERVER IS RUNNING IN OFFLINE/INSECURE MODE|while this makes the game possible|To change this, set "online-mode"|The server will make no attempt to authenticate', re.IGNORECASE)),
    ('autojs_no_token', re.compile(r'No token configured: anything that can open 127\.0\.0\.1:\d+ can run JavaScript')),
    ('vanilla_goat_horn_sound', re.compile(r'Missing sound for event: minecraft:(?:item\.goat_horn|entity\.goat\.screaming)')),
    ('shader_optional_uniform', re.compile(r'Shader [^\s]+ could not find (?:sampler|uniform) named ')),
    ('optional_compat_mixin', re.compile(r'ClassNotFoundException: .*(?:lithium|sophisticatedbackpacks|sodium)', re.IGNORECASE)),
    ('fabric_dev_tag_warning', re.compile(r'Dev warning - Untranslated Item Tags detected|TranslationConventionLogWarnings')),
    ('yggdrasil_offline_timeout', re.compile(r'Failed to request yggdrasil public key|Ignoring chat session from .+ due to missing Services public key')),
)

_CONDITION_PATH = 'usb_loot_probe:unsuspiciousblock/loot_condition_descriptions/'
_OVERLAY_WARNINGS = {
    f'[unsuspiciousblock] Failed to read declaration {_CONDITION_PATH}bad_version.json: Unsupported schema_version',
    f'[unsuspiciousblock] conflicting declarations [{_CONDITION_PATH}conflict_a.json, '
    f'{_CONDITION_PATH}conflict_b.json] for usb_loot_probe:compat_invalid',
}
_DRIFT_WARNING = '[unsuspiciousblock] Loot node contract function usb_loot_probe:drift: MissingField'

_NUMBER_NORM = re.compile(r'\b\d+(?:\.\d+)?\b')
_UUID_NORM = re.compile(r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}')
_HEX_NORM = re.compile(r'0x[0-9a-fA-F]+')
_SLOW_RPC_MS = 1500.0


@dataclass(frozen=True, slots=True)
class _LogSource:
    side: str
    path: Path
    kind: str
    pid: int | None = None
    scenario: str | None = None
    packages: frozenset[str] = frozenset()


def _classify_entry(source: _LogSource, phase: str, level: str, logger: str, message: str) -> tuple[str, str]:
    if level != 'WARN':
        return 'unknown_issue', 'unclassified'
    if source.side == 'server' and source.kind == 'stdout' and logger.removesuffix('/') == 'unsuspiciousblock':
        # 条件夹具首次重载启用覆盖包；恢复阶段已撤掉无效声明。
        if (source.scenario == 'condition-compat' and 'file/condition-compat' in source.packages
                and phase == 'reload#1' and message in _OVERLAY_WARNINGS):
            return 'expected_fixture', 'compat_fixture_expected'
        if (source.scenario in ('evolution', 'evolution-ui') and 'file/evolution' in source.packages
                and phase in ('startup', 'ready') and message == _DRIFT_WARNING):
            return 'expected_fixture', 'drift_contract_fixture'

    combined = f'{logger} {message}'.strip()
    for rule_id, pattern in _KNOWN_ENV_NOISE:
        if pattern.search(combined):
            return 'known_env_noise', rule_id
    return 'unknown_issue', 'unclassified'


def _fingerprint(side: str, level: str, logger: str, message: str, rule: str) -> str:
    normalized = _UUID_NORM.sub('<uuid>', message)
    normalized = _HEX_NORM.sub('<hex>', normalized)
    normalized = _NUMBER_NORM.sub('<num>', normalized)
    normalized = re.sub(r'\s+', ' ', normalized).strip()[:200]
    raw = f'{side}|{level}|{logger}|{rule}|{normalized}'
    return hashlib.sha1(raw.encode('utf-8')).hexdigest()[:10]


def _side_from_name(rel_path: str) -> str:
    lower = rel_path.casefold()
    name = Path(lower).name
    if name.startswith('client') or '/client/' in lower:
        return 'client'
    if name.startswith('server') or '/server/' in lower:
        return 'server'
    return 'runner'


def _discover_log_sources(directory: Path, bases: list[Path]) -> tuple[list[_LogSource], list[str]]:
    """发现去重后的待扫日志源，同时报告 manifest 声明但磁盘缺失的日志。"""
    search_roots = list(dict.fromkeys([directory, *(base for base in bases if base.is_dir())]))
    discovered: list[_LogSource] = []
    seen_paths: set[Path] = set()
    missing_logs: list[str] = []

    for base in search_roots:
        has_side_process_log = set()
        manifest_path = base / 'manifest.json'
        if manifest_path.resolve().is_relative_to(base.resolve()) and manifest_path.is_file():
            try:
                manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
                if not isinstance(manifest, dict):
                    raise ValueError('清单需要 JSON 对象')
            except (OSError, ValueError) as error:
                missing_logs.append(f'{manifest_path.relative_to(directory).as_posix()} (清单读取失败: {error})')
                manifest = {}
            inputs = manifest.get('scenarioInputs', {})
            packages = frozenset(pack['id'] for pack in inputs.get('startupPackages', ()))
            for proc in manifest.get('processes', ()):
                if not isinstance(proc, dict):
                    continue
                side = proc.get('side', 'server')
                if side in manifest.get('needs', {}).get('autojs', ()) and proc.get('pid'):
                    trace = base / f'{side}-rpc-{proc["pid"]}.jsonl'
                    if trace.parent != base or not trace.resolve().is_relative_to(base.resolve()):
                        missing_logs.append(f'{manifest_path.name}: RPC 轨迹路径越界')
                    elif not trace.is_file() or trace.stat().st_size == 0:
                        missing_logs.append(f'{trace.relative_to(directory).as_posix()} (缺少 RPC 轨迹)')
                for key in ('log', 'errLog'):
                    filename = proc.get(key)
                    if not filename:
                        continue
                    candidate = base / filename
                    if (not Path(filename).anchor and '..' not in Path(filename).parts
                            and candidate.resolve().is_relative_to(base.resolve()) and candidate.is_file()):
                        resolved = candidate.resolve()
                        if resolved not in seen_paths:
                            seen_paths.add(resolved)
                            kind = 'stderr' if key == 'errLog' else 'stdout'
                            discovered.append(_LogSource(side, candidate, kind, proc.get('pid'), inputs.get('id'), packages))
                            if kind == 'stdout':
                                has_side_process_log.add(side)
                    else:
                        rel = candidate.relative_to(directory).as_posix() if candidate.is_relative_to(directory) else str(candidate)
                        missing_logs.append(f'{rel} (manifest 登记但文件不存在或越界)')

        # 补充发现未被 manifest 覆盖的进程日志与 Fabric server.log。
        for pattern, kind in (('*-process-*.log', 'stdout'), ('*-process-*.err.log', 'stderr'), ('server.log', 'stdout')):
            for candidate in sorted(base.glob(pattern)):
                if not candidate.resolve().is_relative_to(base.resolve()) or not candidate.is_file():
                    continue
                if kind == 'stdout' and candidate.name.endswith('.err.log'):
                    continue
                resolved = candidate.resolve()
                side = _side_from_name(candidate.name)
                if kind == 'stdout':
                    has_side_process_log.add(side)
                if resolved not in seen_paths:
                    seen_paths.add(resolved)
                    discovered.append(_LogSource(side, candidate, kind))

        # 仅在该端没有顶层进程日志时才回退扫描 {side}/logs/latest.log，避免同内容双倍计数。
        for side in ('server', 'client'):
            if side in has_side_process_log:
                continue
            latest = base / side / 'logs/latest.log'
            if latest.resolve().is_relative_to(base.resolve()) and latest.is_file() and latest.resolve() not in seen_paths:
                seen_paths.add(latest.resolve())
                discovered.append(_LogSource(side, latest, 'latest'))

    return discovered, missing_logs


def _scan_single_log(
    directory: Path,
    source: _LogSource,
    clusters: dict[str, dict[str, Any]],
    ticks_behind: list[dict[str, Any]],
) -> dict[str, Any]:
    side, path, kind = source.side, source.path, source.kind
    rel = path.relative_to(directory).as_posix()
    phase = 'process' if kind == 'stderr' else 'startup'
    reload_index = 0
    generation: int | None = None
    seen_phases = [phase]
    active_entry: dict[str, Any] | None = None

    def flush_active():
        nonlocal active_entry
        if active_entry is None:
            return
        entry = active_entry
        active_entry = None
        loc = entry['location']
        cid = entry['clusterId']
        if cid not in clusters:
            clusters[cid] = dict(
                clusterId=cid, side=side, severity=entry['severity'], logger=entry['logger'],
                classification=entry['classification'], rule=entry['rule'], sample=entry['sample'],
                count=0, phases=[], first=loc, locations=[],
            )
        cluster = clusters[cid]
        cluster['locations'].append(loc)
        cluster['count'] += 1
        cluster['last'] = loc
        if loc['phase'] not in cluster['phases']:
            cluster['phases'].append(loc['phase'])

    offset = 0
    with path.open('rb') as stream:
        for line_no, raw_line in enumerate(stream, start=1):
            line_len = len(raw_line)
            line_offset = offset
            offset += line_len
            text = raw_line.decode('utf-8', errors='replace').rstrip('\r\n')

            if _READY_MARKER.search(text):
                phase = 'ready'
            elif _RELOAD_MARKER.search(text) and (side != 'server' or phase == 'ready'):
                # 同一次重载可能连续输出命令回执与 ResourceManager 的数据包列表。
                reload_index += 1
                phase = f'reload#{reload_index}'
                generation = None
            elif _STOPPING_MARKER.search(text):
                phase = 'shutdown'
            if (gen_match := _CATALOG_GEN.search(text)) is not None:
                generation = int(gen_match.group(1))
                if phase.startswith('reload#'):
                    phase = 'ready'
            if phase not in seen_phases:
                seen_phases.append(phase)
            if (behind := TICKS_BEHIND.search(text)) is not None:
                ticks_behind.append(dict(
                    file=rel, line=line_no, byteOffset=line_offset, byteLength=line_len,
                    ms=int(behind.group(1)), ticks=int(behind.group(2)), phase=phase,
                ))

            matched = _LOG_LINE.match(text) or _STATUS_WARN.match(text)
            if matched is None and active_entry and (_STACK_CONT.match(text) or _EXCEPTION_LINE.match(text)):
                active_entry['location']['lineEnd'] = line_no
                active_entry['location']['byteLength'] += line_len
                if len(active_entry['sample']) < 600:
                    active_entry['sample'] = (active_entry['sample'] + '\n' + text)[:600]
                continue

            flush_active()
            if kind == 'stderr':
                level, logger, message = 'ERROR', 'stderr', text or 'stderr'
                classification, rule = 'unknown_issue', 'non_empty_stderr'
            elif matched:
                level = matched['level']
                if level not in ('WARN', 'ERROR', 'FATAL'):
                    continue
                fields = matched.groupdict()
                logger = (fields.get('neo_logger') or fields.get('fab_logger') or fields.get('logger') or '').strip()
                message = matched['message'].strip()
                classification, rule = _classify_entry(source, phase, level, logger, message)
            elif _EXCEPTION_LINE.match(text):
                level, logger, message = 'ERROR', 'exception', text
                classification, rule = 'unknown_issue', 'unclassified'
            else:
                continue

            active_entry = dict(
                clusterId=_fingerprint(side, level, logger, message, rule),
                severity='WARN' if level == 'WARN' else 'ERROR', logger=logger,
                classification=classification, rule=rule, sample=(text or message)[:400],
                location=dict(file=rel, kind=kind, side=side, pid=source.pid, scenario=source.scenario,
                              lineStart=line_no, lineEnd=line_no, byteOffset=line_offset, byteLength=line_len,
                              phase=phase, generation=generation),
            )

    flush_active()
    info = dict(file=rel, side=side, pid=source.pid, kind=kind, bytes=offset, phases=seen_phases, lastGeneration=generation)
    if kind == 'stderr':
        info['nonEmptyStderr'] = offset > 0
    return info


def decode_rpc_line(raw_line: str) -> dict[str, Any]:
    """保留原始响应；HTTP 成功时仍检查 JSON-RPC、MCP 和 AutoJS 的错误回执。"""
    entry = json.loads(raw_line)
    if not isinstance(entry, dict):
        raise ValueError('RPC 轨迹需要 JSON 对象')
    if not entry.get('body'):
        if not entry.get('error'):
            entry['protocolError'] = 'JSON-RPC 响应为空'
        return entry

    try:
        envelope = json.loads(entry['body'])
        entry['decodedEnvelope'] = envelope
        if not isinstance(envelope, dict):
            raise ValueError('JSON-RPC 响应需要对象')
        if 'error' in envelope:
            raise ValueError(f"JSON-RPC: {envelope['error']}")
        if envelope.get('jsonrpc') != '2.0' or envelope.get('id') != entry.get('id'):
            raise ValueError('JSON-RPC 版本或序号不匹配')
        result = envelope['result']
        if entry.get('method') != 'tools/call':
            return entry
        if not isinstance(result, dict) or result.get('isError'):
            raise ValueError(f'MCP: {result}')
        content = result['content']
        if not isinstance(content, list) or len(content) != 1 or content[0]['type'] != 'text':
            raise ValueError('MCP 响应需要单个 text')
        inner = json.loads(content[0]['text'])
        entry['decodedTool'] = inner
        if not isinstance(inner, dict) or inner.get('ok') is False:
            raise ValueError(f'AutoJS: {inner}')
        if entry.get('tool') == 'eval_js':
            if inner.get('ok') is not True:
                raise ValueError(f'AutoJS: {inner}')
            if 'scriptChars' not in entry:
                value = json.loads(inner['value'])
                entry['decodedValue'] = value
                if (entry.get('actionId') and entry['purpose'] != 'observation'
                        and (not isinstance(value, dict) or value.get('state') != 'done')):
                    raise ValueError(f'动作未完成: {value}')
    except (ValueError, KeyError, TypeError, IndexError) as error:
        entry['protocolError'] = str(error)[:400]
    return entry


def scan_rpc_files(directory: Path, bases: list[Path]) -> dict[str, Any]:
    """顺序扫描全部 *-rpc-*.jsonl，仅保留错误、慢调用与精简统计，避免整份 JSONL 撑爆上下文。"""
    search_roots = list(dict.fromkeys([directory, *(base for base in bases if base.is_dir())]))
    files: list[Path] = []
    seen: set[Path] = set()
    for base in search_roots:
        for candidate in sorted(base.glob('*-rpc-*.jsonl')):
            resolved = candidate.resolve()
            if resolved.is_relative_to(base.resolve()) and candidate.is_file() and resolved not in seen:
                seen.add(resolved)
                files.append(candidate)

    total_calls = 0
    errors: list[dict[str, Any]] = []
    slow_calls: list[dict[str, Any]] = []
    for path in files:
        rel = path.relative_to(directory).as_posix()
        offset = 0
        with path.open('rb') as stream:
            for line_no, raw_line in enumerate(stream, start=1):
                line_len = len(raw_line)
                line_offset = offset
                offset += line_len
                text = raw_line.decode('utf-8', errors='replace').strip()
                if not text:
                    continue
                total_calls += 1
                try:
                    row = decode_rpc_line(text)
                    status = row.get('status')
                    if status is not None and not isinstance(status, int):
                        raise ValueError('HTTP 状态码需要整数')
                    elapsed = float(row.get('elapsedMs', 0) or 0)
                except (ValueError, TypeError) as err:
                    errors.append(dict(file=rel, line=line_no, byteOffset=line_offset, byteLength=line_len,
                                       error=f'RPC 轨迹解析失败: {err}'))
                    continue
                is_startup_retry = row.get('method') == 'initialize' and (status == 502 or '10061' in str(row.get('error', '')))
                error = row.get('error') or row.get('protocolError')
                if status is not None and status >= 400:
                    error = f'HTTP {status}: {error or str(row.get("body", ""))[:400]}'
                if (not error or is_startup_retry) and elapsed < _SLOW_RPC_MS:
                    continue
                location = dict(
                    file=rel, line=line_no, byteOffset=line_offset, byteLength=line_len,
                    stepId=row.get('stepId'), pid=row.get('pid'), scriptGeneration=row.get('scriptGeneration'),
                    id=row.get('id'), side=row.get('side'), method=row.get('method'),
                    actionId=row.get('actionId'), exprPreview=row.get('exprPreview'), elapsedMs=elapsed,
                )
                if error and not is_startup_retry:
                    errors.append(dict(location, status=status, error=error))
                if elapsed >= _SLOW_RPC_MS:
                    slow_calls.append(dict(location, responseBytes=row.get('responseBytes')))
    return dict(
        files=[path.relative_to(directory).as_posix() for path in files],
        totalCalls=total_calls,
        errors=errors,
        slowCalls=slow_calls,
    )


def scan_run_logs(directory: Path, bases: list[Path] | None = None) -> dict[str, Any]:
    """对运行目录执行一次顺序日志与崩溃产物扫描，返回结构化异常聚类与字节偏移索引。"""
    resolved_bases = list(bases or ())
    sources, missing_logs = _discover_log_sources(directory, resolved_bases)
    clusters: dict[str, dict[str, Any]] = {}
    ticks_behind: list[dict[str, Any]] = []
    scanned_files: list[dict[str, Any]] = []

    for source in sources:
        scanned_files.append(_scan_single_log(directory, source, clusters, ticks_behind))

    crashes: list[str] = []
    jstack_files: list[str] = []
    search_roots = list(dict.fromkeys([directory, *(base for base in resolved_bases if base.is_dir())]))
    for base in search_roots:
        for side in ('server', 'client'):
            crash_dir = base / side / 'crash-reports'
            if crash_dir.resolve().is_relative_to(base.resolve()) and crash_dir.is_dir():
                for crash in sorted(crash_dir.glob('crash-*.txt')):
                    if not crash.resolve().is_relative_to(base.resolve()) or not crash.is_file():
                        continue
                    rel = crash.relative_to(directory).as_posix()
                    if rel not in crashes:
                        crashes.append(rel)
        for jstack in sorted(base.glob('server-shutdown-jstack*.txt')):
            if not jstack.resolve().is_relative_to(base.resolve()) or not jstack.is_file():
                continue
            rel = jstack.relative_to(directory).as_posix()
            if rel not in jstack_files:
                jstack_files.append(rel)

    ordered = sorted(
        clusters.values(),
        key=lambda item: (
            0 if item['classification'] == 'unknown_issue' else 1 if item['classification'] == 'expected_fixture' else 2,
            0 if item['severity'] == 'ERROR' else 1,
            -item['count'],
            item['clusterId'],
        ),
    )
    unknown_issues = [item for item in ordered if item['classification'] == 'unknown_issue']
    expected_fixture = [item for item in ordered if item['classification'] == 'expected_fixture']
    known_noise = [item for item in ordered if item['classification'] == 'known_env_noise']
    rpc = scan_rpc_files(directory, resolved_bases)

    return dict(
        scannedFiles=scanned_files,
        missingLogs=missing_logs,
        crashes=crashes,
        shutdownJstacks=jstack_files,
        ticksBehind=ticks_behind,
        unknownIssues=unknown_issues,
        expectedFixtureWarnings=expected_fixture,
        knownEnvNoise=known_noise,
        rpc=rpc,
    )


def read_byte_slice(directory: Path, relative_path: str, byte_offset: int, byte_length: int, *, context_bytes: int = 512) -> dict[str, Any]:
    """安全读取运行目录内指定文件的字节切片，支持上下文窗口扩展。"""
    root = directory.resolve()
    target = (root / relative_path).resolve()
    if not target.is_relative_to(root) or not target.is_file():
        raise FileNotFoundError(f'切片目标不存在或越界: {relative_path}')
    size = target.stat().st_size
    start = max(0, byte_offset - context_bytes)
    end = min(size, byte_offset + max(1, byte_length) + context_bytes)
    with target.open('rb') as stream:
        stream.seek(start)
        raw = stream.read(end - start)
    return dict(
        file=relative_path,
        requestedOffset=byte_offset,
        requestedLength=byte_length,
        sliceStart=start,
        sliceEnd=end,
        fileBytes=size,
        text=raw.decode('utf-8', errors='replace'),
    )


def parse_wire_transfers(log_path: Path, kind: str, table: str | None = None) -> list[dict[str, Any]]:
    """共享的 [usb-journal-wire] 日志解析器，完整保留 request/fragment/cancel/measurement/rejected 事件。"""
    rows = []
    for line in log_path.read_text(encoding='utf-8', errors='replace').splitlines():
        if (match := WIRE_LINE.search(line)) is None:
            continue
        row = dict(WIRE_KV.findall(match[2]))
        row['event'] = match[1]
        rows.append(row)
    requests = [
        row for row in rows
        if row['event'] == 'request' and row.get('kind') == kind and (table is None or row.get('table') == table)
    ]
    return [
        dict(
            request,
            fragments=[
                row for row in rows
                if row['event'] == 'fragment' and row.get('kind') == kind and row.get('ticket') == request['ticket']
            ],
            rejections=[
                row for row in rows
                if row['event'] == 'rejected' and row.get('ticket') == request['ticket']
            ],
        )
        for request in requests
    ]
