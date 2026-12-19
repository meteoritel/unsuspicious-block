#!/usr/bin/env python3
"""读取场景测量与黑箱试抽的概率缓存分桶。"""

import argparse
from collections import defaultdict
import gzip
from pathlib import Path
import re
import struct
import sys

_TOOLS_ROOT = Path(__file__).resolve().parents[1]
if str(_TOOLS_ROOT) not in sys.path:
    sys.path.insert(0, str(_TOOLS_ROOT))

from toolslib.cli import configure_console
from toolslib.repo import repo_root

CACHE_PATH = Path("data/unsuspiciousblock/loot_cache")
AREAS = {"measurements": (1, 16, "measurement"), "blackbox": (1, 4, "evidence")}
BUCKET_FILE = re.compile(r"bucket-(0|[1-9][0-9]*)\.dat")
RESOURCE_ID = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")
NBT_NUMBERS = {1: ">b", 2: ">h", 3: ">i", 4: ">q", 5: ">f", 6: ">d"}


class Reader:
    def __init__(self, data: bytes):
        self.data = data
        self.offset = 0

    def take(self, size: int) -> bytes:
        end = self.offset + size
        if size < 0 or end > len(self.data):
            raise ValueError(f"偏移 {self.offset} 处长度无效: {size}")
        chunk = self.data[self.offset:end]
        self.offset = end
        return chunk

    def number(self, fmt: str):
        return struct.unpack(fmt, self.take(struct.calcsize(fmt)))[0]

    def utf(self, size: int) -> str:
        return self.take(size).decode("utf-8")

    def nbt(self, tag: int):
        if tag in NBT_NUMBERS:
            return self.number(NBT_NUMBERS[tag])
        if tag == 7:
            return self.take(self.number(">i"))
        if tag == 8:
            return self.utf(self.number(">H"))
        if tag == 9:
            element = self.number(">B")
            return [self.nbt(element) for _ in range(self.count(self.number(">i")))]
        if tag == 10:
            fields = {}
            while child := self.number(">B"):
                name = self.nbt(8)
                fields[name] = self.nbt(child)
            return fields
        if tag == 11:
            return self.take(self.number(">i") * 4)
        raise ValueError(f"未知缓存 NBT tag: {tag}")

    def varint(self) -> int:
        value = 0
        for shift in range(0, 35, 7):
            byte = self.number(">B")
            value |= (byte & 127) << shift
            if byte < 128:
                return value
        raise ValueError("无效的缓存 VarInt")

    def count(self, size: int) -> int:
        if not 0 <= size <= len(self.data) - self.offset:
            raise ValueError(f"集合长度超出正文: {size}")
        return size

    def text(self) -> str:
        return self.utf(self.varint())

    def interval(self) -> str:
        lower = self.number(">d")
        upper = self.number(">d")
        return f"[{lower:g}, {upper:g}] reason_id={self.varint()}"

    def probability(self) -> str:
        match self.number(">B"):
            case 0:
                return f"Exact {self.number('>d'):g}"
            case 1:
                return f"Interval {self.interval()}"
            case 2:
                baseline = self.interval()
                reference = self.varint() if self.flag() else None
                excluded = [self.text() for _ in range(self.count(self.varint()))]
                span = self.interval() if self.flag() else None
                estimated = self.flag()
                return f"Baseline {baseline} reference_id={reference} excluded={excluded} range={span} estimated={estimated}"
            case 3:
                return f"Sampled hits={self.varint()} draws={self.varint()}"
            case 4:
                return f"Unknown reason_id={self.varint()}"
            case 5:
                owners = [self.text() for _ in range(self.count(self.varint()))]
                return f"Excluded owners={owners}"
            case 6:
                lower = self.number(">d")
                upper = self.number(">d")
                return f"Estimated [{lower:g}, {upper:g}]"
            case 7:
                return "SampleMiss"
            case kind:
                raise ValueError(f"未知测量概率类型: {kind}")

    def flag(self) -> bool:
        flag = self.number(">B")
        if flag not in (0, 1):
            raise ValueError(f"无效的布尔值: {flag}")
        return bool(flag)

    def series(self, read):
        return [read() for _ in range(self.count(self.varint()))]

    def fields(self, read_value, read_key=None):
        if read_key is None:
            read_key = self.text
        entries = {}
        for _ in range(self.count(self.varint())):
            key = read_key()
            if key in entries:
                raise ValueError(f"重复的缓存正文键: {key}")
            entries[key] = read_value()
        return entries

    def path(self):
        return tuple(self.series(lambda: (self.text(), self.text(), self.text(), self.varint())))

    def call(self):
        return self.varint(), self.text(), self.text(), self.path()

    def cause(self):
        return self.varint(), self.text(), self.path(), self.text()

    def sample(self) -> str:
        hits, draws = self.varint(), self.varint()
        if not 0 <= hits <= draws or draws == 0:
            raise ValueError(f"无效的试抽计数: hits={hits} draws={draws}")
        return f"Sampled hits={hits} draws={draws}"

    def finish(self):
        if self.offset != len(self.data):
            raise ValueError(f"偏移 {self.offset} 后仍有正文")


def load_nbt(path: Path) -> tuple[dict, int]:
    raw = path.read_bytes()
    reader = Reader(gzip.decompress(raw))
    if reader.number(">B") != 10:
        raise ValueError("缓存 NBT 根须为 Compound")
    reader.nbt(8)
    value = reader.nbt(10)
    reader.finish()
    return value, len(raw)


def bucket_for(table: str, count: int) -> int:
    value = 0
    for char in table:
        value = (31 * value + ord(char)) & 0xffffffff
    return (value ^ (value >> 16)) % count


def iter_buckets(path: Path):
    """读取可复制的分区及桶头，校验分桶归属和条目键。"""
    if not path.is_dir():
        raise ValueError("路径须指向 loot_cache 目录")
    for area, (version, limit, body_key) in AREAS.items():
        for file in sorted((path / area).glob("bucket-*.dat")):
            try:
                name = BUCKET_FILE.fullmatch(file.name)
                if name is None or not 0 <= (bucket := int(name[1])) < limit:
                    raise ValueError("无效的桶文件名")
                data, disk_bytes = load_nbt(file)
                if (data["format_version"], data["bucket"]) != (version, bucket):
                    raise ValueError(f"分桶头与预期不一致: format_version={data['format_version']} bucket={data['bucket']}")
                entries = data["entries"]
                if not isinstance(entries, list) or not entries:
                    raise ValueError("分桶缺少条目")
                keys = set()
                for entry in entries:
                    table, fingerprint, body = entry["table"], entry["fingerprint"], entry[body_key]
                    if (not RESOURCE_ID.fullmatch(table) or bucket_for(table, limit) != bucket
                            or not isinstance(fingerprint, bytes) or len(fingerprint) != 32
                            or not isinstance(body, bytes) or not body or entry["accessed_at"] < 0
                            or (area == "measurements" and entry["baseline"] not in (0, 1))):
                        raise ValueError("分桶条目格式无效")
                    key = (table, fingerprint)
                    if key in keys:
                        raise ValueError(f"重复的分桶条目: {table} {fingerprint.hex()}")
                    keys.add(key)
                yield area, bucket, entries, disk_bytes
            except (OSError, EOFError, ValueError, KeyError, TypeError) as error:
                raise ValueError(f"{file}: {error}") from error


def read_cache(path: Path):
    print(f"缓存目录 {path}")
    tables = defaultdict(lambda: defaultdict(list))
    buckets = defaultdict(list)
    for area, bucket, entries, disk_bytes in iter_buckets(path):
        buckets[area].append((bucket, len(entries), disk_bytes))
        for entry in entries:
            tables[entry["table"]][area].append((bucket, entry))
    for area, (version, bucket_limit, _) in AREAS.items():
        rows = sorted(buckets[area])
        print(f"{area}  format_version={version}  buckets={len(rows)}/{bucket_limit}")
        for bucket, count, disk_bytes in rows:
            print(f"  bucket={bucket}  entries={count}  disk_bytes={disk_bytes}")
    return tables


def show_entry(area, bucket, entry, show_items):
    body = entry[AREAS[area][2]]
    baseline = f"  baseline={bool(entry['baseline'])}" if area == "measurements" else ""
    print(f"  {area}  bucket={bucket}{baseline}  accessed_at={entry['accessed_at']}  "
          f"body_bytes={len(body)}  fingerprint={entry['fingerprint'].hex()}")
    reader = Reader(body)
    if area == "blackbox":
        modifiers = reader.series(reader.text)
        if not modifiers or len(set(modifiers)) != len(modifiers):
            raise ValueError("黑箱试抽缺少有效的修改器清单")
        items, groups = (reader.fields(reader.sample) for _ in range(2))
        reader.finish()
        print(f"    modifiers={','.join(modifiers)}  items={len(items)}  groups={len(groups)}")
        values = (("item", items), ("group", groups))
    else:
        items, children, groups = (reader.fields(reader.probability) for _ in range(3))
        discoveries = reader.series(reader.text)
        reader.series(reader.text)  # 直接来源。
        for _ in range(2):
            reader.fields(lambda: reader.series(reader.text))
        identities = reader.fields(reader.probability)
        calls = reader.fields(lambda: reader.fields(reader.probability, reader.call))
        causes = reader.fields(lambda: reader.series(reader.cause))
        possible_unlisted = reader.flag()
        excluded_entries = reader.flag()
        reader.finish()
        print(f"    items={len(items)}  children={len(children)}  groups={len(groups)}  discoveries={len(discoveries)}  "
              f"identities={len(identities)}  call_groups={len(calls)}  causes={len(causes)}  "
              f"possible_unlisted={possible_unlisted}  excluded_entries={excluded_entries}")
        values = (("item", items), ("child", children), ("group", groups), ("identity", identities))
    if show_items:
        for kind, records in values:
            for key, probability in sorted(records.items()):
                print(f"    {kind}  {key}  {probability}")


def newest_save(root: Path) -> Path | None:
    files = (file for area in AREAS for file in
             root.glob(f"neoforge/run/saves/*/{CACHE_PATH.as_posix()}/{area}/bucket-*.dat"))
    latest = max(files, key=lambda file: file.stat().st_mtime, default=None)
    return None if latest is None else latest.parent.parent


def main() -> int:
    configure_console()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", help="项目根目录，默认由工具位置定位")
    parser.add_argument("path", nargs="?", type=Path, help="loot_cache 目录，默认读取最新 NeoForge 存档的缓存")
    parser.add_argument("--table", help="展开指定战利品表的条目明细")
    parser.add_argument("--show-items", action="store_true", help="配合 --table 展示逐签名、子表和来源组概率")
    args = parser.parse_args()
    if args.show_items and not args.table:
        parser.error("--show-items 需要 --table")
    path = args.path if args.path is not None else newest_save(repo_root(args.root))
    if path is None:
        parser.error("找不到概率缓存，请传入 loot_cache 目录")

    try:
        tables = read_cache(path)
        for table, areas in sorted(tables.items()):
            summaries = []
            for area, (_, _, body_key) in AREAS.items():
                entries = areas.get(area, ())
                baseline = f"/baselines={sum(bool(entry['baseline']) for _, entry in entries)}" if area == "measurements" else ""
                summaries.append(f"{area}={len(entries)}{baseline}"
                                 f"/body_bytes={sum(len(entry[body_key]) for _, entry in entries)}")
            print(f"{table}  {'  '.join(summaries)}")
        if args.table:
            if args.table not in tables:
                raise ValueError(f"缓存中没有该表: {args.table}")
            print(f"=== {args.table} ===")
            for area, entries in tables[args.table].items():
                for bucket, entry in sorted(entries, key=lambda row: (row[0], row[1]["fingerprint"])):
                    show_entry(area, bucket, entry, args.show_items)
    except (OSError, EOFError, ValueError, KeyError, TypeError) as error:
        print(f"{path}: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
