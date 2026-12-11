"""Summarize paired scheduler/chase runs: per population, mean of run means and spread for baseline vs candidate."""
import glob, statistics, sys, os
d = sys.argv[1]
kind = sys.argv[2]          # sched | chase
tag = 'OBS_BENCH ' if kind == 'sched' else 'OBS_CHASE '
def load(path):
    rows = {}
    for line in open(path):
        if not line.startswith(tag) or 'count,' in line or 'waiting' in line:
            continue
        f = line[len(tag):].strip().split(',')
        if len(f) < 12:
            continue
        rows[(int(f[0]), f[1])] = [float(x) for x in f[2:12]]
    return rows
runs = {w: [load(p) for p in sorted(glob.glob(f'{d}/{w}-{kind}-[0-9].csv'))] for w in ('baseline', 'candidate')}
print(f"runs baseline={len(runs['baseline'])} candidate={len(runs['candidate'])}")
cols = {'tick_mean': 0, 'tick_p99': 3, 'ai_mean': 4, 'ai_p99': 7, 'callbacks': 8, 'deferred': 9}
print('count managed | ' + ' | '.join(f'{c} base / cand (Δ%)' for c in cols))
keys = sorted(set().union(*[set(r) for rs in runs.values() for r in rs]))
for k in keys:
    if k[1] != 'true':
        continue
    out = []
    for name, i in cols.items():
        b = [r[k][i] for r in runs['baseline'] if k in r]
        c = [r[k][i] for r in runs['candidate'] if k in r]
        if not b or not c:
            out.append('-'); continue
        mb, mc = statistics.mean(b), statistics.mean(c)
        delta = (mc - mb) / mb * 100 if mb else float('nan')
        sb = f'{min(b):.4f}-{max(b):.4f}'; sc = f'{min(c):.4f}-{max(c):.4f}'
        out.append(f'{mb:.4f} [{sb}] / {mc:.4f} [{sc}] ({delta:+.0f}%)')
    print(f'{k[0]} | ' + ' | '.join(out))
