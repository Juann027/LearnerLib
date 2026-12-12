#!/usr/bin/env bash
# Runs the NeoForge development dedicated server in a disposable world and checks for a pass marker.
#
# Usage: ci/run-server.sh <timeout-seconds> <log-file> <required-marker> [gradle arguments...]
# Example: ci/run-server.sh 900 build/ci/examples.log "OBS_EXAMPLES PASS" -I examples/run.gradle
#
# The script always starts from a fresh run/world so that runs never share state.
set -euo pipefail

timeout_seconds="$1"; shift
log_file="$1"; shift
marker="$1"; shift

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

mkdir -p run "$(dirname "$log_file")"
rm -rf run/world
cp ci/server.properties run/server.properties
echo "eula=true" > run/eula.txt

status=0
timeout --signal=TERM --kill-after=30 "$timeout_seconds" \
    ./gradlew --no-daemon --console=plain "$@" runServer > "$log_file" 2>&1 || status=$?

if grep -qF "$marker" "$log_file"; then
    echo "PASS: found '$marker' (gradle exit $status)"
    grep -F 'OBS_' "$log_file" | tail -n 60 || true
    exit 0
fi

echo "FAIL: '$marker' not found (gradle exit $status). Last log lines:"
tail -n 120 "$log_file"
exit 1
