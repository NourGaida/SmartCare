#!/usr/bin/env bash
set -euo pipefail
work=$(mktemp -d)
trap 'rm -f -- "$work/curl"; rmdir -- "$work"' EXIT
export PATH="$work:$PATH"
export SMARTCARE_HEALTH_ATTEMPTS=1 SMARTCARE_HEALTH_DELAY_SECONDS=0

cat >"$work/curl" <<'CURL'
#!/usr/bin/env bash
set -euo pipefail
while [ "$#" -gt 0 ]; do
  case "$1" in
    --dump-header) headers="$2"; shift ;;
    --output) body="$2"; shift ;;
  esac
  shift
done
printf '%s\n' 'Strict-Transport-Security: max-age=300' >"$headers"
printf '%s\n' "$TEST_BODY" >"$body"
printf '%s' "${TEST_STATUS:-200}"
CURL
chmod +x "$work/curl"
probe="$(dirname "$0")/../scripts/verify-release-health.sh"
if TEST_STATUS=503 TEST_BODY='{"status":"ok"}' bash "$probe" example.invalid; then exit 1; fi
if TEST_BODY='{"status":"failed"}' bash "$probe" example.invalid; then exit 1; fi
TEST_BODY='{"status":"ok"}' bash "$probe" example.invalid
