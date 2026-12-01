"""核对 Rhino 的仓内类引用及调用点声明的关键 Java 契约。"""
from collections import defaultdict
from pathlib import Path
import re

from .checks import Finding
from .java_references import Source
from toolslib.repo import repository_files


PROBES = Path('tools/probes')
JAVA_ROOTS = (
    Path('common/src/main/java'), Path('neoforge/src/main/java'),
    PROBES / 'loot_injection/fixture/src/main/java', PROBES / 'recipe_cards/runtime/src/main/java',
)
LOCAL_PREFIXES = ('com.meteorite.unsuspiciousblock.', 'com.meteorite.tools.')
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
    for path in files:
        relative = path.relative_to(root)
        if not relative.is_relative_to(PROBES) or path.suffix not in ('.js', '.py'):
            continue
        content = path.read_text(encoding='utf-8-sig')
        js_parts = list(JS_PARTS.finditer(content)) if path.suffix == '.js' else []
        loads = list(LOAD.finditer(content)) if path.suffix == '.py' else []
        for part in js_parts:
            if not part['load']:
                continue
            match = LOAD.match(content, part.start())
            if match:
                loads.append(match)
            elif relative != PROBES / 'scripts/shared.js' or not content.startswith('name)', part.end()):
                location = content.count('\n', 0, part.start()) + 1
                findings.append(Finding(relative.as_posix(), 'probe.java.literal', '类加载需要字面量类名', location))
        for match in loads:
            if match[2].startswith(LOCAL_PREFIXES) and match[2].replace('$', '.') not in declarations:
                location = content.count('\n', 0, match.start()) + 1
                findings.append(Finding(relative.as_posix(), 'probe.java.type', f'找不到仓内类：{match[2]}', location))
        for comment in js_parts:
            if not comment['comment']:
                continue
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
    return findings
