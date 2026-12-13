#!/usr/bin/env python3
"""Turns OBS_WORK lines from navigation workload logs into CSV, JSON and a Markdown table.

Usage:
    python3 benchmarks/tools/summarize_workload.py OUT_DIR LOG [LOG ...]

Rows are grouped by (count, mode, phase); each metric reports the median, minimum and maximum
across runs. Only the Python standard library is used.
"""
import csv
import json
import os
import re
import statistics
import sys

LINE = re.compile(r"OBS_WORK (\d.*)$")
HEADER = re.compile(r"OBS_WORK (count,.*)$")
TEXT = {"mode", "phase", "run", "limits"}


def parse(paths):
    columns, rows = None, []
    for path in paths:
        fallback = os.path.splitext(os.path.basename(path))[0]
        with open(path, encoding="utf-8", errors="replace") as handle:
            for raw in handle:
                header = HEADER.search(raw.rstrip())
                if header:
                    columns = header.group(1).split(",")
                    continue
                match = LINE.search(raw.rstrip())
                if not match or columns is None:
                    continue
                row = dict(zip(columns, match.group(1).split(",")))
                for key, value in list(row.items()):
                    if key not in TEXT:
                        row[key] = float(value)
                row["count"] = int(row["count"])
                # Runs with non-default scheduler limits form their own group, e.g. "learnerlib@4000000/512".
                if row.get("limits") not in (None, "", "default"):
                    row["phase"] = row["phase"] + "@" + row["limits"]
                if row.get("run") in (None, "", "local"):
                    row["run"] = fallback
                rows.append(row)
    return columns, rows


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    out_dir, logs = sys.argv[1], sys.argv[2:]
    columns, rows = parse(logs)
    if not rows:
        sys.exit("No OBS_WORK result lines found")
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "workload_runs.csv"), "w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=columns, extrasaction="ignore")
        writer.writeheader()
        writer.writerows(rows)
    groups = {}
    for row in rows:
        groups.setdefault((row["count"], row["mode"], row["phase"]), []).append(row)
    order = {"none": 0, "learnerlib": 1, "pathnav": 2, "vanilla": 3}
    summary = []
    for key in sorted(groups, key=lambda k: (k[1], k[0], order.get(k[2].split("@")[0], 9), k[2])):
        items = groups[key]
        entry = {"count": key[0], "mode": key[1], "phase": key[2], "runs": len(items)}
        for metric in columns:
            if metric in TEXT or metric == "count":
                continue
            values = [item[metric] for item in items]
            entry[metric] = {"median": statistics.median(values), "min": min(values), "max": max(values)}
        summary.append(entry)
    with open(os.path.join(out_dir, "workload_summary.json"), "w", encoding="utf-8") as handle:
        json.dump(summary, handle, indent=2)

    shown = ["tick_mean_ms", "tick_p95_ms", "tick_p99_ms", "ai_mean_ms", "server_cpu_ms", "allocated_mb",
             "goals", "arrivals", "blocked", "searches", "polled"]
    if "dec_p10" in columns:
        shown += ["decisions", "late_serves", "deferred_ticks", "dec_min", "dec_p10", "dec_p50", "starved",
                  "arrive_p50", "arrive_p95", "waiting_mean", "oldest_wait", "retained_mb", "serve_limit_mean", "wall_walking", "wall_waiting", "wall_planning", "wall_done", "wall_blocked", "crowded_pct", "stuck", "overlap_walking_pct", "overlap_standing_pct", "overlap_into_standing_pct", "overlap_same_group_pct", "overlap_standing_waiting", "overlap_standing_planning", "overlap_standing_done", "route_timeouts", "route_invalidated", "route_repairs", "cardinal_retries"]
    print("| Mode | Entities | Phase | Runs | " + " | ".join(shown) + " |")
    print("|---|---:|---|---:|" + "---:|" * len(shown))
    for entry in summary:
        cells = []
        for metric in shown:
            value = entry.get(metric, {}).get("median")
            cells.append("n/a" if value is None else (f"{value:.0f}" if value >= 100 else f"{value:.4f}"))
        print(f"| {entry['mode']} | {entry['count']} | {entry['phase']} | {entry['runs']} | " + " | ".join(cells) + " |")


if __name__ == "__main__":
    main()
