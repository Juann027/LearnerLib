#!/usr/bin/env bash
# Runs one dedicated-server benchmark suite in a fresh flat world and saves the tagged lines.
# Usage: benchmarks/run-suite.sh <project-dir> <init-script|-> <output-file> [ENV=VALUE ...]
#   init-script "-" runs the plain server (for example the demonstration suite added with -PdemoSuite).
# Protocol clients: set CHASE_CLIENTS=1 and NODE_PATH to a directory with minecraft-protocol@1.68.0.
# Extra Gradle arguments can be passed through GRADLE_ARGS. KEEP_WORLD=1 reuses run/world (restart checks).
set -euo pipefail
project=$(cd "$1" && pwd)
init=$2
output=$3
shift 3
cd "$project"
if [[ "${KEEP_WORLD:-0}" != "1" ]]; then rm -rf run/world; fi
mkdir -p run
echo "eula=true" > run/eula.txt
cat > run/server.properties <<EOF
level-type=minecraft\:flat
generate-structures=false
online-mode=false
spawn-protection=0
view-distance=6
simulation-distance=6
level-seed=215012
server-ip=127.0.0.1
server-port=${SERVER_PORT:-25578}
EOF
args=(runServer --no-daemon --console=plain ${GRADLE_ARGS:-})
if [[ "$init" != "-" ]]; then
    args=(-I "$init" "${args[@]}")
fi
log="$output.log"
env "$@" ./gradlew "${args[@]}" > "$log" 2>&1 &
server=$!
if [[ "${CHASE_CLIENTS:-0}" == "1" ]]; then
    for _ in $(seq 1 600); do
        grep -q "waiting for ObservatoryOne" "$log" 2>/dev/null && break
        sleep 1
    done
    node "$(dirname "$0")/chase-clients.cjs" ${SERVER_PORT:-25578} > "$output.clients.log" 2>&1 &
    clients=$!
fi
wait "$server" || true
if [[ -n "${clients:-}" ]]; then kill "$clients" 2>/dev/null || true; fi
grep -E '^(OBS_|\[[^]]*\] \[[^]]*\] OBS_)|OBS_[A-Z_]+ ' "$log" | sed -E 's/^.*(OBS_[A-Z_]+ )/\1/' > "$output" || true
echo "$(wc -l < "$output") tagged lines -> $output"
