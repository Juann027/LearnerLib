"""Aggregate JFR execution samples on the server thread that are inside ObservatoryRuntime.runTick.
Usage: python3 jfrsum.py file.jfr  (needs `jfr` on PATH)."""
import collections, json, subprocess, sys
out = subprocess.run(['jfr', 'print', '--json', '--events', 'jdk.ExecutionSample', sys.argv[1]],
                     capture_output=True, text=True, check=True).stdout
events = json.loads(out)['recording']['events']
inclusive = collections.Counter(); self_ = collections.Counter(); total = 0; inside = 0
for e in events:
    v = e['values']
    if v['sampledThread']['javaName'] != 'Server thread':
        continue
    total += 1
    frames = [f"{f['method']['type']['name'].split('.')[-1]}.{f['method']['name']}" for f in v['stackTrace']['frames']]
    if not any(f.endswith('ObservatoryRuntime.runTick') for f in frames):
        continue
    inside += 1
    self_[frames[0]] += 1
    seen = set()
    for f in frames:
        if f not in seen:
            seen.add(f); inclusive[f] += 1
print(f'server samples {total}, inside runTick {inside}')
print('-- inclusive (top 30)')
for f, n in inclusive.most_common(30):
    print(f'{n:6d} {100*n/inside:5.1f}% {f}')
print('-- self (top 20)')
for f, n in self_.most_common(20):
    print(f'{n:6d} {100*n/inside:5.1f}% {f}')
