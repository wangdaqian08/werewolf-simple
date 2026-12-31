#!/usr/bin/env bash
# =============================================================================
# e2e-lane.sh — run the real-backend Playwright suite on its own stack (a
# "lane"), so several runs can share one machine without a clash.
#
# Lane N (1-9) uses:
#   backend  localhost:1808N   (Spring profile e2e, in-memory H2)
#   Vite     localhost:1518N
#   /tmp/wwlaneN               bot state files, backend log, test results, report
# The default stack (no lane: 8080 / 5174 / /tmp) is what CI runs; lanes never
# touch it. The values reach the specs through frontend/e2e/real/helpers/e2e-env.ts.
#
# Usage (paths are relative to frontend/):
#   scripts/e2e-lane.sh <lane> [--prod-timings] [--prop key=value]... [--] [playwright test args]
#
#   scripts/e2e-lane.sh 5 e2e/real/login.spec.ts --reporter=line
#   scripts/e2e-lane.sh 6 --config=playwright.review.config.ts --reporter=line
#   scripts/e2e-lane.sh 7 --prod-timings --config=playwright.review.config.ts e2e/review/narration-boards.spec.ts
#   scripts/e2e-lane.sh 8 --prop werewolf.games.abandon-after-minutes=1 \
#       --config=playwright.review.config.ts e2e/review/cards-cancel.spec.ts
#
# --prod-timings   empty every werewolf.timing.* key of application-e2e.yml, so
#                  the backend uses the production night timings.
# --prop k=v       a backend property for this lane (passed as an environment
#                  variable, Spring relaxed binding). Repeatable.
# Without --config, playwright.real.config.ts is used.
#
# Safety: this script never kills a process. A lane that already runs is an error
# (exit 75, lock /tmp/wwlaneN.lock). A taken port is an error — find
# the owner with `lsof -nP -iTCP:<port> -sTCP:LISTEN` and stop only your own.
# Playwright stops the backend and Vite it started when the run ends.
# Do not run scripts/run-e2e-full-flow.sh next to a lane: it kills by pattern.
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

die() { echo "e2e-lane: $*" >&2; exit 2; }
usage() { sed -n '/^# Usage/,/^# Without/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2; exit 2; }

LANE="${1:-}"
[[ "$LANE" =~ ^[1-9]$ ]] || usage

# One run per lane. A second start of the same lane stops here; without it, it could pass
# the port check while the first run still builds. The lock is on an open file held by the
# run's main process (one PID through every exec: this script, then npm). It is freed when
# that process ends, by any signal. Playwright and the servers are child processes and do not
# hold it; if they outlive a killed npm, the port check below stops a new start while they listen.
if [ -z "${E2E_LANE_LOCKED:-}" ]; then
  export E2E_LANE_LOCKED=1
  exec perl -e '
    use Fcntl qw(:flock);
    $^F = 255;  # keep the lock file open across exec (no close-on-exec)
    my $path = shift;
    open(my $fh, ">", $path) or die "e2e-lane: cannot open $path: $!\n";
    flock($fh, LOCK_EX | LOCK_NB) or do { print STDERR "e2e-lane: lane busy (lock $path held)\n"; exit 75 };
    exec @ARGV or die "e2e-lane: $!\n";
  ' "/tmp/wwlane$LANE.lock" bash "${BASH_SOURCE[0]}" "$@"
fi
shift

PROD_TIMINGS=0
PROPS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --prod-timings) PROD_TIMINGS=1; shift ;;
    --prop)
      [[ "${2:-}" == *=* ]] || die "--prop needs key=value"
      PROPS+=("$2"); shift 2 ;;
    --) shift; break ;;
    -h|--help) usage ;;
    *) break ;;
  esac
done

BACKEND_PORT=$((18080 + LANE))
VITE_PORT=$((15180 + LANE))
LANE_DIR="/tmp/wwlane$LANE"

for port in "$BACKEND_PORT" "$VITE_PORT"; do
  if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
    lsof -nP -iTCP:"$port" -sTCP:LISTEN >&2 || true
    die "port $port of lane $LANE is taken. Stop that process if it is yours, or use another lane."
  fi
done
mkdir -p "$LANE_DIR"

# Backend property overrides → environment (werewolf.games.x-y → WEREWOLF_GAMES_X_Y).
to_env() { echo "$1" | tr 'a-z.-' 'A-Z__'; }
for kv in ${PROPS[@]+"${PROPS[@]}"}; do
  export "$(to_env "${kv%%=*}")=${kv#*=}"
done
if [ "$PROD_TIMINGS" = 1 ]; then
  # An empty value binds to null in GameTimingProperties → compile-time (production) default.
  keys=$(sed -n '/^  timing:/,/^[^ ]/s/^    \([a-z-]*\):.*/\1/p' "$ROOT/backend/src/main/resources/application-e2e.yml")
  [ -n "$keys" ] || die "no werewolf.timing keys found in application-e2e.yml"
  for key in $keys; do export "$(to_env "werewolf.timing.$key")="; done
fi

# One jar per lane: a rebuild for another lane must not replace a running jar.
if [ -z "${E2E_BACKEND_JAR:-}" ]; then
  echo "e2e-lane: building the backend jar"
  build="cd '$ROOT/backend' && ./gradlew bootJar -q --console=plain"
  # Two lanes that start together must not run two Gradle builds at once.
  if command -v lockf >/dev/null; then lockf -t 600 /tmp/ww-e2e-bootjar.lock bash -c "$build"
  elif command -v flock >/dev/null; then flock -w 600 /tmp/ww-e2e-bootjar.lock bash -c "$build"
  else bash -c "$build"
  fi
  jars=$(ls "$ROOT"/backend/build/libs/*.jar | grep -v -- '-plain\.jar$')
  [ "$(echo "$jars" | wc -l | tr -d ' ')" = 1 ] || die "expected one boot jar in backend/build/libs, found: $jars"
  cp "$jars" "$LANE_DIR/app.jar"
  export E2E_BACKEND_JAR="$LANE_DIR/app.jar"
fi

export E2E_BACKEND_PORT="$BACKEND_PORT" E2E_VITE_PORT="$VITE_PORT" E2E_STATE_DIR="$LANE_DIR"
export E2E_VITE_CACHE_DIR="$LANE_DIR/vite-cache"
export PLAYWRIGHT_HTML_OUTPUT_DIR="$LANE_DIR/report"

CONFIG=(--config=playwright.real.config.ts)
for arg in "$@"; do
  case "$arg" in --config*|-c) CONFIG=() ;; esac
done

echo "e2e-lane $LANE: backend :$BACKEND_PORT, vite :$VITE_PORT, files $LANE_DIR"
cd "$ROOT/frontend"
exec npx playwright test ${CONFIG[@]+"${CONFIG[@]}"} --output="$LANE_DIR/test-results" "$@"
