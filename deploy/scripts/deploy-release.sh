#!/usr/bin/env bash
# Coordinated SmartCare release: installs api-1.0.war and iam-1.0.war together, verifies
# them through the public HTTPS listener, and restores the previous pair on any failure.
#
#   deploy-release.sh <bundle-dir>
#
# The bundle is the exact CI artifact: api-*.war, iam-*.war, core-*.jar, release.json and
# SHA256SUMS. Releases are kept under $SMARTCARE_DATA_DIR/releases/<sha> in the same
# layout, so any kept release is itself a valid bundle (manual rollback:
# deploy-release.sh $SMARTCARE_DATA_DIR/releases/<older-sha>). The "current" symlink only
# moves after every check has passed. WildFly picks the WARs up from the
# bind-mounted deployments directory, so they survive container re-creation.
#
# Layout ($SMARTCARE_DATA_DIR/stack-layout, written by bootstrap-host.sh, migrate-to-two-jvms.sh
# and rollback-to-one-jvm.sh; no file means one-jvm):
#   two-jvm  deployments-api/smartcare-api.war and deployments-iam/smartcare-iam.war, one
#            directory per JVM (ADR-0017); siblings of deployments/, never inside it, because
#            WildFly's scanner also reads subdirectories
#   one-jvm  deployments/smartcare-api.war and deployments/smartcare-iam.war, both in one JVM
# The WARs run in either layout, so CD can deploy a release before the server is migrated.
#
# Environment:
#   SMARTCARE_DATA_DIR      default /srv/smartcare
#   SMARTCARE_PUBLIC_HOST   host name in the certificate (checks run against 127.0.0.1)
#   SMARTCARE_BASE_URL      override the checked base URL (default https://<host>)
#   SMARTCARE_VERIFY_TLS    "false" accepts the bootstrap self-signed certificate
#   DEPLOY_TIMEOUT_SECONDS  default 300
set -Eeuo pipefail

bundle="${1:?usage: deploy-release.sh <bundle-dir>}"
data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
deployments="$data/deployments"
releases="$data/releases"
timeout="${DEPLOY_TIMEOUT_SECONDS:-300}"
host="${SMARTCARE_PUBLIC_HOST:-localhost}"
base="${SMARTCARE_BASE_URL:-https://$host}"
# Checks always target this host directly, never an outbound proxy.
curl_opts=(--silent --show-error --max-time 10 --noproxy '*')
[[ "$base" == https://"$host"* ]] && curl_opts+=(--resolve "$host:443:127.0.0.1")
[ "${SMARTCARE_VERIFY_TLS:-true}" = "false" ] && curl_opts+=(--insecure)

log() { printf '%s deploy-release: %s\n' "$(date -u +%FT%TZ)" "$*"; }
die() { log "ERROR: $*"; exit 1; }

# --- 1. Validate the bundle --------------------------------------------------------------
[ -d "$bundle" ] || die "bundle directory not found: $bundle"
( cd "$bundle" && sha256sum --check --strict --quiet SHA256SUMS ) || die "checksum verification failed"
war_in() { find "$1" -maxdepth 1 -name "$2-*.war" | sort | tail -n1; }
api_war=$(war_in "$bundle" api)
iam_war=$(war_in "$bundle" iam)
[ -s "$api_war" ] && [ -s "$iam_war" ] || die "bundle must contain api-*.war and iam-*.war"
sha=$(sed -n 's/.*"commit" *: *"\([0-9a-f]\{7,40\}\)".*/\1/p' "$bundle/release.json" | head -n1)
[ -n "$sha" ] || die "release.json has no commit"
if [ -n "${EXPECTED_SHA:-}" ] && [ "$sha" != "$EXPECTED_SHA" ]; then
  die "bundle commit $sha does not match expected $EXPECTED_SHA"
fi

# --- 2. One deployment at a time on this host --------------------------------------------
layout=one-jvm
[ -f "$data/stack-layout" ] && layout=$(tr -d '[:space:]' < "$data/stack-layout")
case "$layout" in
  one-jvm) mkdir -p "$deployments" ;;
  two-jvm) [ -d "$data/deployments-api" ] && [ -d "$data/deployments-iam" ] \
             || die "layout two-jvm needs $data/deployments-api and $data/deployments-iam (see bootstrap-host.sh)" ;;
  *) die "unknown layout '$layout' in $data/stack-layout (expected one-jvm or two-jvm)" ;;
esac
mkdir -p "$releases"
exec 9>"$data/.deploy.lock"
flock --nonblock 9 || die "another deployment is running"
log "stack layout: $layout"

previous=""
[ -L "$releases/current" ] && previous=$(readlink -f "$releases/current")
target="$releases/$sha"
if [ "$previous" = "$(readlink -f "$target" 2>/dev/null || true)" ] && [ -n "$previous" ]; then
  log "commit $sha is already the current release; re-verifying only"
fi
if [ "$(readlink -f "$bundle")" != "$(readlink -f "$target" 2>/dev/null || true)" ]; then
  rm -rf "$target"; mkdir -p "$target"
  cp -f "$bundle"/*.war "$bundle/release.json" "$bundle/SHA256SUMS" "$target/"
  cp -f "$bundle"/*.jar "$bundle"/*.tar.gz "$target/" 2>/dev/null || true
fi

# --- helpers -------------------------------------------------------------------------------
dir_of() {        # dir_of <name>: the deployments directory the JVM running <name> scans
  if [ "$layout" = two-jvm ]; then echo "$data/deployments-$1"; else echo "$deployments"; fi
}

install_app() {   # install_app <name> <war>  (name: api|iam)
  local name="smartcare-$1.war" war="$2" dir
  dir=$(dir_of "$1")
  rm -f "$dir/$name".{deployed,failed,undeployed,skipdeploy,isdeploying,isundeploying,pending,dodeploy}
  cp -f "$war" "$dir/.$name.partial"
  mv -f "$dir/.$name.partial" "$dir/$name"
  touch "$dir/$name.dodeploy"
}

wait_deployed() { # wait_deployed <name>
  local name="smartcare-$1.war" waited=0 dir
  dir=$(dir_of "$1")
  while [ "$waited" -lt "$timeout" ]; do
    [ -e "$dir/$name.deployed" ] && [ ! -e "$dir/$name.dodeploy" ] && return 0
    if [ -e "$dir/$name.failed" ]; then
      log "$name failed to deploy:"; { sed "s/^/    /" "$dir/$name.failed" | head -n 20; echo; } || true
      return 1
    fi
    sleep 2; waited=$((waited + 2))
  done
  log "$name was not deployed within ${timeout}s"; return 1
}

expect() {        # expect <status> <path> [grep-pattern] [extra curl args...]
  local want="$1" path="$2" pattern="${3:-}"; shift 3 || shift $#
  local body status
  for _ in $(seq 1 30); do
    body=$(curl "${curl_opts[@]}" --dump-header /tmp/smartcare-headers.$$ --write-out '\n%{http_code}' "$@" "$base$path" 2>/dev/null || true)
    status="${body##*$'\n'}"; body="${body%$'\n'*}"
    if [ "$status" = "$want" ] && { [ -z "$pattern" ] || grep -qE "$pattern" <<<"$body"; }; then
      return 0
    fi
    sleep 2
  done
  log "check failed: $path expected HTTP $want${pattern:+ matching /$pattern/}, got ${status:-no response}"
  return 1
}

verify_release() {
  expect 200 /smartcare/api/health '"status":"ok"' &&
  expect 200 /smartcare/api/health/database '"status":"ok"' &&
  expect 200 /iam/api/health/ready '"status":"ok"' &&
  expect 200 /smartcare/frontends/frontoffice/ '<html' &&
  expect 200 /smartcare/frontends/backoffice/ '<html' &&
  expect 401 /iam/api/session '' &&
  # A made-up cookie must reach IAM through the private introspection call and come back
  # 401. A 503 here means API cannot reach IAM or the service tokens differ.
  expect 401 /smartcare/api/patients '' --cookie 'SMARTCARE_SESSION=release-probe-not-a-session' &&
  expect 404 /iam/api/internal/sessions/introspect '' &&
  expect 404 /iam/api/internal/v1/sessions/introspect '' || return 1
  if [[ "$base" == https://* ]] && ! grep -qi '^strict-transport-security:' /tmp/smartcare-headers.$$; then
    log "HSTS header missing on HTTPS responses"; return 1
  fi
}

install_pair() {  # install_pair <release-dir>
  install_app iam "$(war_in "$1" iam)"
  install_app api "$(war_in "$1" api)"
  wait_deployed iam && wait_deployed api
}

rollback() {
  trap - ERR
  if [ -z "$previous" ] || [ -z "$(war_in "$previous" api)" ] || [ "$previous" = "$(readlink -f "$target")" ]; then
    log "no previous release to restore (first deployment); leaving failure markers for diagnosis"
    exit 1
  fi
  log "restoring previous release $(basename "$previous")"
  if install_pair "$previous" && verify_release; then
    log "ROLLBACK COMPLETE: $(basename "$previous") is serving again"
    printf '%s rollback-from=%s restored=%s\n' "$(date -u +%FT%TZ)" "$sha" "$(basename "$previous")" >> "$releases/history.log"
  else
    log "ROLLBACK FAILED: manual intervention required"
  fi
  exit 1
}

# --- 3. Install, verify, activate ---------------------------------------------------------
log "deploying commit $sha (previous: $([ -n "$previous" ] && basename "$previous" || echo none))"
trap rollback ERR
install_pair "$target"
verify_release
trap - ERR

ln -sfn "$target" "$releases/.current.new"
mv -T "$releases/.current.new" "$releases/current"
printf '%s deployed=%s\n' "$(date -u +%FT%TZ)" "$sha" >> "$releases/history.log"
rm -f /tmp/smartcare-headers.$$

# Keep the five most recent releases (never the current one).
ls -1dt "$releases"/*/ 2>/dev/null | tail -n +6 | while read -r old; do
  [ "$(readlink -f "$old")" = "$(readlink -f "$releases/current")" ] || rm -rf "$old"
done
log "DEPLOYMENT SUCCESS: $sha"
