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
# Environment:
#   SMARTCARE_DATA_DIR      default /srv/smartcare
#   SMARTCARE_PUBLIC_HOST   host name in the certificate (checks run against 127.0.0.1)
#   SMARTCARE_BASE_URL      override the checked base URL (default https://<host>)
#   SMARTCARE_SMOKE_CA      trust a private CA in the isolated localhost smoke
#   SMARTCARE_RUNTIME_ROOT  verified production checkout used to start Compose
#   DEPLOY_TIMEOUT_SECONDS  default 300
set -Eeuo pipefail

bundle="${1:?usage: deploy-release.sh <bundle-dir>}"
here="$(cd "$(dirname "$0")" && pwd)"
data=$(realpath -m "${SMARTCARE_DATA_DIR:-/srv/smartcare}")
deployments="$data/deployments"
releases="$data/releases"
timeout="${DEPLOY_TIMEOUT_SECONDS:-300}"
host="${SMARTCARE_PUBLIC_HOST:-localhost}"
base="${SMARTCARE_BASE_URL:-https://$host}"
if [ "${SMARTCARE_RELEASE_SMOKE:-false}" = true ]; then
  runner_temp=$(realpath -m "${RUNNER_TEMP:?missing smoke workspace}")
  [[ "${CI:-}" == true && "$host" == localhost && "$base" == https://localhost && "$data" == "$runner_temp/"* ]] ||
    { echo "Smoke release requires a disposable localhost CI workspace" >&2; exit 1; }
else
  [[ "$host" =~ ^[A-Za-z0-9][A-Za-z0-9.-]*$ && "$base" == "https://$host" ]] ||
    { echo "Public release requires the configured HTTPS hostname" >&2; exit 1; }
fi
# Checks always target this host directly, never an outbound proxy.
curl_opts=(--silent --show-error --max-time 10 --noproxy '*')
[[ "$base" == https://"$host"* ]] && curl_opts+=(--resolve "$host:443:127.0.0.1")
if [ "${SMARTCARE_RELEASE_SMOKE:-false}" = true ]; then
  curl_opts+=(--cacert "${SMARTCARE_SMOKE_CA:?missing smoke CA}")
  # A disposable runner may share the staging network instead of binding host port 443.
  if [ -n "${SMARTCARE_SMOKE_CONTAINER:-}" ]; then
    [[ "$SMARTCARE_SMOKE_CONTAINER" =~ ^[a-z0-9-]+$ ]] || exit 2
    curl_opts+=(--connect-to "localhost:443:$SMARTCARE_SMOKE_CONTAINER:8443")
  fi
fi

log() { printf '%s deploy-release: %s\n' "$(date -u +%FT%TZ)" "$*"; }
die() { log "ERROR: $*"; exit 1; }

# --- 1. Validate the bundle --------------------------------------------------------------
[ -d "$bundle" ] || die "bundle directory not found: $bundle"
( cd "$bundle" && sha256sum --check --strict --quiet SHA256SUMS ) || die "checksum verification failed"
for file in api-1.0.war iam-1.0.war core-1.0.jar release.json; do
  [ -s "$bundle/$file" ] || die "bundle missing $file"
  grep -qE "^[0-9a-f]{64} [ *]${file//./\\.}$" "$bundle/SHA256SUMS" || die "checksum missing for $file"
done
war_in() { printf '%s/%s-1.0.war\n' "$1" "$2"; }
api_war=$(war_in "$bundle" api)
iam_war=$(war_in "$bundle" iam)
[ -s "$api_war" ] && [ -s "$iam_war" ] || die "bundle must contain api-*.war and iam-*.war"
sha=$(python3 -c 'import json, re, sys; sha=json.load(sys.stdin)["commit"]; assert re.fullmatch(r"[0-9a-f]{40}", sha); print(sha)' < "$bundle/release.json")
[ -n "$sha" ] || die "release.json has no commit"
if [ -n "${EXPECTED_SHA:-}" ] && [ "$sha" != "$EXPECTED_SHA" ]; then
  die "bundle commit $sha does not match expected $EXPECTED_SHA"
fi

# --- 2. One deployment at a time on this host --------------------------------------------
mkdir -p "$deployments" "$releases"
exec 9>"$data/.deploy.lock"
flock --nonblock 9 || die "another deployment is running"

previous=""
[ -L "$releases/current" ] && previous=$(readlink -f "$releases/current")
target="$releases/$sha"
scratch=$(mktemp -d "$releases/.staging.XXXXXX")
staged="$scratch/bundle"
trap 'rm -f -- "$scratch/headers" "$staged"/{api-1.0.war,iam-1.0.war,core-1.0.jar,SHA256SUMS,release.json,runtime.json}; if [ -d "$staged" ]; then rmdir -- "$staged"; fi; rmdir -- "$scratch"' EXIT
if [ "${SMARTCARE_RELEASE_SMOKE:-false}" != true ]; then
  python3 "$here/release-manifest.py" verify "$bundle" "${SMARTCARE_RUNTIME_ROOT:?set the verified Compose checkout}"
fi
if [ -e "$target" ]; then
  cmp -s "$bundle/SHA256SUMS" "$target/SHA256SUMS" || die "release $sha already exists with different artifacts"
  ( cd "$target" && sha256sum --check --strict --quiet SHA256SUMS ) || die "archived release is damaged"
  if [ "${SMARTCARE_RELEASE_SMOKE:-false}" != true ]; then
    cmp -s "$bundle/runtime.json" "$target/runtime.json" || die "release $sha has a different runtime manifest"
  fi
else
  mkdir "$staged"
  for file in api-1.0.war iam-1.0.war core-1.0.jar SHA256SUMS release.json; do
    cp -- "$bundle/$file" "$staged/$file"
  done
  if [ -f "$bundle/runtime.json" ]; then cp -- "$bundle/runtime.json" "$staged/runtime.json"; fi
  mv -T -- "$staged" "$target"
fi

# --- helpers -------------------------------------------------------------------------------
install_app() {   # install_app <name> <war>  (name: api|iam)
  local name="smartcare-$1.war" war="$2"
  rm -f "$deployments/$name".{deployed,failed,undeployed,skipdeploy,isdeploying,isundeploying,pending,dodeploy} &&
  cp -f "$war" "$deployments/.$name.partial" &&
  mv -f "$deployments/.$name.partial" "$deployments/$name" &&
  touch "$deployments/$name.dodeploy"
}

wait_deployed() { # wait_deployed <name>
  local name="smartcare-$1.war" waited=0
  while [ "$waited" -lt "$timeout" ]; do
    [ -e "$deployments/$name.deployed" ] && [ ! -e "$deployments/$name.dodeploy" ] && return 0
    if [ -e "$deployments/$name.failed" ]; then
      log "$name failed to deploy:"; { sed "s/^/    /" "$deployments/$name.failed" | head -n 20; echo; } || true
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
    if ! body=$(curl "${curl_opts[@]}" --dump-header "$scratch/headers" --write-out '\n%{http_code}' "$@" "$base$path" 2>/dev/null); then
      sleep 2
      continue
    fi
    status="${body##*$'\n'}"; body="${body%$'\n'*}"
    if [ "$status" = "$want" ] && { [ -z "$pattern" ] || grep -qE "$pattern" <<<"$body"; } &&
       grep -qiE '^strict-transport-security: *max-age=[1-9][0-9]*' "$scratch/headers"; then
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
  expect 200 /smartcare/api/health/ingestion '"connected":true' &&
  expect 200 /iam/api/health/ready '"status":"ok"' &&
  expect 200 /smartcare/frontends/frontoffice/ '<html' &&
  expect 200 /smartcare/frontends/backoffice/ '<html' &&
  expect 401 /iam/api/session '' &&
  # A made-up cookie must reach IAM through the private introspection call and come back
  # 401. A 503 here means API cannot reach IAM or the service tokens differ.
  expect 401 /smartcare/api/patients '' --cookie 'SMARTCARE_SESSION=release-probe-not-a-session' &&
  expect 404 /iam/api/internal/sessions/introspect ''
}

install_pair() {  # install_pair <release-dir>
  install_app iam "$(war_in "$1" iam)" &&
  install_app api "$(war_in "$1" api)" &&
  wait_deployed iam && wait_deployed api
}

rollback() {
  trap - ERR
  if [ -z "$previous" ] || [ ! -s "$(war_in "$previous" api)" ] || [ ! -s "$(war_in "$previous" iam)" ]; then
    log "no previous release to restore; removing the candidate WARs from the deployment scanner"
    rm -f "$deployments"/smartcare-{api,iam}.war{,.dodeploy}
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
if [ "$previous" = "$target" ]; then
  for app in api iam; do
    cmp -s "$deployments/smartcare-$app.war" "$(war_in "$target" "$app")" || die "installed $app WAR differs from the current release"
  done
  verify_release
  if [ "${SMARTCARE_RELEASE_SMOKE:-false}" != true ]; then bash "$here/verify-release-health.sh" "$host"; fi
  log "RELEASE VERIFIED: $sha"
  exit 0
fi
trap rollback ERR
install_pair "$target"
verify_release
if [ "${SMARTCARE_RELEASE_SMOKE:-false}" != true ]; then bash "$here/verify-release-health.sh" "$host"; fi

ln -sfn "$target" "$releases/.current.new"
mv -T "$releases/.current.new" "$releases/current"
trap - ERR
printf '%s deployed=%s\n' "$(date -u +%FT%TZ)" "$sha" >> "$releases/history.log"

# Keep the five most recent releases (never the current one).
ls -1dt "$releases"/*/ 2>/dev/null | tail -n +6 | while read -r old; do
  [[ "$old" =~ /[0-9a-f]{40}/$ && "${old%/}" != "$target" && "${old%/}" != "$previous" && ! -L "${old%/}" ]] || continue
  rm -rf -- "$old"
done
log "DEPLOYMENT SUCCESS: $sha"
