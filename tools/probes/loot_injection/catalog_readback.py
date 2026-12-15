"""分页采集同代目录，在一次服务端运行内增量索引基准证据。"""
from itertools import batched
import json
import os

from diagnostics.loot_simulation_profile import COMPLETION, MEASUREMENT_CACHE
from probelib.autojs import ProbeError
from probelib.verdicts import wait_for


PAGE = 4


def expression(name, *args):
    arguments = ', '.join(json.dumps(value) for value in args)
    return f'Probe.{name}({arguments})'


def collect_pages(control, specs, stage, *, mode='ordinary', generation=None):
    rows = {}
    for group in batched(specs, PAGE):
        pending = list(group)
        while pending:
            bindings = [table for table in pending if mode != 'beforeUnlock' and 'toolBindings' in specs[table]]
            query = expression('lootInjectionPage', pending, bindings, mode)
            if mode == 'beforeUnlock':
                batch = control.evaluate(query)
            else:
                batch = wait_for(lambda: control.evaluate(query), lambda value: value and value['rows'], timeout=150)
            snapshot = batch['state']
            identity = snapshot if mode == 'compatibility' else {
                key: snapshot[key] for key in ('generation', 'revision', 'hash', 'packs')}
            if generation is None:
                generation = int(snapshot['generation'])
            if int(snapshot['generation']) != generation or stage.setdefault('snapshot', identity) != identity:
                stage['invalidated'] = snapshot
                raise ProbeError('采集期间目录发生变化，已丢弃旧页')
            if not batch['rows'] or not batch['rows'].keys() <= set(pending):
                raise ProbeError(f'读回页为空或包含未请求的表: {pending}')
            for table, row in batch['rows'].items():
                if row['generation'] != generation:
                    raise ProbeError(f'{table} 在读回时换代')
                pending.remove(table)
                rows[table] = row
    return {table: rows[table] for table in specs}


class BaselineLog:
    def __init__(self, server):
        self.path = server / 'logs/latest.log'
        self.identity = None
        self.offset = 0
        self.completed = set()
        self.lookups = {}
        self.samples = {}

    def collect(self, expectations, observations, *, samples=False):
        baseline = any('baselineRun' in spec for spec in expectations.values())
        if not samples and not baseline:
            return
        with self.path.open('rb') as stream:
            stat = os.fstat(stream.fileno())
            identity = (stat.st_dev, stat.st_ino)
            if self.identity != identity or stat.st_size < self.offset:
                self.identity = identity
                self.offset = 0
                self.completed.clear()
                self.lookups.clear()
                self.samples.clear()
            stream.seek(self.offset)
            for line in stream:
                if not line.endswith(b'\n'):
                    break
                self._index(line.decode('utf-8', errors='replace'))
                self.offset += len(line)
        if baseline:
            for table, row in observations.items():
                identity = (table, row['generation'])
                row['baselineRun'] = dict(computed=identity in self.completed,
                                          cacheLookups=list(self.lookups.get(identity, ())))

    def _index(self, line):
        if (match := COMPLETION.search(line)) and match['publication'] == 'BASELINE':
            self.completed.add((match['table'], int(match['generation'])))
            self.samples[match['table']] = int(match['samples'])
        elif (match := MEASUREMENT_CACHE.search(line)) and match['baseline'] == 'true':
            identity = (match['table'], int(match['generation']))
            self.lookups.setdefault(identity, []).append(match['status'])
            if match['status'] == 'hit':
                self.samples.setdefault(match['table'], 0)
