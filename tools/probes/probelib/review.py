"""以冻结的机器记录、构建及原始文件为准，独立判定当前证据和业务复核。"""
import hashlib
import json

from .autojs import is_js_integer
from .evidence import RunEvidence, evidence_path, log_files, observations, publication_error
from .log_scanner import decode_rpc_line


def machine_state(case: dict) -> tuple[str, str]:
    status = case['status']
    if status in ('pending', 'unpublished'):
        return 'error', 'missing'
    if status == 'skipped' or (case.get('executed') is False and status != 'error'):
        return 'skipped', 'missing'
    execution = 'error' if status == 'error' or case.get('cleanupErrors') else 'completed'
    observed = case.get('primaryStatus', status)
    results = [*case['checks'], *case['assertions']]
    if observed == 'fail' or any(item['status'] == 'fail' for item in results):
        return execution, 'mismatched'
    missing = set(case.get('requiredChecks', ())) - {item['id'] for item in case['checks']}
    if (observed not in ('pass', 'sampled') or missing or case.get('coverageGaps') or case.get('evidenceGaps')
            or any(item['status'] != 'pass' for item in results)):
        return execution, 'missing'
    return execution, 'matched'


def _item(identifier, evidence, **fields):
    return dict(id=identifier, status='pending', reason='', evidence=evidence, unexpected=[], next='',
                attribution='', **fields)


def _review_targets(run: RunEvidence):
    for number, case in enumerate(run.cases, 1):
        ref = f'{case["session"] or number}/{case["name"]}'
        if not case['checks'] and not case['assertions']:
            yield _item(ref, [ref])
        for key, observation in observations(case):
            identifier = f'{ref}/{key}'
            refs = [identifier, *observation.get('actionIds', ()), *observation['evidence']]
            if 'stepId' in observation:
                refs.append(observation['stepId'])
            yield _item(identifier, refs)
        for index, finding in enumerate(case['findings'], 1):
            if finding['severity'] in ('warn', 'error'):
                yield _item(f'{ref}/finding/{index}', [finding['id']])
    for shot in run.screenshots:
        refs = [shot['relative']]
        refs.extend(shot[key] for key in ('stepId', 'actionId', 'sampleId') if key in shot)
        yield _item(f'{shot["purpose"]}/{shot["relative"]}', refs,
                    input='', observed='', expected='', difference='')
    for cluster in run.logs['unknownIssues']:
        for number, loc in enumerate(cluster['locations'], 1):
            yield _item(f'log/{cluster["clusterId"]}/{number}', [_location(loc)])
    for row in run.logs['rpc']['errors']:
        yield _item(f'rpc/{row["file"]}:{row["line"]}', [_location(row)])


def _location(row: dict) -> str:
    return f'{row["file"]}:{row["byteOffset"]}+{row["byteLength"]}'


def review_template(run: RunEvidence) -> dict:
    review = run.record['review']
    template = dict(binding=review['binding'], reviewer='', items=list(_review_targets(run)))
    if not review['reviewer'] and not review['items']:
        return template
    saved = {key: review[key] for key in template}
    validate_review(saved, template)
    return saved


def validate_review(draft: dict, template: dict) -> None:
    if not isinstance(draft, dict) or draft.keys() != template.keys() or draft['binding'] != template['binding']:
        raise ValueError('复核模板或运行、构建、证据绑定不匹配')
    if not isinstance(draft['reviewer'], str) or not draft['reviewer'].strip():
        raise ValueError('请填写复核者 reviewer')
    if not isinstance(draft['items'], list) or len(draft['items']) != len(template['items']):
        raise ValueError('请保留所有复核项，待处理的项保持 pending')
    for item, target in zip(draft['items'], template['items']):
        if (not isinstance(item, dict) or item.keys() != target.keys() or item['id'] != target['id']
                or item['evidence'] != target['evidence']):
            raise ValueError(f'复核项或证据引用不匹配: {target["id"]}')
        status = item['status']
        if (status not in ('pending', 'accepted', 'rejected', 'inconclusive')
                or not isinstance(item['reason'], str) or not isinstance(item['next'], str)
                or not isinstance(item['unexpected'], list)
                or any(not isinstance(note, str) or not note.strip() for note in item['unexpected'])):
            raise ValueError(f'复核项格式错误: {item["id"]}')
        if status != 'pending' and not item['reason'].strip():
            raise ValueError(f'{item["id"]} 需要理由或异常影响与处置')
        if status == 'inconclusive' and not item['next'].strip():
            raise ValueError(f'{item["id"]} 需要最小补证步骤 next')
        if status in ('rejected', 'inconclusive'):
            if item['attribution'] not in ('probe', 'production', 'environment', 'unknown'):
                raise ValueError(f'{item["id"]} 需要填写归因 attribution')
            if status == 'inconclusive' and item['attribution'] == 'production':
                raise ValueError(f'{item["id"]} 尚缺证据，请保留为未归因')
        elif item['attribution'] != '':
            raise ValueError(f'{item["id"]} 待审或已接受项不填写缺陷归因')
        if 'observed' in target:
            for field in ('input', 'observed', 'expected', 'difference'):
                if not isinstance(item[field], str) or (status in ('accepted', 'rejected') and not item[field].strip()):
                    raise ValueError(f'{item["id"]} 需要逐张填写原图复核字段 {field}')


def _received(step: dict, action: dict) -> bool:
    receipt = step.get('receipt') or {}
    dispatch = step.get('dispatch') or {}
    hands = receipt.get('hands')
    target = receipt.get('target')
    before = step.get('before', {})
    after = step.get('after', {})
    if not (target and hands and receipt.get('key') == 'key.use' and receipt.get('binding')):
        return False
    if not (action['id'] == dispatch.get('actionId') == receipt.get('actionId')
            and action['id'] in step['actions']
            and action.get('status') == 'completed' and action.get('result') == dispatch
            and action.get('side') == 'client'):
        return False
    if not (target == before.get('client', {}).get('target') == before.get('server', {}).get('target')):
        return False
    if not isinstance(hands, list) or any(not isinstance(row, dict) or row.get('target') != target
                                          or not row.get('hand') or not row.get('result') for row in hands):
        return False
    if any(hands[-1][field] != receipt.get(field) for field in ('hand', 'result')):
        return False
    client = (before['client'].get('tick'), dispatch.get('tick'), receipt.get('tick'), after.get('client', {}).get('tick'))
    server = (before['server'].get('player', {}).get('tick'), after.get('server', {}).get('player', {}).get('tick'))
    return (all(is_js_integer(tick) for tick in (*client, *server))
            and client[0] <= client[1] <= client[2] <= client[3] and server[0] <= server[1])


def _rpc_record(run: RunEvidence, step: dict, row: dict) -> dict:
    filename = row['file']
    source = run.logs.get('copies', {}).get(filename, filename)
    if source not in run.logs['rpc']['files'] or filename.split('/')[-1] != f'{row["side"]}-rpc-{row["pid"]}.jsonl':
        raise ValueError(f'RPC 文件与端或 PID 不符: {filename}')
    offset, length = row['byteOffset'], row['byteLength']
    if offset < 0 or length <= 0:
        raise ValueError('RPC 字节区间无效')
    with (run.directory / filename).open('rb') as stream:
        if offset:
            stream.seek(offset - 1)
            if stream.read(1) != b'\n':
                raise ValueError('RPC 偏移不在行首')
        raw = stream.readline()
    if len(raw) != length:
        raise ValueError('RPC 字节长度与原文不符')
    record = decode_rpc_line(raw.decode('utf-8'))
    keys = ('id', 'pid', 'side', 'scriptGeneration', 'actionId', 'purpose')
    if record.get('stepId') != step['id'] or any(record.get(key) != row[key] for key in keys):
        raise ValueError('RPC 身份与原文不符')
    return record


def _verify_input(run: RunEvidence, step: dict, action: dict):
    pid, generation = action['pid'], action['scriptGeneration']
    if not generation or not pid:
        raise ValueError('缺少投递进程或脚本代次')
    processes = {(row['side'], row['pid']) for row in step['rpc']}
    if {side for side, _ in processes} != {'client', 'server'} or len(processes) != 2:
        raise ValueError('输入步骤缺少同一对客户端与服务端的 RPC')
    _verify_windows(run, step['logs'], processes)
    dispatched = received = False
    previous = {}
    generations = {'client': generation}
    snapshots = set()
    for row in step['rpc']:
        rpc = _rpc_record(run, step, row)
        side = row['side']
        if (row['id'] <= previous.get(side, 0) or row['scriptGeneration'] <= 0
                or generations.setdefault(side, row['scriptGeneration']) != row['scriptGeneration']):
            raise ValueError('使用键步骤的 RPC 顺序或脚本代次不符')
        previous[side] = row['id']
        if rpc.get('status') != 200 or rpc.get('protocolError') or rpc.get('error'):
            continue
        value = rpc.get('decodedValue')
        if not isinstance(value, dict):
            continue
        if row['actionId'] != action['id']:
            phase = 'after' if received else 'before'
            if row['purpose'] == 'observation' and value == step[phase][side]:
                snapshots.add((phase, side))
            continue
        if side != 'client' or row['pid'] != pid:
            raise ValueError('投递与接收不属于同一客户端')
        # 超时可以只读查询原动作的投递信封，消费回执必须来自之后的独立观察。
        if value.get('state') == 'done' and value.get('value') == step['dispatch']:
            dispatched = True
        elif dispatched and row['purpose'] == 'observation' and value.get('receipt') == step['receipt']:
            received = True
    if not received:
        raise ValueError('原始 RPC 缺少同一动作的投递或游戏接收回执')
    for phase in ('before', 'after'):
        for side in ('client', 'server'):
            if (phase, side) not in snapshots:
                raise ValueError(f'{phase}/{side} 快照与原始 RPC 不符')


def _verify_windows(run: RunEvidence, windows: list[dict], processes: set[tuple[str, int]]):
    sources = {row['file']: row for row in run.logs['scannedFiles']}
    copies = run.logs.get('copies', {})
    required = {(side, pid, kind) for side, pid in processes for kind in ('stdout', 'stderr')}
    for row in windows:
        source = sources[copies.get(row['file'], row['file'])]
        identity = (row['side'], row['pid'], row['kind'])
        if (identity != (source['side'], source['pid'], source['kind']) or row['byteOffset'] < 0
                or row['byteLength'] < 0 or row['byteOffset'] + row['byteLength'] > source['bytes']):
            raise ValueError(f'进程或日志区间与原文不符: {row["file"]}')
        if identity not in required:
            raise ValueError(f'日志窗口重复或跨进程: {row["file"]}')
        required.remove(identity)
    if required:
        raise ValueError(f'缺少进程日志区间: {sorted(required)}')


def _verify_restart(run: RunEvidence, step: dict, action: dict):
    before, after = step['before'], step['after']
    if (action['status'] != 'completed' or action['pid'] != before['server']
            or any(before[side] == after[side] for side in ('client', 'server'))
            or action['result']['before'] != before['server'] or action['result']['after'] != after['server']):
        raise ValueError('重启前后进程未分离或与动作不符')
    _verify_windows(run, step['logs'], set(before.items()) | set(after.items()))
    installed = set()
    started = set()
    for row in step['rpc']:
        rpc = _rpc_record(run, step, row)
        side = rpc['side']
        if rpc['pid'] == before[side] and side not in started:
            continue
        if rpc['pid'] != after[side]:
            raise ValueError('重启 RPC 进程不符')
        started.add(side)
        if 'scriptChars' in rpc:
            if (side in installed or rpc.get('status') != 200 or rpc.get('protocolError')
                    or rpc.get('tool') != 'eval_js' or rpc.get('error')):
                raise ValueError('首次安装脚本失败或重复')
            installed.add(side)
        if rpc['scriptGeneration'] != int(side in installed):
            raise ValueError('重启 RPC 脚本代次不符')
    if installed != {'client', 'server'}:
        raise ValueError('缺少重启后双端首次脚本安装记录')


def _verify_notifications(run: RunEvidence, step: dict):
    sources = {(row['file'], row['id']): row for row in step['rpc']}
    for notice in step['notifications']:
        row = sources[notice['file'], notice['rpcId']]
        if row['side'] != 'client' or any(row[key] != notice[key] for key in (
                'pid', 'scriptGeneration', 'byteOffset', 'byteLength')):
            raise ValueError('通知与客户端 RPC 归属不符')
        events = _rpc_record(run, step, row)['decodedValue']
        event = {key: value for key, value in notice.items()
                 if key not in ('file', 'pid', 'scriptGeneration', 'byteOffset', 'byteLength', 'rpcId')}
        if event not in events:
            raise ValueError('通知内容与原始 RPC 不符')


def _verify_step(run: RunEvidence, step: dict, actions: dict, restarted: dict) -> dict:
    identifier = step['id']
    if restarted:
        _verify_windows(run, step['logs'], set(restarted.items()))
        for row in step['rpc']:
            if row['pid'] != restarted[row['side']] or row['scriptGeneration'] != 1:
                raise ValueError('重启后步骤使用了错误进程或脚本代次')
            _rpc_record(run, step, row)
    if step['notifications']:
        _verify_notifications(run, step)
    inputs = [action for action in actions.values() if action.get('stepId') == identifier
              and action.get('path') == 'client-use-key']
    if inputs or 'inputAction' in step:
        if len(inputs) != 1 or inputs[0]['id'] != step.get('inputAction') or not _received(step, inputs[0]):
            raise ValueError('缺少与输入、按键及目标对应的游戏接收回执')
        _verify_input(run, step, inputs[0])
    for key in step['actions']:
        action = actions[key]
        if action['stepId'] != identifier:
            raise ValueError(f'动作不属于本步骤: {key}')
        if action.get('channel') == 'process' and action.get('result', {}).get('freshClient'):
            _verify_restart(run, step, action)
            restarted = step['after']
    return restarted


def _step_gaps(step: dict, frames: dict):
    identifier = step['id']
    for name in step['requiredFrames']:
        if frames.get(name) != identifier or name not in step['frames']:
            yield f'{identifier} 缺少必看原图: {name}'
    for gap in step.get('evidenceGaps', ()):
        yield f'{identifier}: {gap}'


def _fingerprint(record: dict, files: dict) -> str:
    machine = {key: val for key, val in record.items() if key not in ('review', 'acceptable')}
    encoded = json.dumps([machine, files], ensure_ascii=False, separators=(',', ':')).encode()
    return hashlib.sha256(encoded).hexdigest()


def _files(run: RunEvidence) -> set[str]:
    files = log_files(run.logs)
    files.update(run.logs.get('copies', ()))
    files.update(shot['relative'] for shot in run.screenshots)
    for session in run.sessions:
        files.add(session['manifest'])
        if 'plan' in session:
            files.add(session['plan'])
        files.update(row['file'] for row in (*session['tailLogs'], *session['sessionNotifications']))
    for case in run.cases:
        files.update(row['file'] for row in case['scenarioLogs'])
        files.update(item['path'] for item in case['artifacts'])
        for _, item in observations(case):
            files.update(item['evidence'])
        for step in case['steps']:
            files.update(row['file'] for row in (*step['rpc'], *step['logs'], *step['notifications']))
    # 主记录本身包含可变的复核区，只绑定机器数据。
    files.discard(run.filename)
    return files


def _evidence(run: RunEvidence):
    logs = run.logs
    gaps = [*run.gaps, *run.projection_errors]
    builds = {}
    for session in run.sessions:
        name = session['name']
        builds[name] = session['build']
        owner = session.get('copyOf', name)
        prefix = f'{owner}/' if owner else ''
        if not any(row['file'].startswith(prefix) and row['kind'] != 'stderr' for row in logs['scannedFiles']):
            gaps.append(f'{prefix}缺少进程日志')
    for case in run.cases:
        name = case['name']
        if case['status'] in ('pending', 'unpublished'):
            gaps.append(f'{name}: 用例未生成完整终态')
        if case.get('executed') is False or case['status'] == 'skipped':
            gaps.append(f'{name}: 未执行 {case["message"]}')
            continue
        if case['session'] not in builds:
            gaps.append(f'{name}: 缺少所属会话 {case["session"]}')
        if case['status'] == 'not_covered':
            gaps.append(f'{name}: 未覆盖 {case["message"]}')
        gaps.extend(f'{name}: {gap}' for gap in case.get('evidenceGaps', ()))
        if case['scenarioLogs']:
            try:
                processes = {(row['side'], row['pid']) for row in case['scenarioLogs']}
                _verify_windows(run, case['scenarioLogs'], processes)
            except (ValueError, KeyError, TypeError) as error:
                gaps.append(f'{name}: 场景日志窗口无效: {error}')
        elif 'worldGroup' in case:
            gaps.append(f'{name}: 缺少场景日志窗口')
        for _, item in observations(case):
            if item['status'] not in ('pass', 'fail'):
                gaps.append(f'{name}/{item["id"]}: {item["status"]} {item.get("reason", "")}'.rstrip())
        frames = {shot['relative']: shot.get('stepId') for shot in case['screenshots'] if not shot['diagnostic']}
        requires_frame = run.filename == 'probe-run.json' and case.get('surface') == 'gui'
        if (requires_frame or case.get('framePolicy') == 'required') and not frames:
            gaps.append(f'{name}: 缺少验收原图')
        restarted = {}
        for step in case['steps']:
            try:
                restarted = _verify_step(run, step, case['actions'], restarted)
            except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
                gaps.append(f'{step["id"]}: 步骤证据无效: {error}')
            gaps.extend(_step_gaps(step, frames))
        for check in set(case.get('requiredChecks', ())) - {item['id'] for item in case['checks']}:
            gaps.append(f'{name}: 缺少必验项 {check}')
    for gap in run.record.get('coverageGaps', ()):
        gaps.append(f'{gap.get("phase", "")}/{gap.get("id", "")}: {gap["reason"]}')
    gaps.extend(f'日志缺失: {item}' for item in logs['missingLogs'])
    gaps.extend(f'崩溃报告: {item}' for item in logs['crashes'])

    files = _files(run)
    child_files = {name: sorted(_files(child)) for name, child in run.children.items()}
    for name, paths in child_files.items():
        files.update(f'{name}/{path}' for path in paths)
        files.discard(f'{name}/result.json')
    fingerprints = {}
    for relative in sorted(files):
        try:
            path = run.directory / evidence_path(run.directory, '', relative)
            if not path.is_file():
                gaps.append(f'缺少证据文件: {relative}')
                continue
            with path.open('rb') as stream:
                fingerprints[relative] = hashlib.file_digest(stream, 'sha256').hexdigest()
        except (OSError, ValueError) as error:
            gaps.append(f'{relative}: 证据读取失败: {error}')
    for copy, original in logs.get('copies', {}).items():
        if fingerprints.get(copy) != fingerprints.get(original):
            gaps.append(f'同档副本与原件不符: {copy} → {original}')
    child_reviews = []
    for name, child_run in run.children.items():
        child = child_run.record
        scoped = {path: fingerprints[f'{name}/{path}'] for path in child_files[name] if f'{name}/{path}' in fingerprints}
        digest = _fingerprint(child, scoped)
        fingerprints[f'{name}/result.json'] = digest
        if publication_error(child):
            continue
        review = child['review']
        expected = dict(run=child['runId'], build={'': builds.get(name)}, evidence=digest)
        if review['binding'] != expected:
            gaps.append(f'{name}: 子场景发布后证据已变化')
            continue
        if review['items'] or review['reviewer']:
            try:
                form = review_template(child_run)
            except ValueError as error:
                gaps.append(f'{name}: 子场景复核无效: {error}')
                continue
            for item in form['items']:
                if item['status'] in ('rejected', 'inconclusive'):
                    child_reviews.append(dict(item, scenario=name, reviewer=form['reviewer']))
    binding = dict(run=run.record.get('runId', run.directory.name), build=builds,
                   evidence=_fingerprint(run.record, fingerprints))
    return binding, gaps, child_reviews


def review_state(run: RunEvidence, draft: dict | None = None, *, publishing=False) -> dict:
    record = run.record
    binding, gaps, child_reviews = _evidence(run)
    review = dict(binding=binding, reviewer='', items=[])
    if not run.filename:
        gaps.append('缺少运行主记录')
    elif not publishing and (error := publication_error(record)):
        gaps.append(f'{run.filename}: {error}')
    elif not publishing:
        if binding != record['review']['binding']:
            message = '发布后的构建、原始读回或证据文件已变化，请恢复原始证据'
            if draft is not None:
                raise ValueError(message)
            gaps.append(message)
        elif draft is not None:
            validate_review(draft, review_template(run))
            review = draft
        elif record['review']['reviewer'] or record['review']['items']:
            try:
                review = review_template(run)
            except ValueError as error:
                gaps.append(str(error))
    if not run.cases:
        gaps.append('没有已登记的用例')
    decisions = {item['status'] for item in (*review['items'], *child_reviews)}
    if 'rejected' in decisions:
        status = 'rejected'
    elif 'inconclusive' in decisions or gaps:
        status = 'inconclusive'
    elif not decisions or 'pending' in decisions:
        status = 'pending'
    elif (record['exitCode'] != 0 or record['status'] not in ('pass', 'sampled') or record.get('cleanupErrors')
          or any(machine_state(case) != ('completed', 'matched') for case in run.cases)):
        status = 'inconclusive'
    else:
        status = 'accepted'
    return dict(review, childReviews=child_reviews, status=status, integrity='missing' if gaps else 'complete',
                gaps=list(dict.fromkeys(gaps)))
