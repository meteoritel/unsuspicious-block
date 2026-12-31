"""串行导出 JEI 配方，持久化卡片请求和最终产物。"""
import hashlib
import json
import re
from uuid import uuid4

from .autojs import ProbeError
from .definition import LaunchNeeds, WITH_CLIENT, probe
from .execution import write_json
from .runtime import digest
from .screenshots import verify_png
from .verdicts import Check, wait_for


def filename(entry, variant):
    position = int(entry['sourceIndex'] if entry['recipe'] is None else entry['occurrence'])
    identity = json.dumps([entry['category'], entry['recipe'], position, variant], separators=(',', ':'))
    suffix = hashlib.sha256(identity.encode()).hexdigest()[:12]
    name = entry['recipe'] or f"{entry['category']}-anonymous-{position}"
    stem = re.sub(r'[^a-zA-Z0-9._-]', '_', name)[:90].rstrip('. ')
    return f'card-{stem}-v{variant}-{suffix}.png'


def read_selection(case, key, filters):
    client = case.client
    filters_json = json.dumps(filters, ensure_ascii=False)
    case.action('client', f'Probe.recipeCardBegin({key},{filters_json})')
    state = wait_for(lambda: client.evaluate(f'Probe.recipeCardStep({key})'),
                     lambda value: value['state'] != 'scanning', timeout=90)
    if state['state'] != 'ready':
        raise ProbeError(f'JEI 配方清单失败: {state}')
    total = int(state['total'])
    entries = []
    while len(entries) < total:
        page = client.evaluate(f'Probe.recipeCardPage({key},{len(entries)})')
        if not page:
            break
        entries.extend(page)
    if len(entries) != total:
        raise ProbeError(f'JEI 配方清单分页不完整: {len(entries)} / {total}')
    if not entries:
        raise AssertionError(f'配方卡片筛选结果为空: {filters}')
    return entries


def write_manifest(path, manifest):
    temporary = path.with_suffix('.tmp')
    write_json(temporary, manifest)
    temporary.replace(path)


EXPORTED_FILES = Check('exported-files', '选中配方的预期输出路径', '写入磁盘的 PNG 文件')


@probe(
    'recipe-card-export', purpose='JEI 配方和 PNG 导出', order=21,
    surface='gui',
    required=(EXPORTED_FILES,),
    needs=LaunchNeeds(WITH_CLIENT, recipe_cards=True),
    asset=True,
)
def export_recipe_cards(case):
    client = case.client
    options = case.runtime.recipe_cards
    language = case.runtime.needs.language
    actual_language = client.evaluate('String(Probe.client().getLanguageManager().getSelected())')
    case.equal('配方客户端语言', actual_language, language)
    case.record['language'] = language
    selection = json.dumps(uuid4().hex)
    filters = {key: options[key] for key in ('namespaces', 'categories', 'recipes', 'sealingPreviews')}
    entries = read_selection(case, selection, filters)
    scale, variant = options['scale'], options['variant']
    cards = [dict(entry, file=filename(entry, variant), requestId=uuid4().hex, state='pending')
             for entry in entries]
    if len({card['file'] for card in cards}) != len(cards):
        raise ProbeError('配方卡片文件名重复')

    output = case.runtime.directory / 'recipe-cards'
    output.mkdir()
    path = output / 'recipe-cards.json'
    manifest = dict(schemaVersion=1, filters=filters, scale=scale, variant=variant, language=language, cards=cards)
    write_manifest(path, manifest)
    case.artifact('recipe-card-manifest', 'JEI 配方卡清单', path.relative_to(case.runtime.directory).as_posix())
    case.record['recipeCards'] = cards

    for card in cards:
        image = output / card['file']
        request = dict(id=card['requestId'], path=str(image), scale=scale, variant=variant, overwrite=False)
        card['state'] = 'submitted'
        write_manifest(path, manifest)
        try:
            try:
                with case.step(EXPORTED_FILES):
                    case.action('client', f'Probe.recipeCardSubmit({selection},{card["index"]},{json.dumps(request)})')
            except ProbeError as error:
                card['submitDiagnostic'] = str(error)
            status = f'Probe.recipeCardStatus({json.dumps(card["requestId"])})'
            result = wait_for(lambda: client.evaluate(status),
                              lambda value: value['state'] in ('done', 'failed', 'unknown'), timeout=60)
            card.update(state=result['state'], result=result)
            if result['state'] != 'done':
                diag = f' (submitDiagnostic={card["submitDiagnostic"]})' if 'submitDiagnostic' in card else ''
                raise ProbeError(f'配方卡片导出未完成: {result}{diag}')
            if image.is_file():
                case.record['screenshots'].append(dict(relative=image.relative_to(case.runtime.directory).as_posix(),
                                                       width=result.get('width'), height=result.get('height'),
                                                       actionId=case.last_action, source='jei', purpose='asset'))
            verify_png(image, result)
            case.equal('配方卡片渲染语言', result['language'], language)
            card['sha256'] = digest(image)
        except (ProbeError, AssertionError, OSError) as error:
            if card['state'] == 'submitted':
                card['state'] = 'unknown'
            elif card['state'] == 'done':
                card['state'] = 'invalid'
            card['error'] = str(error)
            raise
        finally:
            write_manifest(path, manifest)

    case.check(EXPORTED_FILES, sorted(image.name for image in output.glob('*.png')),
               sorted(card['file'] for card in cards))
