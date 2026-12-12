#!/usr/bin/env python3
"""Turns OBS_BENCH lines from one or more server logs into machine-readable results.

Usage:
    python3 benchmarks/tools/summarize_scheduler.py OUT_DIR LOG [LOG ...]

Writes OUT_DIR/scheduler_runs.csv (one row per run, count and mode) and
OUT_DIR/scheduler_summary.json (median and spread across runs, plus the paired
managed-minus-inactive difference computed inside each run). Prints a Markdown
table of the summary. Only the Python standard library is used.
"""
import csv
import json
import os
import re
import statistics
import sys

LINE = re.compile(r"OBS_BENCH (\d.*)$")
ENV = re.compile(r"OBS_ENV (.*)$")
BASE_COLUMNS = [
    "count", "managed", "tick_mean_ms", "tick_median_ms", "tick_p95_ms", "tick_p99_ms",
    "ai_mean_ms", "ai_median_ms", "ai_p95_ms", "ai_p99_ms", "callbacks", "deferred_ticks",
]
EXTRA_COLUMNS = ["tick_max_ms", "server_cpu_ms", "allocated_mb", "gc_count", "gc_ms", "heap_used_mb", "run"]
METRICS = [
    "tick_mean_ms", "tick_median_ms", "tick_p95_ms", "tick_p99_ms", "tick_max_ms",
    "ai_mean_ms", "ai_p99_ms", "server_cpu_ms", "allocated_mb", "gc_count", "gc_ms", "heap_used_mb",
    "callbacks", "deferred_ticks",
]


def parse(paths):
    rows, envs = [], []
    for index, path in enumerate(paths):
        fallback_run = os.path.splitext(os.path.basename(path))[0] or f"log{index}"
        with open(path, encoding="utf-8", errors="replace") as handle:
            for raw in handle:
                env = ENV.search(raw)
                if env:
                    envs.append(dict(item.split("=", 1) for item in env.group(1).split() if "=" in item))
                    continue
                match = LINE.search(raw.rstrip())
                if not match:
                    continue
                values = match.group(1).split(",")
                columns = BASE_COLUMNS + EXTRA_COLUMNS[: max(0, len(values) - len(BASE_COLUMNS))]
                row = dict(zip(columns, values))
                row.setdefault("run", fallback_run)
                if row["run"] in ("", "local"):
                    row["run"] = fallback_run
                row["count"] = int(row["count"])
                row["managed"] = row["managed"].strip().lower() == "true"
                for key in columns:
                    if key not in ("count", "managed", "run"):
                        row[key] = float(row[key])
                rows.append(row)
    return rows, envs


def summarize(rows):
    groups = {}
    for row in rows:
        groups.setdefault((row["count"], row["managed"]), []).append(row)
    summary = []
    for (count, managed), items in sorted(groups.items()):
        entry = {"count": count, "managed": managed, "runs": len(items)}
        for metric in METRICS:
            values = [item[metric] for item in items if metric in item]
            if values:
                entry[metric] = {
                    "median": statistics.median(values),
                    "min": min(values),
                    "max": max(values),
                }
        summary.append(entry)
    paired = []
    by_run = {}
    for row in rows:
        by_run.setdefault((row["run"], row["count"]), {})[row["managed"]] = row
    deltas = {}
    for (run, count), modes in by_run.items():
        if True in modes and False in modes:
            for metric in ("tick_mean_ms", "tick_p95_ms", "tick_p99_ms", "server_cpu_ms", "allocated_mb"):
                if metric in modes[True] and metric in modes[False]:
                    deltas.setdefault((count, metric), []).append(modes[True][metric] - modes[False][metric])
    for (count, metric), values in sorted(deltas.items()):
        paired.append({"count": count, "metric": metric, "runs": len(values),
                       "median_delta": statistics.median(values), "min": min(values), "max": max(values)})
    return summary, paired


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    out_dir, logs = sys.argv[1], sys.argv[2:]
    rows, envs = parse(logs)
    if not rows:
        sys.exit("No OBS_BENCH result lines found")
    os.makedirs(out_dir, exist_ok=True)
    columns = BASE_COLUMNS + EXTRA_COLUMNS
    with open(os.path.join(out_dir, "scheduler_runs.csv"), "w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=columns, extrasaction="ignore")
        writer.writeheader()
        writer.writerows(rows)
    summary, paired = summarize(rows)
    with open(os.path.join(out_dir, "scheduler_summary.json"), "w", encoding="utf-8") as handle:
        json.dump({"environments": envs, "summary": summary, "paired_managed_minus_inactive": paired}, handle, indent=2)

    def cell(entry, metric):
        value = entry.get(metric)
        return "n/a" if value is None else f"{value['median']:.4f}"

    print("| Entities | Agents | Runs | MSPT mean | MSPT p95 | MSPT p99 | Max tick | AI mean | AI p99 | Server CPU ms | Alloc MB | GC |")
    print("|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for entry in summary:
        print(f"| {entry['count']} | {'on' if entry['managed'] else 'off'} | {entry['runs']} | "
              + " | ".join(cell(entry, metric) for metric in (
                  "tick_mean_ms", "tick_p95_ms", "tick_p99_ms", "tick_max_ms", "ai_mean_ms", "ai_p99_ms",
                  "server_cpu_ms", "allocated_mb", "gc_count")) + " |")


if __name__ == "__main__":
    main()
