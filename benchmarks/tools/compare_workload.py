#!/usr/bin/env python3
"""Paired comparison of two builds from interleaved navigation workload runs.

Usage:
    python3 benchmarks/tools/compare_workload.py OUT_DIR LOG [LOG ...]

Each OBS_WORK line's run label is "<side>-r<round>", where side is "base" or "cand". For every
(count, mode, phase) and metric the script pairs base and candidate of the same round, reports both
medians and the median of the per-round relative change, plus its smallest and largest value, so
the spread between rounds stays visible. Writes compare.json and compare.md; standard library only.
"""
import json
import os
import statistics
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from summarize_workload import parse  # noqa: E402

METRICS = [
    ("tick_mean_ms", "MSPT mean"), ("tick_p99_ms", "MSPT p99"), ("ai_mean_ms", "AI mean ms"),
    ("ai_p99_ms", "AI p99 ms"), ("server_cpu_ms", "Server CPU ms"), ("allocated_mb", "Alloc MB"),
    ("searches", "Searches"), ("polled", "Nodes polled"), ("samples", "Samples"),
    ("goals", "Goals"), ("arrivals", "Arrivals"), ("blocked", "Blocked"),
    ("entity_ms", "Pig tick ms"), ("walked", "Walked"), ("wall_ticks", "Wall ticks"), ("wall_moving", "Wall moving"),
    ("chunk_lookups", "Chunk lookups"), ("chunk_hits", "Chunk hits"),
    ("steer_ms", "Steer ms"), ("steer_visited", "Steer visits"), ("steered", "Steered"),
    ("plan_evals", "Plan evals"), ("reval_lookups", "Reval lookups"), ("reval_evals", "Reval evals"),
    ("decisions", "Decisions"), ("late_serves", "Late serves"), ("deferred_ticks", "Backlogged ticks"),
    ("dec_p10", "Decisions p10/agent"), ("starved", "Agents without decision"),
    ("arrive_p50", "Arrival ticks p50"), ("arrive_p95", "Arrival ticks p95"),
    ("waiting_mean", "Due agents left per tick"), ("oldest_wait", "Longest wait ticks"), ("retained_mb", "Retained heap MB"), ("serve_limit_mean", "Serve limit per tick"), ("wall_walking", "Wall: walking"), ("wall_waiting", "Wall: waiting"), ("wall_planning", "Wall: planning"), ("wall_done", "Wall: done"), ("wall_blocked", "Wall: blocked"), ("crowded_pct", "Pigs overlapping %"), ("stuck", "Stuck agents"), ("overlap_walking_pct", "Overlap: walking %"), ("overlap_standing_pct", "Overlap: standing %"), ("overlap_into_standing_pct", "Walking overlaps into a standing pig %"), ("overlap_same_group_pct", "Overlaps within one converge group %"), ("route_timeouts", "Waypoint timeouts"), ("route_invalidated", "Routes found blocked"), ("route_repairs", "Local repairs"), ("cardinal_retries", "Cardinal retries"), ("held_skips", "Held waypoints passed"), ("held_waits", "Held waypoint waits"),
]


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    out_dir, logs = sys.argv[1], sys.argv[2:]
    _, rows = parse(logs)
    paired = {}
    for row in rows:
        side, _, round_label = row["run"].partition("-")
        if side not in ("base", "cand") or not round_label:
            continue
        key = (row["count"], row["mode"], row["phase"])
        paired.setdefault(key, {}).setdefault(round_label, {})[side] = row
    if not paired:
        sys.exit("No base/cand OBS_WORK lines found")
    results = []
    for key in sorted(paired):
        rounds = [r for r in paired[key].values() if "base" in r and "cand" in r]
        if not rounds:
            continue
        entry = {"count": key[0], "mode": key[1], "phase": key[2], "rounds": len(rounds), "metrics": {}}
        for metric, _ in METRICS:
            if metric not in rounds[0]["base"]:
                continue
            base = [r["base"][metric] for r in rounds]
            cand = [r["cand"][metric] for r in rounds]
            changes = [100.0 * (c - b) / b for b, c in zip(base, cand) if b]
            entry["metrics"][metric] = {
                "base_median": statistics.median(base), "cand_median": statistics.median(cand),
                "change_pct_median": statistics.median(changes) if changes else None,
                "change_pct_min": min(changes) if changes else None,
                "change_pct_max": max(changes) if changes else None,
            }
        results.append(entry)
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "compare.json"), "w", encoding="utf-8") as handle:
        json.dump(results, handle, indent=2)
    lines = ["| Agents | Mode | Rounds | " + " | ".join(label for _, label in METRICS) + " |",
             "|---:|---|---:|" + "---:|" * len(METRICS)]
    for entry in results:
        cells = []
        for metric, _ in METRICS:
            m = entry["metrics"].get(metric)
            if m is None:
                cells.append("")
                continue
            if m["change_pct_median"] is None:
                cells.append(f"{m['base_median']:g} → {m['cand_median']:g}")
            else:
                cells.append(f"{m['base_median']:.4g} → {m['cand_median']:.4g} ({m['change_pct_median']:+.1f}%, "
                             f"{m['change_pct_min']:+.0f}..{m['change_pct_max']:+.0f})")
        lines.append(f"| {entry['count']} | {entry['mode']} | {entry['rounds']} | " + " | ".join(cells) + " |")
    text = "\n".join(lines) + "\n"
    with open(os.path.join(out_dir, "compare.md"), "w", encoding="utf-8") as handle:
        handle.write(text)
    print(text)


if __name__ == "__main__":
    main()
