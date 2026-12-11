"""核对 Rhino 的宿主调用边界及调用点声明的 Java 契约。"""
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
    Path('common/src/main/java'), Path('neoforge/src/main/java'),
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
LOADER = r'\b(?:(?:Probe|this)\s*\.\s*type|Java\s*\.\s*loadClass)\s*\('
LOAD = re.compile(LOADER + r'''\s*(['"])([\w.$]+)\1\s*\)''')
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
RECORD = re.compile(r'\brecord\s+([\w$]+)\s*\(([^(){};]*)\)[^{]*\{')
FIELD = re.compile(r'\b(?:public|protected|private)\s+([^;{}=()]+?)\s*(?=[=;])')
ANNOTATION = re.compile(r'@[\w.]+(?:\([^)]*\))?\s*')
MODIFIERS = {'abstract', 'default', 'final', 'native', 'static', 'synchronized', 'transient', 'volatile'}
JS_PARTS = re.compile(
    r'''(?P<comment>/\*[\s\S]*?\*/|//[^\n]*)|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`'''
    r'|(?P<load>' + LOADER + r')'
)
PYTHON_CONTRACT_COMMENT = re.compile(r'^[ \t]*#[^\n]*@java[^\n]*', re.MULTILINE)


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
        if match[1] != simple or match.end() - 1 != opening:
            continue
        values = parameters(match[2])
        result.add(('new', '', tuple(value for value, _ in values), ''))
        result.update(('method', name, (), value) for value, name in values)
    for match in FIELD.finditer(source.code):
        if source.owner_at(match.start()) != owner:
            continue
        head = ANNOTATION.sub('', match[1]).split()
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
