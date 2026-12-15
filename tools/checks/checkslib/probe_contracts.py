"""核对 Rhino 的宿主调用边界、Java 契约、场景登记闭环、必验项完整性与防退化反模式。"""
import ast
from collections import defaultdict
import json
from pathlib import Path
import re

from .checks import Finding
from .java_references import Source
from toolslib.repo import repository_files


PROBES = Path('tools/probes')
JAVA_ROOTS = (
    Path('common/src/main/java'),
    Path('neoforge/src/main/java'),
    PROBES / 'bridge/src/main/java',
    PROBES / 'loot_injection/fixture/src/main/java',
)
HOST_PREFIX = 'com.meteorite.unsuspiciousblock.'
LOCAL_PREFIXES = (HOST_PREFIX, 'com.meteorite.tools.')
# 专项必须直接观测的生产类型，按脚本路径和类名各授权一个加载点。
HOST_LOAD_EXCEPTIONS = {
    PROBES / 'scripts/core_architecture.js': {
        'core.loottable.source.LootTableSourceSnapshot': '从独立资源快照建立编译输入',
        'core.loottable.graph.LootTableReferenceGraph': '读取当前快照构成的引用图',
        'core.loottable.analysis.LootTableCompiler': '独立执行编译阶段',
        'core.loottable.catalog.LootTableProjector': '独立执行投影阶段',
        'core.loottable.catalog.CatalogTopology': '查验投影所用拓扑',
        'core.loottable.rules.LootConditionDescriptions': '为独立投影提供条件描述',
        'core.loottable.signature.LootSignaturePolicy': '为独立投影提供签名排除规则',
        'core.loottable.catalog.ProjectionBudget': '限定独立投影的预算',
    },
    PROBES / 'scripts/benchmark.js': {
        'core.journal.catalog.ArchaeologyJournalServerCatalog': '定位已发布的冻结快照与模拟工作量',
        'core.network.payload.s2c.JournalCatalogData': '计量生产线路编解码器的编码耗时',
        'core.pan.ShimmerLedger': '计量跨 tick 获取淘洗账本的耗时',
        'core.pan.ShimmerLedger$Source': '向账本基准登记自然来源条目',
        'core.pan.variant.ShimmerVariants': '向账本基准登记水系条目',
    },
    PROBES / 'loot_injection/observe.js': {
        'core.loottable.simulation.LoadedLootLocation': '核对场景位置读取保持目标区块未加载',
    },
}
# 桥接 Java 允许保留的最小私有只读反射白名单；禁止未审批的新增反射旁路。
BRIDGE_REFLECTION_ALLOWLIST = {
    PROBES / 'bridge/src/main/java/com/meteorite/tools/probe/server/LootCatalogProbe.java': '只读观测内部缓存、解码与工具绑定快照',
    PROBES / 'bridge/src/main/java/com/meteorite/tools/probe/client/JournalUiProbe.java': '只读观测介绍页已解锁条目列表',
    PROBES / 'bridge/src/main/java/com/meteorite/tools/probe/client/JournalClientProbe.java': '只读观测解锁 Toast 与聊天栏消息',
}
# tools/probes/loot_injection/ 顶层非场景辅助 JSON 白名单。
NON_SCENARIO_JSON_ALLOWLIST = frozenset({'archaion-map.json'})

LOADER = r'\b(?:(?:Probe|this)\s*\.\s*type|Java\s*\.\s*loadClass)\s*\('
LOAD = re.compile(LOADER + r'''\s*(['"])([\w.$]+)\1\s*\)''')
FORBIDDEN_JS_LOADERS = re.compile(r'\b(?:Java\s*\.\s*type|Packages\s*\.\s*com|Class\s*\.\s*forName)\b')
CONTRACT = re.compile(
    r'@java\s+(?P<kind>static|method|new|field)\s+(?P<owner>[\w.$]+)'
    r'(?:#(?P<member>[\w$]+))?\((?P<parameters>[\w.$, \[\]]*)\)'
    r'(?:\s*->\s*(?P<result>[\w.$\[\]]+))?'
)
DECLARATION = re.compile(
    r'\b(?P<visibility>public|protected|private)\s+'
    r'(?P<head>[^;{}=()]+?)\((?P<parameters>[^(){};]*)\)\s*'
    r'(?:throws\s+[\w.,\s]+)?(?=[{;])'
)
RECORD = re.compile(r'\b(?P<visibility>public|protected|private)?\s*record\s+([\w$]+)\s*\(([^(){};]*)\)[^{]*\{')
FIELD = re.compile(r'\b(?P<visibility>public|protected|private)\s+([^;{}=()]+?)\s*(?=[=;])')
ANNOTATION = re.compile(r'@[\w.]+(?:\([^)]*\))?\s*')
MODIFIERS = {'abstract', 'default', 'final', 'native', 'static', 'synchronized', 'transient', 'volatile'}
JS_PARTS = re.compile(
    r'''(?P<comment>/\*[\s\S]*?\*/|//[^\n]*)|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`'''
    r'|(?P<load>' + LOADER + r')'
)
PYTHON_CONTRACT_COMMENT = re.compile(r'^[ \t]*#[^\n]*@java[^\n]*', re.MULTILINE)
SELF_SUMMARY_PATTERN = re.compile(r'passed\s*=\s*bool\(\s*(?:result|record)\.get\(\s*[\'"]passed[\'"]\s*\)\s*\)')
REFLECTION_USAGE = re.compile(r'\bsetAccessible\s*\(\s*true\s*\)')


def erase_generics(text: str) -> str:
    parts = []
    depth = 0
    for token in text:
        if token == '<':
            depth += 1
        elif token == '>':
            depth -= 1
        elif depth == 0:
            parts.append(token)
    return ''.join(parts)


def erased_type(text: str) -> str:
    return ''.join(erase_generics(text).split()).replace('...', '[]')


def parameters(text: str) -> tuple[tuple[str, str], ...]:
    plain = erase_generics(ANNOTATION.sub('', text))
    return tuple((erased_type(value.removeprefix('final ')), name)
                 for part in plain.split(',') if part.strip()
                 for value, name in (part.strip().rsplit(None, 1),))


def members(source: Source, owner: str) -> set[tuple[str, str, tuple[str, ...], str]]:
    result = set()
    simple = owner.rsplit('.', 1)[-1]
    opening = next(begin for begin, _, name in source.types if name == owner)
    for match in DECLARATION.finditer(source.code):
        if source.owner_at(match.start()) != owner or match['visibility'] != 'public':
            continue
        head = ANNOTATION.sub('', match['head']).split()
        name = head[-1]
        args = tuple(value for value, _ in parameters(match['parameters']))
        if 'record' in head:
            continue
        if name == simple:
            result.add(('new', '', args, ''))
        else:
            kind = 'static' if 'static' in head else 'method'
            returns = erased_type(' '.join(word for word in head[:-1] if word not in MODIFIERS))
            result.add((kind, name, args, returns))
    for match in RECORD.finditer(source.code):
        if match[2] != simple or match.end() - 1 != opening:
            continue
        if match['visibility'] not in ('public', None):
            continue
        values = parameters(match[3])
        result.add(('new', '', tuple(value for value, _ in values), ''))
        result.update(('method', name, (), value) for value, name in values)
    for match in FIELD.finditer(source.code):
        if source.owner_at(match.start()) != owner or match['visibility'] != 'public':
            continue
        head = ANNOTATION.sub('', match[2]).split()
        name = head[-1]
        value = erased_type(' '.join(word for word in head[:-1] if word not in MODIFIERS))
        result.add(('field', name, (), value))
    return result


def check(root: Path) -> list[Finding]:
    files = repository_files(root)
    declarations = defaultdict(list)
    for path in files:
        relative = path.relative_to(root)
        if path.suffix != '.java' or not any(relative.is_relative_to(base) for base in JAVA_ROOTS):
            continue
        source = Source.read(path, root)
        for _, _, name in source.types:
            declarations[name].append(source)
    aliases = defaultdict(list)
    for name, sources in declarations.items():
        local_name = name.removeprefix(sources[0].package + '.')
        for alias in {local_name, name.rsplit('.', 1)[-1]}:
            aliases[alias].append(name)

    findings = []
    member_index = {}
    remaining_exceptions = {(path, name): purpose for path, classes in HOST_LOAD_EXCEPTIONS.items()
                            for name, purpose in classes.items()}
    for path in files:
        relative = path.relative_to(root)
        if not relative.is_relative_to(PROBES) or path.suffix not in ('.js', '.py'):
            continue
        content = path.read_text(encoding='utf-8-sig')
        js_parts = list(JS_PARTS.finditer(content)) if path.suffix == '.js' else []
        loads = []
        if path.suffix == '.py':
            try:
                tree = ast.parse(content)
            except SyntaxError as error:
                findings.append(Finding(relative.as_posix(), 'probe.python.syntax', error.msg, error.lineno))
                continue
            for node in ast.walk(tree):
                if isinstance(node, ast.Constant) and isinstance(node.value, str):
                    loads.extend((match[2], node.lineno + node.value.count('\n', 0, match.start()))
                                 for match in LOAD.finditer(node.value))
            for match in SELF_SUMMARY_PATTERN.finditer(content):
                line = content.count('\n', 0, match.start()) + 1
                findings.append(Finding(
                    relative.as_posix(),
                    'probe.antipattern.self_summary',
                    '禁止用 bool(result.get("passed")) 构造自证汇总检查项',
                    line,
                ))
        if path.suffix == '.js':
            stripped = JS_PARTS.sub(lambda m: ' ' * len(m[0]) if m['comment'] else m[0], content)
            for match in FORBIDDEN_JS_LOADERS.finditer(stripped):
                line = content.count('\n', 0, match.start()) + 1
                findings.append(Finding(
                    relative.as_posix(),
                    'probe.java.loader',
                    f'须统一使用 Probe.type / Java.loadClass，禁止 {match[0]}',
                    line,
                ))
        for part in js_parts:
            if not part['load']:
                continue
            location = content.count('\n', 0, part.start()) + 1
            match = LOAD.match(content, part.start())
            if match:
                loads.append((match[2], location))
            elif relative != PROBES / 'scripts/shared.js' or not content.startswith('name)', part.end()):
                findings.append(Finding(relative.as_posix(), 'probe.java.literal', '类加载需要字面量类名', location))
        for name, location in loads:
            if name.startswith(LOCAL_PREFIXES) and name.replace('$', '.') not in declarations:
                findings.append(Finding(relative.as_posix(), 'probe.java.type', f'找不到仓内类：{name}', location))
            if name.startswith(HOST_PREFIX) and remaining_exceptions.pop((relative, name.removeprefix(HOST_PREFIX)), None) is None:
                findings.append(Finding(relative.as_posix(), 'probe.java.host',
                                        f'宿主调用须经 Java 探针适配器：{name}', location))
        comments = ([part for part in js_parts if part['comment']] if path.suffix == '.js'
                    else PYTHON_CONTRACT_COMMENT.finditer(content))
        for comment in comments:
            for offset, line in enumerate(comment[0].splitlines()):
                if '@java' not in line:
                    continue
                location = content.count('\n', 0, comment.start()) + offset + 1
                contract = CONTRACT.search(line)
                if contract is None:
                    findings.append(Finding(relative.as_posix(), 'probe.java.contract', '无法解析 @java 签名', location))
                    continue
                owner = contract['owner'].replace('$', '.')
                owners = [owner] if owner in declarations else aliases[owner]
                if len(owners) != 1 or len(declarations[owners[0]]) != 1:
                    findings.append(Finding(relative.as_posix(), 'probe.java.contract', f'类声明缺失或有歧义：{owner}', location))
                    continue
                name = owners[0]
                if name not in member_index:
                    member_index[name] = members(declarations[name][0], name)
                args = tuple(contract['parameters'].replace(' ', '').split(',')) if contract['parameters'].strip() else ()
                key = (contract['kind'], contract['member'] or '', args, contract['result'] or '')
                if key not in member_index[name]:
                    findings.append(Finding(relative.as_posix(), 'probe.java.member',
                                            f'{name} 缺少约定声明 {contract[0]}', location))
    for (path, name), purpose in sorted(remaining_exceptions.items()):
        findings.append(Finding(path.as_posix(), 'probe.java.exception',
                                f'删除已失效的宿主类加载例外：{HOST_PREFIX}{name}（{purpose}）'))
    findings.extend(_check_environment_schema(root))
    findings.extend(_check_scenario_registry(root))
    findings.extend(_check_datapack_modifiers(root))
    findings.extend(_check_verdict_closure(root))
    findings.extend(_check_bridge_reflection(root, files))
    return findings


def _check_environment_schema(root: Path) -> list[Finding]:
    env_path = root / PROBES / 'probelib/environment.py'
    example_path = root / PROBES / 'config.example.json'
    if not env_path.is_file() or not example_path.is_file():
        return []
    tree = ast.parse(env_path.read_text(encoding='utf-8-sig'))
    declared = set()
    for node in tree.body:
        if isinstance(node, ast.ClassDef) and node.name == 'ProbeEnvironment':
            declared = {
                item.target.id
                for item in node.body
                if isinstance(item, ast.AnnAssign) and isinstance(item.target, ast.Name)
            }
            break
    example = json.loads(example_path.read_text(encoding='utf-8-sig'))
    findings = []
    if set(example) != declared:
        missing = sorted(declared - set(example))
        extra = sorted(set(example) - declared)
        findings.append(Finding(
            (PROBES / 'config.example.json').as_posix(),
            'probe.env.schema',
            f'示例配置键与 ProbeEnvironment 不一致：缺少 {missing}，多余 {extra}',
        ))
    return findings


def _check_scenario_registry(root: Path) -> list[Finding]:
    """确保 loot_injection/*.json 与 scenarios.py SCENARIOS 双向一致，杜绝孤儿场景。"""
    loot_dir = root / PROBES / 'loot_injection'
    scenarios_path = loot_dir / 'scenarios.py'
    if not scenarios_path.is_file():
        return []
    tree = ast.parse(scenarios_path.read_text(encoding='utf-8-sig'))
    registered = set()
    for node in tree.body:
        if isinstance(node, ast.Assign):
            for target in node.targets:
                if isinstance(target, ast.Name) and target.id == 'SCENARIOS' and isinstance(node.value, ast.Dict):
                    for key in node.value.keys:
                        if isinstance(key, ast.Constant) and isinstance(key.value, str):
                            registered.add(key.value)
    findings = []
    disk_jsons = {path.name for path in loot_dir.glob('*.json') if path.is_file()}
    expected_jsons = {f'{name}.json' for name in registered}
    for orphan in sorted(disk_jsons - expected_jsons - NON_SCENARIO_JSON_ALLOWLIST):
        findings.append(Finding(
            (PROBES / 'loot_injection' / orphan).as_posix(),
            'probe.scenario.registry',
            f'未在 scenarios.py SCENARIOS 登记的孤儿 JSON 文件：{orphan}',
        ))
    for missing in sorted(expected_jsons - disk_jsons):
        findings.append(Finding(
            (PROBES / 'loot_injection/scenarios.py').as_posix(),
            'probe.scenario.registry',
            f'SCENARIOS 登记了不存在的期望文件：{missing}',
        ))
    return findings


def _check_datapack_modifiers(root: Path) -> list[Finding]:
    """确保 tools/probes/datapack 下的 GLM 文件全部在 global_loot_modifiers.json 挂接。"""
    datapack = root / PROBES / 'datapack/data'
    glm_index = datapack / 'neoforge/loot_modifiers/global_loot_modifiers.json'
    mod_dir = datapack / 'usb_probe/loot_modifiers'
    if not glm_index.is_file() or not mod_dir.is_dir():
        return []
    entries = set(json.loads(glm_index.read_text(encoding='utf-8-sig')).get('entries', ()))
    disk_entries = {f'usb_probe:{path.stem}' for path in mod_dir.glob('*.json') if path.is_file()}
    findings = []
    for dead in sorted(disk_entries - entries):
        findings.append(Finding(
            (PROBES / 'datapack/data/usb_probe/loot_modifiers' / f'{dead.split(":", 1)[1]}.json').as_posix(),
            'probe.datapack.glm',
            f'未在 global_loot_modifiers.json 挂接的死修改器文件：{dead}',
        ))
    for missing in sorted(entries - disk_entries):
        if missing.startswith('usb_probe:'):
            findings.append(Finding(
                (PROBES / 'datapack/data/neoforge/loot_modifiers/global_loot_modifiers.json').as_posix(),
                'probe.datapack.glm',
                f'global_loot_modifiers.json 引用了缺失的修改器文件：{missing}',
            ))
    return findings


def _check_verdict_closure(root: Path) -> list[Finding]:
    """核对 selection.py 声明的必验 Check ID 在 probelib 中均有实际执行，且无空注册或重复 ID。"""
    probelib = root / PROBES / 'probelib'
    selection_path = probelib / 'selection.py'
    if not selection_path.is_file():
        return []
    tree = ast.parse(selection_path.read_text(encoding='utf-8-sig'))
    declared_by_case: dict[str, list[str]] = {}
    for node in tree.body:
        if isinstance(node, ast.Assign):
            for target in node.targets:
                if isinstance(target, ast.Name) and target.id == 'CASES' and isinstance(node.value, ast.Dict):
                    for key, value in zip(node.value.keys, node.value.values):
                        if not (isinstance(key, ast.Constant) and isinstance(key.value, str)):
                            continue
                        case_id = key.value
                        check_ids = []
                        if isinstance(value, ast.Call):
                            for sub in ast.walk(value):
                                if (isinstance(sub, ast.Call) and isinstance(sub.func, ast.Name)
                                        and sub.func.id == 'Check' and sub.args
                                        and isinstance(sub.args[0], ast.Constant)
                                        and isinstance(sub.args[0].value, str)):
                                    check_ids.append(sub.args[0].value)
                        declared_by_case[case_id] = check_ids

    invoked_checks: set[str] = set()
    for py_file in probelib.glob('*.py'):
        if py_file.name == 'selection.py':
            continue
        mod_tree = ast.parse(py_file.read_text(encoding='utf-8-sig'))
        for node in ast.walk(mod_tree):
            if (isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
                    and node.func.attr in ('check', 'await_check') and node.args):
                first = node.args[0]
                if isinstance(first, ast.Constant) and isinstance(first.value, str):
                    invoked_checks.add(first.value)
            if isinstance(node, ast.For):
                has_dynamic_check = any(
                    isinstance(sub, ast.Call) and isinstance(sub.func, ast.Attribute)
                    and sub.func.attr in ('check', 'await_check') and sub.args
                    and isinstance(sub.args[0], ast.Name)
                    for sub in ast.walk(node)
                )
                if has_dynamic_check:
                    for item in ast.walk(node.iter):
                        if isinstance(item, ast.Constant) and isinstance(item.value, str):
                            invoked_checks.add(item.value)

    findings = []
    for case_id, check_ids in declared_by_case.items():
        if not check_ids:
            findings.append(Finding(
                (PROBES / 'probelib/selection.py').as_posix(),
                'probe.verdict.closure',
                f'用例 {case_id} 未声明任何必验 Check',
            ))
        if len(check_ids) != len(set(check_ids)):
            findings.append(Finding(
                (PROBES / 'probelib/selection.py').as_posix(),
                'probe.verdict.closure',
                f'用例 {case_id} 存在重复的 Check ID: {check_ids}',
            ))
        for cid in check_ids:
            if cid not in invoked_checks:
                findings.append(Finding(
                    (PROBES / 'probelib/selection.py').as_posix(),
                    'probe.verdict.closure',
                    f'用例 {case_id} 登记的 Check "{cid}" 在 probelib 中无对应执行调用',
                ))
    return findings


def _check_bridge_reflection(root: Path, files: list[Path]) -> list[Finding]:
    """审计桥接层的私有反射使用，阻止未审批的新增反射旁路。"""
    bridge_root = PROBES / 'bridge/src/main/java'
    remaining = dict(BRIDGE_REFLECTION_ALLOWLIST)
    findings = []
    for path in files:
        relative = path.relative_to(root)
        if path.suffix != '.java' or not relative.is_relative_to(bridge_root):
            continue
        content = path.read_text(encoding='utf-8-sig')
        matches = list(REFLECTION_USAGE.finditer(content))
        if not matches:
            continue
        if remaining.pop(relative, None) is None:
            line = content.count('\n', 0, matches[0].start()) + 1
            findings.append(Finding(
                relative.as_posix(),
                'probe.bridge.reflection',
                '桥接层禁止未审批的私有反射 setAccessible(true)',
                line,
            ))
    for unused, reason in sorted(remaining.items()):
        findings.append(Finding(
            unused.as_posix(),
            'probe.bridge.reflection',
            f'清理已失效的桥接反射白名单：{reason}',
        ))
    return findings
