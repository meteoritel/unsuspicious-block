"""按真实包路径枚举和展开资源。模板只描述底表，修改器及业务期望各自独立。"""
import hashlib
import json
from pathlib import Path
import re
import shutil

from probelib.autojs import ProbeError
from probelib.runtime import digest


SOURCE = Path(__file__).resolve().parent
GLM = 'data/neoforge/loot_modifiers/global_loot_modifiers.json'
FIXTURE = SOURCE / 'fixture/src/main/resources'
TEMPLATES = {
    SOURCE / 'negated-ability': ('stone.json', (
        'ability_absent', 'ability_choice', 'ability_control', 'ability_fresh',
        'ability_outer_only', 'ability_shears', 'ability_stick',
    )),
    SOURCE / 'evolution': ('evolution.json', ('evolution_remove', 'evolution_restore')),
}


def table_templates(source):
    spec = TEMPLATES.get(source.resolve())
    if spec is None:
        return {}
    template, ids = spec
    paths = {}
    for name in ids:
        relative = f'data/usb_loot_probe/loot_table/archaeology/{name}.json'
        if (source / relative).exists() or relative in paths:
            raise ProbeError(f'模板与包内资源重复: {source.name}/{relative}')
        paths[relative] = SOURCE / 'templates' / template
    return paths


def pack_files(source):
    if not (source / 'pack.mcmeta').is_file():
        raise ProbeError(f'缺少包元数据: {source}')
    paths = {path.relative_to(source).as_posix(): path for path in source.rglob('*') if path.is_file()}
    paths.update(table_templates(source))
    return dict(sorted(paths.items()))


def install_pack(source, target, *, ignore=None):
    shutil.copytree(source, target, ignore=ignore)
    for relative, template in table_templates(source).items():
        file = target / relative
        file.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(template, file)


def json_bytes(data):
    return (json.dumps(data, ensure_ascii=False, indent=2) + '\n').encode('utf-8')


def describe_pack(name, files, source):
    hashes = {key: digest(value) if isinstance(value, Path) else hashlib.sha256(value).hexdigest()
              for key, value in files.items()}
    pack = dict(id='file/' + name, source=str(source), files=hashes)
    if GLM in files:
        glm = files[GLM]
        pack['globalLootModifiers'] = json.loads(glm.read_bytes() if isinstance(glm, Path) else glm)
    return pack


def invocation_files(tables, occupied, *, has_metadata=False):
    files = {}
    for table in tables:
        if not table.startswith(('usb_loot_probe:', 'usb_probability:')):
            continue
        namespace, path = table.split(':', 1)
        if not re.fullmatch(r'[a-z0-9_./-]+', path) or any(part in ('', '..', '.') for part in path.split('/')):
            raise ProbeError(f'非法夹具表路径: {table}')
        relative = f'data/{namespace}/unsuspiciousblock/loot_invocation_entries/{path}.json'
        if relative in occupied:
            continue
        files[relative] = json_bytes(dict(schema_version=1, table=table, host='minecraft:chest'))
    if files and not has_metadata:
        files['pack.mcmeta'] = json_bytes(dict(pack=dict(pack_format=48, description='Probe chest invocations')))
    return files


def write_files(pack, files):
    for relative, content in files.items():
        file = pack / relative
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_bytes(content)
