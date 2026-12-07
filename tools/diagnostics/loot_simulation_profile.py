"""分析按目录代次记录的模拟、缓存、预热与目录编码日志。"""

import argparse
from collections import Counter
import csv
from dataclasses import dataclass, field
from pathlib import Path
import re
import statistics
import sys

_TOOLS_ROOT = Path(__file__).resolve().parents[1]
if str(_TOOLS_ROOT) not in sys.path:
    sys.path.insert(0, str(_TOOLS_ROOT))

from toolslib.cli import configure_console
from toolslib.repo import repo_root

START = re.compile(r"\[catalog-rebuild\] generation=(\d+) tables=(\d+)")
COMPLETION = re.compile(
    r"Loot simulation completed: table=(?P<table>\S+) publication=(?P<publication>\w+) "
    r"environment=\w+ generation=(?P<generation>\d+)(?: input=(?P<input>.+?))?"
    r" samples=(?P<samples>\d+) elapsed_ms=(?P<elapsed_ms>\d+) "
    r"server_active_ms=(?P<active_ms>\d+) server_cpu_ms=(?P<cpu_ms>\d+) "
    r"capture_us=(?P<capture_us>\d+) publish_us=(?P<publish_us>\d+)"
)
DETAILS = re.compile(r"Loot simulation details: table=(\S+) input=")
DRAINED = re.compile(r"Loot simulation queue drained: generation=(\d+) completed=(\d+) failed=(\d+) discarded=(\d+)")
L2_HIT = re.compile(r"Loot measurement L2 hit: table=(\S+) baseline=(true|false) generation=(\d+)")
CACHE_SUMMARY = re.compile(
    r"Loot cache summary: generation=(?P<generation>\d+) l1_only_jobs=(?P<l1_jobs>\d+) "
    r"l1_only_baseline_jobs=(?P<l1_baselines>\d+) l1_reused_observations=(?P<l1_hits>\d+) "
    r"l2_hits=(?P<l2_hits>\d+) l2_baseline_hits=(?P<l2_baselines>\d+)"
)
PREWARM = re.compile(r"Prewarm pending=(\d+), baseline queued=(\d+), L2 hits=(\d+), L2 baseline hits=(\d+)")
CATALOG = re.compile(r"(?:Frozen archaeology catalog|Loot catalog build): generation=(\d+)")
QUEUED_CATALOG = re.compile(r"Queued archaeology catalog: ticket=\d+ generation=(\d+)")
DIRECTORY = re.compile(r"Archaeology (?:catalog encoding|catalog client|table detail disk cache hit): .+")
COUNTERS = re.compile(r"\b([\w]+)=(\d+)(?=\s|,|$)")
MEASUREMENTS = ("samples", "elapsed_ms", "active_ms", "cpu_ms", "capture_us", "publish_us")
OBSERVATION = {
    "observation_hits": "l1_hits",
    "observation_misses": "l1_misses",
    "observation_read_mismatch": "l1_read_mismatch",
    "observation_uncacheable": "l1_uncacheable",
    "observation_evidence_codec_failures": "l1_evidence_codec_failures",
    "observation_oversized": "l1_oversized",
    "observation_staging_refusals": "l1_staging_refusals",
    "observation_staged_bytes": "l1_staged_bytes",
    "observation_lookup_us": "l1_lookup_us",
    "native_evaluations": "native_evaluations",
    "native_evaluation_us": "native_evaluation_us",
}
FIELDS = ("table", *MEASUREMENTS, "line", "source", "l2_hits", *OBSERVATION.values())


@dataclass
class Generation:
    rows: list[dict] = field(default_factory=list)
    evidence: list[tuple[int, str]] = field(default_factory=list)
    completions: int = 0
    drains: list[tuple[int, int, int]] = field(default_factory=list)
    l2_scenario_hits: int = 0
    cache: Counter[str] = field(default_factory=Counter)
    observation: Counter[str] = field(default_factory=Counter)
    prewarm: list[str] = field(default_factory=list)
    catalog: list[str] = field(default_factory=list)


@dataclass
class Profile:
    generations: dict[str, Generation] = field(default_factory=dict)
    rebuilds: list[tuple[str, int, int]] = field(default_factory=list)
    directory: list[tuple[int, str, str]] = field(default_factory=list)


def scan_log(path: Path) -> Profile:
    profile = Profile()
    current = None
    last_completion = None
    with path.open(encoding="utf-8-sig") as source:
        for number, line in enumerate(source, 1):
            line = line.rstrip("\r\n")
            if start := START.search(line):
                current = start[1]
                profile.rebuilds.append((current, int(start[2]), number))
                generation = profile.generations.setdefault(current, Generation())
                last_completion = None
            elif completed := COMPLETION.search(line):
                current = completed["generation"]
                generation = profile.generations.setdefault(current, Generation())
                generation.completions += 1
                row = None
                if completed["publication"] == "BASELINE":
                    row = {key: int(completed[key]) for key in MEASUREMENTS}
                    row.update(table=completed["table"], line=number, source="worker", l2_hits=0)
                    generation.rows.append(row)
                last_completion = (current, completed["table"], completed["input"], row)
            elif details := DETAILS.search(line):
                if last_completion is None:
                    continue
                generation_id, table, input_key, row = last_completion
                if details[1] != table or input_key is not None and not line[details.end():].startswith(input_key + " "):
                    continue
                generation = profile.generations[generation_id]
                counters = dict(COUNTERS.findall(line))
                observation = {name: int(counters[key]) for key, name in OBSERVATION.items() if key in counters}
                generation.observation.update(observation)
                if row is not None:
                    row.update(observation)
                last_completion = None
            elif drained := DRAINED.search(line):
                generation = profile.generations.setdefault(drained[1], Generation())
                generation.drains.append(tuple(map(int, drained.groups()[1:])))
                last_completion = None
            elif hit := L2_HIT.search(line):
                current = hit[3]
                generation = profile.generations.setdefault(current, Generation())
                if hit[2] == "true":
                    generation.rows.append(dict(table=hit[1], line=number, source="l2", l2_hits=1,
                                                samples=0, native_evaluations=0))
                else:
                    generation.l2_scenario_hits += 1
            elif summary := CACHE_SUMMARY.search(line):
                current = summary['generation']
                generation = profile.generations.setdefault(current, Generation())
                generation.cache.update({key: int(count) for key, count in summary.groupdict().items()
                                         if key != 'generation'})
            elif (status := PREWARM.search(line)) and current is not None:
                generation = profile.generations[current]
                generation.prewarm.append(status[0])
            elif catalog := CATALOG.search(line):
                current = catalog[1]
                generation = profile.generations.setdefault(current, Generation())
                generation.catalog.append(line[catalog.start():])
            elif queued := QUEUED_CATALOG.search(line):
                generation = profile.generations.setdefault(queued[1], Generation())
                generation.catalog.append(line[queued.start():])
            elif directory := DIRECTORY.search(line):
                profile.directory.append((number, line, directory[0]))
                continue
            else:
                continue
            generation.evidence.append((number, line))
    return profile


def select_round(profile: Profile, round_number: str) -> tuple[str, Generation, int | None]:
    if round_number == "session":
        if not profile.generations:
            raise ValueError("日志缺少服务端目录代次")
        generation_id = max(profile.generations, key=int)
        return generation_id, profile.generations[generation_id], None
    if not profile.rebuilds:
        raise ValueError("日志缺少目录重建标记，可用 --round session 分析启动或重载")
    index = len(profile.rebuilds) - 1 if round_number == "last" else int(round_number) - 1
    if not 0 <= index < len(profile.rebuilds):
        raise ValueError(f"轮次超出范围，日志包含 {len(profile.rebuilds)} 轮")
    generation_id, tables, start_line = profile.rebuilds[index]
    chosen = profile.generations[generation_id]
    cached_baselines = chosen.cache['l1_baselines'] + chosen.cache['l2_baselines']
    if (len(chosen.rows) + cached_baselines > tables or len({row["table"] for row in chosen.rows}) != len(chosen.rows)
            or sum(batch[0] for batch in chosen.drains) != chosen.completions
            or any(failed or discarded for _, failed, discarded in chosen.drains)
            or not (cached_baselines or any(row["line"] > start_line for row in chosen.rows))):
        raise ValueError(f"第 {index + 1} 轮缺少完整队列批次或含有重复表")
    return generation_id, chosen, index + 1


def read_round(log_path, round_number):
    """供模拟基准读取命令轮次、逐表数据和原始证据。"""
    _, chosen, index = select_round(scan_log(log_path), round_number)
    return chosen.rows, [line for _, line in chosen.evidence], index


def write_csv(path, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as output:
        writer = csv.DictWriter(output, fieldnames=FIELDS, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def render(rows, baseline, round_number, generation_id, cache):
    cpu = [row["cpu_ms"] for row in rows if "cpu_ms" in row]
    total = sum(cpu)
    share = f"{sum(sorted(cpu, reverse=True)[:3]) / total:.1%}" if total else "未计量"
    median = f"{statistics.median(cpu):g}ms" if cpu else "未计量"
    label = f"重建第 {round_number} 轮" if round_number else "会话"
    l2_baselines = cache['l2_baselines'] + sum(row['l2_hits'] for row in rows)
    baseline_count = len(rows) + cache['l1_baselines'] + cache['l2_baselines']
    lines = [f"{label}（代次 {generation_id}）记录 {baseline_count} 个基准结果，L2 恢复 {l2_baselines} 个。",
             "", f"工作器 CPU 合计 {total if cpu else '未计量'}{'ms' if cpu else ''}，中位数 {median}，最慢三项占 {share}。",
             "CPU 与调度只统计服务端线程切片，任务历时还包括跨 tick 等待、后台求值与发布。", ""]
    if baseline is not None:
        if set(baseline) != {row["table"] for row in rows}:
            raise ValueError("基线 CSV 与本轮的表集合不同")
        lines += ["| 表 | 基线 CPU ms | 本轮 CPU ms | CPU 差值 ms | 来源 |", "|---|---:|---:|---:|---|"]
        for row in sorted(rows, key=lambda entry: int(baseline[entry["table"]]["cpu_ms"] or -1), reverse=True):
            before = baseline[row["table"]]["cpu_ms"]
            cpu_ms = row.get("cpu_ms")
            delta = f"{cpu_ms - int(before):+d}" if cpu_ms and before and int(before) > 0 else "—"
            lines.append(f"| {row['table']} | {before or '—'} | {row.get('cpu_ms', '—')} | {delta} | {row['source']} |")
    else:
        columns = (*MEASUREMENTS, "l1_hits", "native_evaluations")
        lines += ["| 表 | 来源 | 抽样次数 | 任务历时 ms | 调度 ms | CPU ms | 捕获 µs | 发布 µs | L1 命中 | 原生求值 |",
                  "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|"]
        for row in sorted(rows, key=lambda entry: (-entry.get("cpu_ms", -1), entry["table"])):
            values = " | ".join(str(row.get(key, "—")) for key in columns)
            lines.append(f"| {row['table']} | {row['source']} | {values} |")
    return lines


def render_diagnostics(chosen, profiles):
    scenario_hits = chosen.l2_scenario_hits + chosen.cache['l2_hits'] - chosen.cache['l2_baselines']
    lines = ["", "## 缓存、惰性预热与目录", "",
             f"- 工作队列排空批次 {len(chosen.drains)}，工作器完成 {chosen.completions} 项，"
             f"失败 {sum(batch[1] for batch in chosen.drains)}，丢弃 {sum(batch[2] for batch in chosen.drains)}，"
             f"非基准 L2 命中 {scenario_hits} 次。"]
    if chosen.cache:
        lines.append(f"- L1 缓存组装 {chosen.cache['l1_jobs']} 项，其中基准 {chosen.cache['l1_baselines']} 项，"
                     f"复用原始观测 {chosen.cache['l1_hits']} 次。")
    if chosen.prewarm:
        lines.append(f"- 最近一次状态采样 {chosen.prewarm[-1]}")
    else:
        lines.append("- 预热待处理与已入队数量来自 usb journal catalog status 的日志采样。")
    if chosen.observation:
        counts = " ".join(f"{key}={value}" for key, value in chosen.observation.items())
        lines.append(f"- 基准与场景工作器的详细日志合计 {counts}")
    lines.extend(f"- {entry}" for entry in chosen.catalog)
    for label, profile in profiles:
        if profile.directory:
            lines.extend(("", f"### {label}整份日志中的目录事件", ""))
            lines.extend(f"- {entry}" for _, _, entry in profile.directory)
    return lines


def main():
    configure_console()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", help="项目根目录，默认由工具位置定位")
    parser.add_argument("--log", type=Path, help="服务端或单人日志，默认 neoforge/run/logs/latest.log")
    parser.add_argument("--client-log", type=Path, help="额外读取独立客户端的目录阶段及详情缓存日志")
    parser.add_argument("--round", default="last", help="重建轮次（从 1 开始或 last），session 表示日志中最新代次")
    parser.add_argument("--baseline", type=Path, help="逐表 CSV 基线")
    parser.add_argument("--csv", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, help="保存所选代次和目录诊断的原始日志行")
    args = parser.parse_args()
    log_path = args.log if args.log is not None else repo_root(args.root) / "neoforge/run/logs/latest.log"
    try:
        inputs = {path.resolve() for path in (log_path, args.client_log) if path is not None}
        outputs = [path.resolve() for path in (args.csv, args.report, args.evidence) if path is not None]
        if inputs.intersection(outputs) or len(set(outputs)) != len(outputs):
            raise ValueError("CSV、报告和证据路径须各自独立，并与日志输入分开")
        profile = scan_log(log_path)
        generation_id, chosen, round_number = select_round(profile, args.round)
        profiles = [("主日志", profile)]
        if args.client_log is not None and args.client_log.resolve() != log_path.resolve():
            profiles.append(("客户端", scan_log(args.client_log)))
        baseline = None
        if args.baseline:
            with args.baseline.open(encoding="utf-8-sig", newline="") as source:
                baseline = {row["table"]: row for row in csv.DictReader(source)}
        lines = render(chosen.rows, baseline, round_number, generation_id, chosen.cache)
        lines.extend(render_diagnostics(chosen, profiles))
        write_csv(args.csv, chosen.rows)
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
        if args.evidence:
            logs = [line for _, line in sorted(chosen.evidence + [(n, line) for n, line, _ in profile.directory])]
            for label, extra in profiles[1:]:
                logs.extend([f"=== {label} ===", *(line for _, line, _ in extra.directory)])
            args.evidence.parent.mkdir(parents=True, exist_ok=True)
            args.evidence.write_text("\n".join(logs) + "\n", encoding="utf-8", newline="\n")
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f"{error}\n")
    print(lines[0])
    print(f"CSV: {args.csv}\n报告: {args.report}")


if __name__ == "__main__":
    main()
