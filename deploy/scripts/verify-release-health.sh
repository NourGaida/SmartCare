#!/usr/bin/env bash
# Verify the publicly routed health endpoint as a precondition of release activation.
set -euo pipefail

host="${1:?usage: verify-release-health.sh <hostname>}"
[[ "$host" =~ ^[A-Za-z0-9][A-Za-z0-9.-]*$ ]] || exit 2
attempts="${SMARTCARE_HEALTH_ATTEMPTS:-10}"
delay="${SMARTCARE_HEALTH_DELAY_SECONDS:-5}"
[[ "$attempts" =~ ^([1-9]|[1-5][0-9]|60)$ && "$delay" =~ ^([0-9]|[12][0-9]|30)$ ]] || exit 2
scratch=$(mktemp -d)
trap 'rm -f -- "$scratch/body" "$scratch/headers"; rmdir -- "$scratch"' EXIT

healthy=false
for ((attempt = 1; attempt <= attempts; attempt++)); do
  if status=$(curl --silent --show-error --noproxy '*' --max-time 10 \
       --dump-header "$scratch/headers" --output "$scratch/body" --write-out '%{http_code}' \
       "https://$host/smartcare/api/health") &&
     [ "$status" = 200 ] &&
     grep -qiE '^strict-transport-security: *max-age=[1-9][0-9]*' "$scratch/headers" &&
     python3 -c 'import json,sys; sys.exit(json.load(sys.stdin).get("status") != "ok")' < "$scratch/body" 2>/dev/null; then
    healthy=true
    break
  fi
  if ((attempt < attempts)); then sleep "$delay"; fi
done
"$healthy" || { echo "Public HTTPS health verification exhausted $attempts attempt(s)" >&2; exit 1; }
