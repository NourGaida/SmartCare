#!/usr/bin/env bash
# Measures the running stack for the TASK 03 evidence. CI only: it signs up a throwaway account.
#
#   measure-stack.sh memory  <label> <container>...   docker stats, then heap, metaspace and
#                                                     code cache of every WildFly JVM listed
#   measure-stack.sh latency <label> [count]          p50/p95 of `count` authenticated
#                                                     GET /smartcare/api/me/alerts, and of the
#                                                     public GET /smartcare/api/health
#
# SMARTCARE_BASE_URL defaults to https://localhost. Every block starts with
# "=== measure <kind> <label> ===" so the numbers can be found in the CI log. Nothing secret
# (cookie, CSRF token, password) is printed.
set -euo pipefail

base="${SMARTCARE_BASE_URL:-https://localhost}"
curl_opts=(--silent --show-error --insecure --noproxy '*' --max-time 15)

summary() { [ -n "${GITHUB_STEP_SUMMARY:-}" ] && printf '%s\n' "$*" >> "$GITHUB_STEP_SUMMARY"; printf '%s\n' "$*"; }

memory() {
  local label="$1"; shift
  echo "=== measure memory $label ==="
  docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}\t{{.MemPerc}}\t{{.CPUPerc}}' "$@"
  local container pid
  for container in "$@"; do
    pid=$(docker exec "$container" sh -c 'command -v jcmd >/dev/null && jcmd -l' 2>/dev/null \
          | awk '/jboss-modules/ {print $1; exit}' || true)
    [ -n "$pid" ] || continue
    echo "--- $container: JVM $pid"
    docker exec "$container" jcmd "$pid" VM.flags | tr ' ' '\n' \
      | grep -E '^-XX:(\+Use[A-Za-z]+GC|MaxHeapSize|InitialHeapSize|MaxMetaspaceSize|ReservedCodeCacheSize|MaxDirectMemorySize)' || true
    docker exec "$container" jcmd "$pid" GC.heap_info | sed -n '2,8p'
    docker exec "$container" jcmd "$pid" VM.metaspace basic | sed -n '2,12p'
    docker exec "$container" jcmd "$pid" Compiler.codecache | sed -n '2,12p'
  done
  while read -r name usage; do
    summary "memory | $label | $name | $usage"
  done < <(docker stats --no-stream --format '{{.Name}} {{.MemUsage}}' "$@")
}

percentiles() {  # percentiles <label> <path> <file with "status seconds" lines>
  python3 - "$1" "$2" "$3" <<'PY'
import math, sys
label, path, name = sys.argv[1:4]
rows = [line.split() for line in open(name) if line.strip()]
bad = [r for r in rows if r[0] != "200"]
if bad:
    sys.exit(f"{len(bad)} of {len(rows)} requests to {path} did not return 200: {bad[:5]}")
ms = sorted(float(seconds) * 1000 for _, seconds in rows)
rank = lambda p: ms[max(0, math.ceil(p / 100 * len(ms)) - 1)]  # nearest-rank percentile
print(f"latency | {label} | {path} | n={len(ms)} | p50={rank(50):.1f} ms | p95={rank(95):.1f} ms | max={ms[-1]:.1f} ms")
PY
}

latency() {
  local label="$1" count="${2:-100}" jar times email i line
  jar=$(mktemp); times=$(mktemp)
  email="measure-$(date +%s%N)@example.test"
  echo "=== measure latency $label ==="
  curl "${curl_opts[@]}" -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' \
    -d "{\"name\":\"Latency Probe\",\"email\":\"$email\",\"password\":\"measure-password-123\"}" \
    "$base/iam/api/auth/signup" | grep -qx 201
  curl "${curl_opts[@]}" -f -o /dev/null --cookie-jar "$jar" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$email\",\"password\":\"measure-password-123\"}" "$base/iam/api/auth/login"
  for i in $(seq 1 10); do   # warm-up: class loading and JIT, not measured
    curl "${curl_opts[@]}" -o /dev/null --cookie "$jar" "$base/smartcare/api/me/alerts"
  done
  for path in /smartcare/api/me/alerts /smartcare/api/health; do
    : > "$times"
    for i in $(seq 1 "$count"); do
      curl "${curl_opts[@]}" -o /dev/null --cookie "$jar" -w '%{http_code} %{time_total}\n' "$base$path" >> "$times"
    done
    line=$(percentiles "$label" "$path" "$times")
    summary "$line"
  done
  rm -f "$jar" "$times"
}

case "${1:-}" in
  memory)  shift; [ $# -ge 2 ] || { echo "usage: $0 memory <label> <container>..." >&2; exit 64; }; memory "$@" ;;
  latency) shift; [ $# -ge 1 ] || { echo "usage: $0 latency <label> [count]" >&2; exit 64; }; latency "$@" ;;
  *) echo "usage: $0 memory|latency ..." >&2; exit 64 ;;
esac
