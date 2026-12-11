#!/bin/bash
# Interleaved (ABBA) baseline/candidate scheduler and chase benchmarks, then one JFR run each (not in stats).
set -u
B=/home/user/baseline-2.1.7
C=/home/user/cand-snap
RUN=/home/user/LearnerLib/benchmarks/run-suite.sh
O=/home/user/LearnerLib/benchmarks/results/2.2.0/perf
export NODE_PATH=/tmp/claude-0/s/372504654488/scratchpad/node/node_modules
mkdir -p $O
order=(B C C B B C)
for kind in sched chase; do
  rep_b=0; rep_c=0
  for who in "${order[@]}"; do
    if [ $who = B ]; then P=$B; rep_b=$((rep_b+1)); n=$rep_b; tag=baseline; else P=$C; rep_c=$((rep_c+1)); n=$rep_c; tag=candidate; fi
    if [ $kind = sched ]; then
      $RUN $P benchmarks/run.gradle $O/$tag-sched-$n.csv
    else
      CHASE_CLIENTS=1 $RUN $P benchmarks/chase.gradle $O/$tag-chase-$n.csv
    fi
  done
done
if [ -n "${JFR:-}" ]; then
  for who in B C; do
    if [ $who = B ]; then P=$B; tag=baseline; else P=$C; tag=candidate; fi
    rm -f /tmp/claude-0/s/372504654488/scratchpad/jfr-$tag-*.jfr
    JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -XX:StartFlightRecording=settings=profile,filename=/tmp/claude-0/s/372504654488/scratchpad/jfr-$tag-%p.jfr" \
      CHASE_CLIENTS=1 $RUN $P benchmarks/chase.gradle $O/$tag-chase-jfr.csv
  done
fi
echo PERF DONE
