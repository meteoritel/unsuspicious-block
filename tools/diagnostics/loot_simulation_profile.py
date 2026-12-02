"""解析 catalog rebuild 热运行基准日志，保留逐表观测数据并生成 CPU 对照表。"""

import argparse
import csv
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
    r"environment=\w+ generation=(?P<generation>\d+) samples=(?P<samples>\d+) elapsed_ms=(?P<elapsed_ms>\d+) "
    r"server_active_ms=(?P<active_ms>\d+) server_cpu_ms=(?P<cpu_ms>\d+) "
    r"capture_us=(?P<capture_us>\d+) publish_us=(?P<publish_us>\d+)"
)
DRAINED = re.compile(r"Loot simulation queue drained: generation=(\d+) completed=(\d+) failed=(\d+) discarded=(\d+)")
MEASUREMENTS = ("samples", "elapsed_ms", "active_ms", "cpu_ms", "capture_us", "publish_us")
FIELDS = ("table", *MEASUREMENTS, "line")


# 只接受命令触发且完整结束的轮次，拒绝混入启动期、截断轮次或重复表。
def read_round(log_path, round_number):
    rounds = []
    current = None
    for number, line in enumerate(log_path.read_text(encoding="utf-8-sig").splitlines(), 1):
        start = START.search(line)
        if start:
            current = {"generation": start[1], "tables": int(start[2]), "rows": [],
                       "evidence": [line], "completed": 0, "complete": False}
            rounds.append(current)
            continue
        if current is None:
            continue
        drained = DRAINED.search(line)
        if drained and drained[1] == current["generation"]:
            current["evidence"].append(line)
            current["complete"] = int(drained[2]) == current["completed"] and drained[3] == drained[4] == "0"
            current = None
            continue
        match = COMPLETION.search(line)
        if match and match["generation"] == current["generation"]:
            current["evidence"].append(line)
            current["completed"] += 1
            if match["publication"] == "BASELINE":
                row = {key: int(match[key]) for key in MEASUREMENTS}
                current["rows"].append(dict(row, table=match["table"], line=number))
    if not rounds:
        raise ValueError("Missing catalog rebuild marker in the log")
    index = len(rounds) - 1 if round_number == "last" else int(round_number) - 1
    if not 0 <= index < len(rounds):
        raise ValueError(f"Round index is out of range: the log contains {len(rounds)} rounds")
    chosen = rounds[index]
    rows = chosen["rows"]
    if (not 0 < len(rows) <= chosen["tables"] or not chosen["complete"]
            or len({row["table"] for row in rows}) != len(rows)):
        raise ValueError(f"Round {index + 1} is incomplete or contains duplicate tables")
    return rows, chosen["evidence"], index + 1


def write_csv(path, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as output:
        writer = csv.DictWriter(output, fieldnames=FIELDS)
        writer.writeheader()
        writer.writerows(rows)


# CPU 低分辨率下的 0ms 不表示零成本，不为它计算加速比例。
def render(rows, baseline, round_number):
    cpu = [row["cpu_ms"] for row in rows]
    total = sum(cpu)
    top_three = sum(sorted(cpu, reverse=True)[:3])
    share = f"{top_three / total:.1%}" if total else "不可计算"
    lines = [f"热运行第 {round_number} 轮：{len(rows)} 张表，服务端线程 CPU 合计 {total}ms，"
             f"中位数 {statistics.median(cpu):g}ms，最慢三张占 {share}。", "",
             "CPU 和调度用时只统计服务端线程切片。任务历时包含跨 tick 等待、后台求值和最终发布。", ""]
    if baseline:
        if set(baseline) != {row["table"] for row in rows}:
            raise ValueError("Baseline and candidate rounds contain different loot tables")
        lines += ["| 表 | 基线 CPU ms | 本轮 CPU ms | CPU 差值 ms |", "|---|---:|---:|---:|"]
        for row in sorted(rows, key=lambda entry: int(baseline[entry["table"]]["cpu_ms"]), reverse=True):
            before = baseline[row["table"]]
            lines.append(f"| {row['table']} | {before['cpu_ms']} | {row['cpu_ms']} | "
                         f"{row['cpu_ms'] - int(before['cpu_ms']):+d} |")
    else:
        lines += ["| 表 | CPU ms | 调度 ms | 任务历时 ms | 捕获 µs | 发布 µs | 抽样次数 |",
                  "|---|---:|---:|---:|---:|---:|---:|"]
        lines += [f"| {row['table']} | {row['cpu_ms']} | {row['active_ms']} | {row['elapsed_ms']} | "
                  f"{row['capture_us']} | {row['publish_us']} | {row['samples']} |"
                  for row in sorted(rows, key=lambda entry: entry["cpu_ms"], reverse=True)]
    return "\n".join(lines) + "\n"


# 输出路径均由调用者指定，不覆盖游戏日志。
def main():
    configure_console()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", help="项目根目录，默认由工具位置定位")
    parser.add_argument("--log", type=Path, default=None, help="日志路径，默认读取 neoforge/run/logs/latest.log")
    parser.add_argument("--round", default="last", help="命令触发的热运行轮次，从 1 开始，默认 last")
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--csv", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, help="可选：保存该轮原始日志行")
    args = parser.parse_args()
    log_path = args.log if args.log is not None else repo_root(args.root) / "neoforge/run/logs/latest.log"
    rows, evidence, round_number = read_round(log_path, args.round)
    baseline = None
    if args.baseline:
        with args.baseline.open(encoding="utf-8-sig", newline="") as source:
            baseline = {row["table"]: row for row in csv.DictReader(source)}
    report = render(rows, baseline, round_number)
    write_csv(args.csv, rows)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(report, encoding="utf-8")
    if args.evidence:
        args.evidence.parent.mkdir(parents=True, exist_ok=True)
        args.evidence.write_text("\n".join(evidence) + "\n", encoding="utf-8")
    print(report.splitlines()[0])
    print(f"CSV: {args.csv}\n报告: {args.report}")


if __name__ == "__main__":
    main()
