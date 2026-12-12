#!/usr/bin/env python3
"""Summarizes JFR execution samples, separating LearnerLib's share from the rest of the server.

Usage:
    jfr print --json --events jdk.ExecutionSample recording.jfr > samples.json
    python3 benchmarks/tools/jfr_focus.py samples.json [thread-name-substring]

Prints the share of samples (on threads whose name contains the substring, default "Server thread")
whose stack contains a dev.chunkobservatory frame, the hottest self frames inside those stacks,
inclusive time per LearnerLib method, and the hottest self frames overall. Standard library only.
"""
import collections
import json
import sys

PREFIX = "dev.chunkobservatory."


def frames(event):
    stack = event["values"].get("stackTrace") or {}
    for frame in stack.get("frames") or []:
        method = frame.get("method") or {}
        owner = (method.get("type") or {}).get("name", "?")
        yield f"{owner}.{method.get('name', '?')}".replace("/", ".")


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    thread_filter = sys.argv[2] if len(sys.argv) > 2 else "Server thread"
    with open(sys.argv[1], encoding="utf-8") as handle:
        events = json.load(handle)["recording"]["events"]
    total = 0
    ours = 0
    self_all = collections.Counter()
    self_ours = collections.Counter()
    inclusive = collections.Counter()
    for event in events:
        thread = (event["values"].get("sampledThread") or {}).get("javaName") or ""
        if thread_filter not in thread:
            continue
        stack = list(frames(event))
        if not stack:
            continue
        total += 1
        self_all[stack[0]] += 1
        mine = [f for f in stack if f.startswith(PREFIX)]
        if mine:
            ours += 1
            self_ours[stack[0]] += 1
            for method in set(mine):
                inclusive[method] += 1
    if not total:
        sys.exit("No samples on threads matching " + thread_filter)
    print(f"samples on '{thread_filter}': {total}; with LearnerLib frames: {ours} ({100.0 * ours / total:.1f}%)")
    print("\nLearnerLib inclusive (share of all samples):")
    for method, count in inclusive.most_common(25):
        print(f"  {100.0 * count / total:6.2f}%  {method}")
    print("\nSelf frames inside LearnerLib stacks:")
    for method, count in self_ours.most_common(25):
        print(f"  {100.0 * count / total:6.2f}%  {method}")
    print("\nSelf frames, all samples:")
    for method, count in self_all.most_common(25):
        print(f"  {100.0 * count / total:6.2f}%  {method}")


if __name__ == "__main__":
    main()
