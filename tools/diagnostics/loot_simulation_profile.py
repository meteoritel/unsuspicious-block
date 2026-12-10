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
MEASUREMENT_CACHE = re.compile(
    r"Loot measurement cache: table=(?P<table>\S+) input=(?P<input>.+?) status=(?P<status>hit|miss) "
    r"baseline=(?P<baseline>true|false) generation=(?P<generation>\d+)"
)
CACHE_SUMMARY = re.compile(
    r"Loot cache summary: generation=(?P<generation>\d+) measurement_hits=(?P<measurement_hits>\d+) "
    r"measurement_baseline_hits=(?P<measurement_baseline_hits>\d+) blackbox_hits=(?P<blackbox_hits>\d+)"
    r"(?: measurement_misses=(?P<measurement_misses>\d+))?"
    r"(?: measurement_unfingerprintable=(?P<measurement_unfingerprintable>\d+))?"
)
PREWARM = re.compile(r"Prewarm pending=\d+, baseline queued=\d+, Measurement hits=\d+, measurement baseline hits=\d+")
DELIVERY = re.compile(r"Loot scenario delivery: table=\S+ generation=(\d+) request=\d+ simulation=\w+ status=(\w+) bytes=(\d+)")
ENCODING = re.compile(r"Archaeology catalog encoding: layer=(\w+) scope=.*? bytes=(\d+) sections=\{([^}]*)\}")
CLIENT_STAGE = re.compile(r"Archaeology catalog client: stage=(\w+) .*? elapsed_us=(-?\d+) stage_us=(-?\d+)")
CATALOG = re.compile(r"(?:Frozen archaeology catalog|Loot catalog build): generation=(\d+)")
QUEUED_CATALOG = re.compile(r"Queued archaeology catalog: ticket=\d+ generation=(\d+)")
DIRECTORY = re.compile(r"Archaeology (?:catalog encoding|catalog client|table detail disk cache hit): .+")
COUNTERS = re.compile(r"\b([\w]+)=(\d+)(?=\s|,|$)")
MEASUREMENTS = ("samples", "elapsed_ms", "active_ms", "cpu_ms", "capture_us", "publish_us")
EVALUATION = ("evaluation_us", "sampling_us")
FIELDS = ("table", *MEASUREMENTS, "line", "source", "measurement_hit", *EVALUATION)


@dataclass
class Generation:
    rows: list[dict] = field(default_factory=list)
    evidence: list[tuple[int, str]] = field(default_factory=list)
    completions: int = 0
    drains: list[tuple[int, int, int]] = field(default_factory=list)
    measurement_hits: Counter[str] = field(default_factory=Counter)
    cache: Counter[str] = field(default_factory=Counter)
    evaluation: Counter[str] = field(default_factory=Counter)
    deliveries: Counter[str] = field(default_factory=Counter)
    prewarm: list[str] = field(default_factory=list)
    catalog: list[str] = field(default_factory=list)

    def baseline_hits(self) -> int:
        return max(self.cache["measurement_baseline_hits"], self.measurement_hits["true"])

    def scenario_hits(self) -> int:
        return max(self.cache["measurement_hits"] - self.cache["measurement_baseline_hits"],
                   self.measurement_hits["false"])

    def baseline_results(self) -> int:
        unlisted_hits = max(0, self.baseline_hits() - self.measurement_hits["true"])
        return len(self.rows) + unlisted_hits


@dataclass
class Profile:
    generations: dict[str, Generation] = field(default_factory=dict)
    rebuilds: list[tuple[str, int, int]] = field(default_factory=list)
    directory: list[tuple[int, str, str]] = field(default_factory=list)
    encodings: Counter[str] = field(default_factory=Counter)
    encoding_bytes: Counter[str] = field(default_factory=Counter)
    encoding_sections: dict[str, Counter[str]] = field(default_factory=dict)
    client_stages: dict[str, list[tuple[int, int]]] = field(default_factory=dict)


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
                    row.update(table=completed["table"], line=number, source="worker", measurement_hit=0)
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
                timings = {key: int(counters[key]) for key in EVALUATION if key in counters}
                generation.evaluation.update(timings)
                if row is not None:
                    row.update(timings)
                last_completion = None
            elif drained := DRAINED.search(line):
                generation = profile.generations.setdefault(drained[1], Generation())
                generation.drains.append(tuple(map(int, drained.groups()[1:])))
                last_completion = None
            elif cache_event := MEASUREMENT_CACHE.search(line):
                current = cache_event["generation"]
                generation = profile.generations.setdefault(current, Generation())
                if cache_event["status"] == "hit":
                    baseline = cache_event["baseline"]
                    generation.measurement_hits[baseline] += 1
                    if baseline == "true":
                        generation.rows.append(dict(table=cache_event["table"], line=number,
                                                    source="disk", measurement_hit=1, samples=0))
            elif summary := CACHE_SUMMARY.search(line):
                current = summary['generation']
                generation = profile.generations.setdefault(current, Generation())
                generation.cache.update({key: int(count) for key, count in summary.groupdict().items()
                                         if key != 'generation' and count is not None})
            elif (status := PREWARM.search(line)) and current is not None:
                generation = profile.generations[current]
                generation.prewarm.append(status[0])
            elif catalog := CATALOG.search(line):
                current = catalog[1]
                generation = profile.generations.setdefault(current, Generation())
                generation.catalog.append(line[catalog.start():])
            elif delivery := DELIVERY.search(line):
                generation = profile.generations.setdefault(delivery[1], Generation())
                generation.deliveries[delivery[2]] += 1
            elif queued := QUEUED_CATALOG.search(line):
                generation = profile.generations.setdefault(queued[1], Generation())
                generation.catalog.append(line[queued.start():])
            elif directory := DIRECTORY.search(line):
                profile.directory.append((number, line, directory[0]))
                if encoding := ENCODING.search(line):
                    layer, size, sections = encoding.groups()
                    profile.encodings[layer] += 1
                    profile.encoding_bytes[layer] += int(size)
                    profile.encoding_sections.setdefault(layer, Counter()).update(
                        {key: int(count) for key, count in COUNTERS.findall(sections)})
                elif stage := CLIENT_STAGE.search(line):
                    profile.client_stages.setdefault(stage[1], []).append((int(stage[2]), int(stage[3])))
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
    if (chosen.baseline_results() > tables or len({row["table"] for row in chosen.rows}) != len(chosen.rows)
            or sum(batch[0] for batch in chosen.drains) != chosen.completions
            or any(failed or discarded for _, failed, discarded in chosen.drains)
            or not (chosen.baseline_hits() or any(row["line"] > start_line for row in chosen.rows))):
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


def render(chosen, baseline, round_number, generation_id):
    rows = chosen.rows
    cpu = [row["cpu_ms"] for row in rows if "cpu_ms" in row]
    total = sum(cpu)
    share = f"{sum(sorted(cpu, reverse=True)[:3]) / total:.1%}" if total else "未计量"
    median = f"{statistics.median(cpu):g}ms" if cpu else "未计量"
    label = f"重建第 {round_number} 轮" if round_number else "会话"
    lines = [f"{label}（代次 {generation_id}）记录 {chosen.baseline_results()} 个基准结果，"
             f"磁盘恢复 {chosen.baseline_hits()} 个。",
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
        columns = (*MEASUREMENTS, *EVALUATION)
        lines += ["| 表 | 来源 | 抽样次数 | 任务历时 ms | 调度 ms | CPU ms | 捕获 µs | 发布 µs | 求值 µs | 抽样 µs |",
                  "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|"]
        for row in sorted(rows, key=lambda entry: (-entry.get("cpu_ms", -1), entry["table"])):
            values = " | ".join(str(row.get(key, "—")) for key in columns)
            lines.append(f"| {row['table']} | {row['source']} | {values} |")
    return lines


def render_diagnostics(chosen, profiles):
    cache_extra = ""
    if "measurement_misses" in chosen.cache or "measurement_unfingerprintable" in chosen.cache:
        cache_extra = (f"，测量未命中 {chosen.cache['measurement_misses']} 次，"
                       f"无指纹跳过 {chosen.cache['measurement_unfingerprintable']} 次")
    lines = ["", "## 缓存、惰性预热与目录", "",
             f"- 工作队列排空批次 {len(chosen.drains)}，工作器完成 {chosen.completions} 项，"
             f"失败 {sum(batch[1] for batch in chosen.drains)}，丢弃 {sum(batch[2] for batch in chosen.drains)}，"
             f"非基准测量磁盘命中 {chosen.scenario_hits()} 次，"
             f"黑箱试抽磁盘命中 {chosen.cache['blackbox_hits']} 次{cache_extra}。"]
    if chosen.prewarm:
        lines.append(f"- 最近一次状态采样 {chosen.prewarm[-1]}")
    else:
        lines.append("- 预热待处理与已入队数量来自 usb journal catalog status 的日志采样。")
    if chosen.evaluation:
        counts = " ".join(f"{key}={value}" for key, value in chosen.evaluation.items())
        lines.append(f"- 基准与场景工作器的求值与抽样耗时合计 {counts}")
    if chosen.deliveries:
        counts = " ".join(f"{status}={count}" for status, count in sorted(chosen.deliveries.items()))
        lines.append(f"- 场景测量按状态投递 {counts}")
    lines.extend(f"- {entry}" for entry in chosen.catalog)
    for label, profile in profiles:
        if profile.directory:
            lines.extend(("", f"### {label}整份日志中的目录事件", ""))
            for layer, count in sorted(profile.encodings.items()):
                sections = " ".join(f"{name}={size}" for name, size in sorted(profile.encoding_sections[layer].items()))
                lines.append(f"- {layer} 编码 {count} 次，原始正文共 {profile.encoding_bytes[layer]} B，分段 {sections}")
            for stage, times in sorted(profile.client_stages.items()):
                elapsed, duration = zip(*times)
                lines.append(f"- {stage} 相对时间 {min(elapsed)}–{max(elapsed)} µs，阶段耗时 {min(duration)}–{max(duration)} µs")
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
        lines = render(chosen, baseline, round_number, generation_id)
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
