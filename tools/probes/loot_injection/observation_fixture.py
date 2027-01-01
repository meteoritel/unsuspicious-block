"""Install one connected loot graph for the journal observation probe."""
from pathlib import Path

from probelib.execution import write_json


NAMESPACE = 'usb_loot_probe'
PARENT = f'{NAMESPACE}:chests/observation'
CHILD = f'{NAMESPACE}:chests/observation_child'
BRUSH = f'{NAMESPACE}:archaeology/observation'
MARKER_TABLE = f'{NAMESPACE}:extra/observation_injection'
VARIANT_ITEM = 'minecraft:iron_sword'
INSTRUMENT_ITEM = 'minecraft:goat_horn'
STEW_ITEM = 'minecraft:suspicious_stew'
ENCHANTED_BOOK = 'minecraft:enchanted_book'
CONTEXT_ITEM = 'minecraft:emerald'
MARKER_ITEM = 'minecraft:echo_shard'
INSTRUMENT_TAG = f'{NAMESPACE}:observation_instruments'
MODIFIER_ORDER = ('observation_direct', 'observation_append', 'observation_filter')


def call(table, **fields):
    return {'type': 'minecraft:loot_table', 'value': table, **fields}


def item(name, **fields):
    return {'type': 'minecraft:item', 'name': name, **fields}


def chance(value):
    return {'condition': 'minecraft:random_chance', 'chance': value}


def table_id(table):
    return {'condition': 'neoforge:loot_table_id', 'loot_table_id': table}


def pool(*entries, conditions=(), rolls=1):
    data = {'rolls': rolls, 'entries': entries}
    if conditions:
        data['conditions'] = conditions
    return data


def name(text):
    return {'function': 'minecraft:set_name', 'entity': 'this', 'name': {'text': text}}


def count(number):
    return {'function': 'minecraft:set_count', 'count': number}


def table_file(pack: Path, table):
    namespace, path = table.split(':', 1)
    return pack / 'data' / namespace / 'loot_table' / f'{path}.json'


def put_instrument_tag(pack, instruments):
    namespace, path = INSTRUMENT_TAG.split(':', 1)
    write_json(pack / 'data' / namespace / 'tags' / 'instrument' / f'{path}.json',
               {'replace': True, 'values': instruments})


def put_modifier_order(pack, order):
    write_json(pack / 'data' / 'neoforge' / 'loot_modifiers' / 'global_loot_modifiers.json',
               {'replace': True, 'entries': [f'{NAMESPACE}:{name}' for name in order]})


def swap_parent_modifiers(pack):
    directory = pack / 'data' / NAMESPACE / 'loot_modifiers'
    append, remove = (directory / f'{name}.json' for name in MODIFIER_ORDER[1:])
    append_data, remove_data = append.read_bytes(), remove.read_bytes()
    append.write_bytes(remove_data)
    remove.write_bytes(append_data)


def install(world: Path):
    pack = world / 'datapacks' / 'loot-observation'
    write_json(pack / 'pack.mcmeta', {'pack': {'pack_format': 48, 'description': 'Loot observation fixtures'}})
    write_json(pack / 'data' / NAMESPACE / 'unsuspiciousblock' / 'journal_item_variants' / 'observation_sword.json',
               {'schema_version': 1, 'item': VARIANT_ITEM, 'components': ['minecraft:custom_name']})
    write_json(table_file(pack, PARENT), {'type': 'minecraft:chest', 'pools': [
        pool(call(CHILD), conditions=[chance(0.625)]),
        pool(call(CHILD, functions=[count(0)]), conditions=[chance(0.375)]),
    ]})
    write_json(table_file(pack, BRUSH), {'type': 'minecraft:archaeology', 'pools': [pool(call(CHILD))]})
    write_json(table_file(pack, CHILD), {'type': 'minecraft:chest', 'pools': [
        pool(
            item(VARIANT_ITEM, weight=4, quality=2, functions=[
                name('Inscribed steel'),
                {'function': 'minecraft:set_lore', 'entity': 'this', 'mode': 'append',
                 'lore': [{'text': 'Recovered from the dry gallery'}]},
                {'function': 'minecraft:set_enchantments',
                 'enchantments': {'minecraft:sharpness': {'type': 'minecraft:uniform', 'min': 2, 'max': 4}}},
            ]),
            item(VARIANT_ITEM, weight=3, functions=[name('Surveyor blade')]),
            item('minecraft:book', weight=2, functions=[
                {'function': 'minecraft:set_enchantments',
                 'enchantments': {'minecraft:sharpness': 2}},
            ]),
            item('minecraft:book', weight=2, functions=[
                {'function': 'minecraft:enchant_randomly', 'options': ['minecraft:sharpness', 'minecraft:mending']},
            ]),
            {'type': 'minecraft:empty', 'weight': 3},
        ),
        pool(
            item(INSTRUMENT_ITEM, functions=[
                {'function': 'minecraft:set_instrument', 'options': f'#{INSTRUMENT_TAG}'},
                count({'type': 'minecraft:uniform', 'min': 0, 'max': 1}),
            ]),
            item(STEW_ITEM, functions=[{'function': 'minecraft:set_stew_effect', 'effects': [
                {'type': 'minecraft:night_vision', 'duration': {'type': 'minecraft:uniform', 'min': 10, 'max': 20}},
                {'type': 'minecraft:jump_boost', 'duration': {'type': 'minecraft:uniform', 'min': 5, 'max': 15}},
                {'type': 'minecraft:saturation', 'duration': 1},
            ]}]),
        ),
        pool(item(CONTEXT_ITEM), conditions=[chance(0.25)]),
    ]})
    write_json(table_file(pack, MARKER_TABLE), {'type': 'minecraft:chest', 'pools': [pool(item(MARKER_ITEM))]})
    for name_, table, host in (('observation', PARENT, 'chest'),
                               ('observation_child', CHILD, 'chest'),
                               ('observation_brush', BRUSH, 'brush')):
        path = pack / 'data' / NAMESPACE / 'unsuspiciousblock' / 'loot_invocation_entries' / f'{name_}.json'
        write_json(path, {'schema_version': 1, 'table': table, 'host': host})
    put_instrument_tag(pack, ['minecraft:ponder_goat_horn', 'minecraft:sing_goat_horn'])
    modifiers = {
        'observation_direct': {'type': f'{NAMESPACE}:direct', 'conditions': [table_id(CHILD)], 'source': MARKER_TABLE},
        'observation_append': {'type': f'{NAMESPACE}:direct',
                               'conditions': [table_id(PARENT), chance(0.5)], 'source': MARKER_TABLE},
        'observation_filter': {'type': f'{NAMESPACE}:observed_filter', 'conditions': [table_id(PARENT)],
                               'marker': MARKER_ITEM, 'rejected': VARIANT_ITEM},
    }
    for name_, data in modifiers.items():
        write_json(pack / 'data' / NAMESPACE / 'loot_modifiers' / f'{name_}.json', data)
    put_modifier_order(pack, MODIFIER_ORDER)
    return pack
