#!/usr/bin/env bash
# A world saved by this build must still load on an older SlashRails (0.3.x): it keeps the flat
# runs, ignores the sloped ones (saved under "SlopeRuns", which 0.3.x doesn't read) and logs no
# errors. Run scripts/persist-test.sh fabric first: it leaves a world with one flat run and one hill.
#   scripts/downgrade-test.sh <old checkout>      a worktree of the old release (1.21.1 Fabric)
set -u
OLD="$1"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NEW_RUN="$ROOT/versions/1.21.1-fabric/run"
RUN="$OLD/versions/1.21.1-fabric/run"
LOG="$RUN/downgrade-console.log"
[ -d "$NEW_RUN/selftest-world" ] || { echo "no saved world: run scripts/persist-test.sh fabric first"; exit 2; }
rm -rf "$RUN"
mkdir -p "$RUN"
cp "$NEW_RUN/server.properties" "$RUN/server.properties"
echo "eula=true" > "$RUN/eula.txt"
cp -R "$NEW_RUN/selftest-world" "$RUN/selftest-world"
PORT=$(grep '^rcon.port=' "$RUN/server.properties" | cut -d= -f2)
PASS=$(grep '^rcon.password=' "$RUN/server.properties" | cut -d= -f2)
: "${JAVA_HOME:=/c/Users/slash/AppData/Roaming/PrismLauncher/java/java-runtime-delta}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
rcon() { "${PYTHON:-python}" "$ROOT/scripts/rcon.py" "$PORT" "$PASS" "$@"; }

chmod +x "$OLD/gradlew"
( cd "$OLD" && ./gradlew ":versions:1.21.1-fabric:runServer" > "$LOG" 2>&1 ) &
SERVER=$!
for _ in $(seq 1 450); do
  grep -q "RCON running" "$LOG" 2>/dev/null && break
  kill -0 $SERVER 2>/dev/null || { echo "old server exited"; tail -40 "$LOG"; exit 2; }
  sleep 2
done
grep -q "RCON running" "$LOG" || { echo "old server did not start"; tail -40 "$LOG"; exit 2; }
LIST=$(rcon slashrails list)
echo "old build: $LIST"
rcon stop >/dev/null 2>&1
wait $SERVER
ERRORS=$(grep -nE "ERROR|Exception|at com\.slashrails" "$LOG" | grep -v "Failed to load properties\|realms" || true)
[ -n "$ERRORS" ] && { echo "errors in the old server's log:"; echo "$ERRORS" | head -30; }
[[ "$LIST" == 1\ smoothed* ]] && [ -z "$ERRORS" ] && echo "DOWNGRADE PASSED" || { echo "DOWNGRADE FAILED"; exit 1; }
