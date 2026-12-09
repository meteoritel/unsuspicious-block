#!/usr/bin/env python3
"""读取战利品概率缓存的提交清单与 L1/L2 分片。"""

import argparse
from collections import defaultdict
import gzip
import json
from pathlib import Path
import struct
import sys
from uuid import UUID

_TOOLS_ROOT = Path(__file__).resolve().parents[1]
if str(_TOOLS_ROOT) not in sys.path:
    sys.path.insert(0, str(_TOOLS_ROOT))

from toolslib.cli import configure_console
from toolslib.repo import repo_root

MANIFEST = "manifest.dat"
CACHE_PATH = Path("data/unsuspiciousblock/loot_cache")
MANIFEST_VERSION = 1
# 与 LootObservationShard、LootMeasurementShard 的账本公式一致。
LAYERS = {"l1": (2, "evidence", 192), "l2": (2, "measurement", 160)}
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
        raise ValueError("无效的测量 VarInt")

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
                reference = self.varint() if self.number(">B") else None
                excluded = [self.text() for _ in range(self.count(self.varint()))]
                span = self.interval() if self.number(">B") else None
                return f"Baseline {baseline} reference_id={reference} excluded={excluded} range={span}"
            case 3:
                return f"Sampled hits={self.varint()} draws={self.varint()}"
            case 4:
                return f"Unknown reason_id={self.varint()}"
            case 5:
                return "Excluded"
            case 6:
                lower = self.number(">d")
                upper = self.number(">d")
                return f"Estimated [{lower:g}, {upper:g}]"
            case kind:
                raise ValueError(f"未知 L2 概率类型: {kind}")

    def probabilities(self) -> dict[str, str]:
        return {self.text(): self.probability() for _ in range(self.count(self.varint()))}


def load_nbt(path: Path) -> tuple[dict, int]:
    raw = path.read_bytes()
    reader = Reader(gzip.decompress(raw))
    if reader.number(">B") != 10:
        raise ValueError(f"{path}: 缓存 NBT 根须为 Compound")
    reader.nbt(8)
    return reader.nbt(10), len(raw)


def read_cache(path: Path):
    manifest, manifest_disk_bytes = load_nbt(path)
    if manifest["format_version"] != MANIFEST_VERSION:
        raise ValueError(f"未知清单版本: {manifest['format_version']}")
    print(f"清单 {path}  format_version={manifest['format_version']}  manifest_disk_bytes={manifest_disk_bytes}")
    records = manifest["shards"]
    unknown_layers = {record["area"] for record in records} - LAYERS.keys()
    if unknown_layers:
        raise ValueError(f"未知缓存分区: {', '.join(sorted(unknown_layers))}")
    ledger = sum(record["bytes"] for record in records)
    if ledger != manifest["total_bytes"]:
        raise ValueError(f"清单账本不一致: total_bytes={manifest['total_bytes']}  shards={ledger}")
    print(f"提交分片账本 total_bytes={ledger}")
    tables = defaultdict(lambda: defaultdict(list))
    for area, (supported_version, body_key, overhead) in LAYERS.items():
        shards = sorted((record for record in records if record["area"] == area), key=lambda record: record["bucket"])
        versions = sorted({record["format_version"] for record in shards})
        print(f"{area.upper()}  format_versions={versions}  supported_version={supported_version}  "
              f"shards={len(shards)}  ledger_bytes={sum(record['bytes'] for record in shards)}")
        seen_buckets = set()
        disk_total = 0
        for record in shards:
            bucket = record["bucket"]
            revision = UUID(bytes=record["revision"])
            version = record["format_version"]
            if not 0 <= bucket < 64 or bucket in seen_buckets:
                raise ValueError(f"{area}/{bucket}: 无效或重复的桶")
            if version != supported_version:
                raise ValueError(f"{area}/{bucket}: 不支持的分片版本 {version}")
            seen_buckets.add(bucket)
            shard_path = path.parent / area / f"{bucket}-{revision}.dat"
            shard, disk_bytes = load_nbt(shard_path)
            if (shard["bucket"], shard["revision"], shard["format_version"]) != (bucket, record["revision"], version):
                raise ValueError(f"{shard_path}: 分片头与清单不一致")
            entries = shard["entries"]
            size = sum(overhead + len(entry["table"]) + len(entry[body_key]) for entry in entries)
            if size <= 0 or size != record["bytes"]:
                raise ValueError(f"{shard_path}: 分片账本不一致: manifest={record['bytes']}  entries={size}")
            disk_total += disk_bytes
            print(f"  bucket={bucket}  revision={revision}  entries={len(entries)}  "
                  f"ledger_bytes={size}  disk_bytes={disk_bytes}  baseline={bool(record['baseline'])}  "
                  f"accessed_at={record['accessed_at']}")
            for entry in entries:
                tables[entry["table"]][area].append((bucket, entry))
        print(f"  committed_disk_bytes={disk_total}")
    return tables


def show_entry(area, bucket, entry, show_items):
    accessed = f"bucket={bucket}  baseline={bool(entry['baseline'])}  accessed_at={entry['accessed_at']}"
    if area == "l1":
        body = entry["evidence"]
        evidence = json.loads(body)
        print(f"  L1 {accessed}  written_at={entry['written_at']}  body_bytes={len(body)}")
        print(f"    query_digest={entry['query_digest'].hex()}  dependency_digest={entry['dependency_digest'].hex()}")
        print(f"    events={len(evidence['values'])}  discoveries={len(evidence['discoveries'])}  "
              f"cause_targets={len(evidence['causes'])}  unavailable={len(evidence['unavailable'])}  "
              f"excluded_entries={evidence['excluded_entries']}")
        if show_items:
            for value in evidence["values"]:
                event = json.dumps(value["event"], ensure_ascii=False, sort_keys=True)
                print(f"    {event}  {value['probability']}")
            for unavailable in evidence["unavailable"]:
                event = json.dumps(unavailable["event"], ensure_ascii=False, sort_keys=True)
                print(f"    {event}  unavailable={unavailable['reason']}")
        return

    body = entry["measurement"]
    reader = Reader(body)
    items, children, groups = (reader.probabilities() for _ in range(3))
    discoveries = reader.count(reader.varint())
    for _ in range(discoveries):
        reader.text()
    # LootMeasurementCodec 将判定标记放在正文末尾，前缀足够读取概率摘要。
    possible_unlisted, excluded_entries = body[-2:]
    print(f"  L2 {accessed}  body_bytes={len(body)}  fingerprint={entry['fingerprint'].hex()}")
    print(f"    items={len(items)}  children={len(children)}  groups={len(groups)}  discoveries={discoveries}  "
          f"possible_unlisted={bool(possible_unlisted)}  excluded_entries={bool(excluded_entries)}")
    if show_items:
        for kind, values in (("item", items), ("child", children), ("group", groups)):
            for key, probability in sorted(values.items()):
                print(f"    {kind}  {key}  {probability}")


def newest_save(root: Path) -> Path | None:
    candidates = root.glob(f"neoforge/run/saves/*/{CACHE_PATH.as_posix()}/{MANIFEST}")
    return max(candidates, key=lambda path: path.stat().st_mtime, default=None)


def main() -> int:
    configure_console()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", help="项目根目录，默认由工具位置定位")
    parser.add_argument("path", nargs="?", type=Path, help="loot_cache 目录或 manifest.dat，默认读取最新 NeoForge 存档")
    parser.add_argument("--table", help="展开指定战利品表的条目明细")
    parser.add_argument("--show-items", action="store_true", help="配合 --table 展示 L1 事件及 L2 逐签名概率")
    args = parser.parse_args()
    if args.show_items and not args.table:
        parser.error("--show-items 需要 --table")
    path = args.path if args.path is not None else newest_save(repo_root(args.root))
    if path is None:
        parser.error("找不到概率缓存，请传入 loot_cache 目录或 manifest.dat")
    if path.is_dir():
        path /= MANIFEST
    elif path.name != MANIFEST:
        parser.error("路径须指向 loot_cache 目录或 manifest.dat")

    try:
        tables = read_cache(path)
        for table, layers in sorted(tables.items()):
            summaries = []
            for area, (_, body_key, _) in LAYERS.items():
                entries = layers[area]
                summaries.append(f"{area.upper()}={len(entries)}"
                                 f"/baselines={sum(bool(entry['baseline']) for _, entry in entries)}"
                                 f"/body_bytes={sum(len(entry[body_key]) for _, entry in entries)}")
            print(f"{table}  {'  '.join(summaries)}")
        if args.table:
            if args.table not in tables:
                raise ValueError(f"缓存中没有该表: {args.table}")
            print(f"=== {args.table} ===")
            for area, entries in tables[args.table].items():
                for bucket, entry in entries:
                    show_entry(area, bucket, entry, args.show_items)
    except (OSError, EOFError, ValueError, KeyError) as error:
        print(f"{path}: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
