#!/usr/bin/env bash
# Coordinated SmartCare release: installs api-1.0.war and iam-1.0.war, verifies them through
# the public HTTPS listener, and restores what was running before on any failure.
#
#   deploy-release.sh <bundle-dir>                  both WARs (the default)
#   deploy-release.sh --only api|iam <bundle-dir>   one WAR (two-JVM layout, TASK 03 D7)
#   deploy-release.sh --reinstall                   the running WARs again, e.g. after a layout change
#
# The bundle is the exact CI artifact: api-*.war, iam-*.war, core-*.jar, release.json and
# SHA256SUMS. Releases are kept under $SMARTCARE_DATA_DIR/releases/<sha> in the same
# layout, so any kept release is itself a valid bundle (manual rollback:
# deploy-release.sh $SMARTCARE_DATA_DIR/releases/<older-sha>). The links only move after every
# check has passed:
#   releases/current-api, releases/current-iam  the release each WAR was installed from
#   releases/current                            the last release installed as a pair
# WildFly picks the WARs up from the bind-mounted deployments directories, so they survive
# container re-creation.
#
# --only <war>: the WARs talk through the IAM-API contract (release.json "contractVersion",
# SecurityContract.CONTRACT_VERSION). One WAR is installed alone only when the bundle has the
# same contract version as the release the other WAR runs; otherwise both are installed
# together, and the log says why. A failure restores the WAR(s) this run changed, to the release
# they came from; that pair was running together, so it is compatible by construction.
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
#   SMARTCARE_SMOKE_CA      trust a private CA in the isolated localhost smoke
#   SMARTCARE_RUNTIME_ROOT  verified production checkout used to start Compose
#   DEPLOY_TIMEOUT_SECONDS  default 300
set -Eeuo pipefail

log() { printf '%s deploy-release: %s\n' "$(date -u +%FT%TZ)" "$*"; }
die() { log "ERROR: $*"; exit 1; }
usage="usage: deploy-release.sh [--only api|iam] <bundle-dir> | --reinstall"

only=""
reinstall=false
while [ $# -gt 0 ]; do
  case "$1" in
    --only) [ $# -ge 2 ] || die "$usage"; only="$2"; shift 2 ;;
    --reinstall) reinstall=true; shift ;;
    --) shift; break ;;
    -*) die "unknown option $1; $usage" ;;
    *) break ;;
  esac
done
case "$only" in ""|api|iam) ;; *) die "--only takes api or iam; $usage" ;; esac
if $reinstall; then
  [ $# -eq 0 ] && [ -z "$only" ] || die "--reinstall takes no bundle and no --only; $usage"
else
  [ $# -eq 1 ] || die "$usage"
fi

here="$(cd "$(dirname "$0")" && pwd)"
data=$(realpath -m "${SMARTCARE_DATA_DIR:-/srv/smartcare}")
if [ "$reinstall" = false ]; then
  bundle="${!#}"
fi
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
if [ "${CI:-false}" = true ] && [ "${SMARTCARE_VERIFY_TLS:-true}" = false ]; then curl_opts+=(--insecure); fi
[[ "$base" == https://"$host"* ]] && curl_opts+=(--resolve "$host:443:127.0.0.1")
if [ "${SMARTCARE_RELEASE_SMOKE:-false}" = true ]; then
  curl_opts+=(--cacert "${SMARTCARE_SMOKE_CA:?missing smoke CA}")
  # A disposable runner may share the staging network instead of binding host port 443.
  if [ -n "${SMARTCARE_SMOKE_CONTAINER:-}" ]; then
    [[ "$SMARTCARE_SMOKE_CONTAINER" =~ ^[a-z0-9-]+$ ]] || exit 2
    curl_opts+=(--connect-to "localhost:443:$SMARTCARE_SMOKE_CONTAINER:8443")
  fi
fi

war_in() { find "$1" -maxdepth 1 -name "$2-*.war" | sort | tail -n1; }
contract_of() { # contract_of <release-dir>: its contract version; 0 for releases before TASK 03
  local v
  v=$(sed -n 's/.*"contractVersion" *: *\([0-9][0-9]*\).*/\1/p' "$1/release.json" 2>/dev/null | head -n1 || true)
  echo "${v:-0}"
}
running() { # running <api|iam>: the release directory that WAR was installed from, if any
  local link="$releases/current-$1"
  [ -L "$link" ] || link="$releases/current"
  if [ -L "$link" ]; then readlink -f "$link"; fi
}

# --- 1. Validate the bundle --------------------------------------------------------------
if ! $reinstall; then
  [ -d "$bundle" ] || die "bundle directory not found: $bundle"
  ( cd "$bundle" && sha256sum --check --strict --quiet SHA256SUMS ) || die "checksum verification failed"
  for file in api-1.0.war iam-1.0.war core-1.0.jar release.json; do
    [ -s "$bundle/$file" ] || die "bundle missing $file"
    grep -qE "^[0-9a-f]{64} [ *]${file//./\\.}$" "$bundle/SHA256SUMS" ||
      die "checksum missing for $file"
  done
  sha=$(python3 -c 'import json, re, sys; value=json.load(sys.stdin)["commit"]; assert re.fullmatch(r"[0-9a-f]{40}", value); print(value)' \
    < "$bundle/release.json") || die "release.json has no valid commit"
  if [ -n "${EXPECTED_SHA:-}" ] && [ "$sha" != "$EXPECTED_SHA" ]; then
    die "bundle commit $sha does not match expected $EXPECTED_SHA"
  fi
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
if [ -n "$only" ] && [ "$layout" != two-jvm ]; then
  log "--only $only: one JVM runs both WARs; deploying both together"
  only=""
fi

previous_api=$(running api)
previous_iam=$(running iam)
previous_of() { if [ "$1" = api ]; then echo "$previous_api"; else echo "$previous_iam"; fi; }
previous=""
[ -L "$releases/current" ] && previous=$(readlink -f "$releases/current")
scratch=$(mktemp -d "$releases/.staging.XXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
if ! $reinstall; then
  target="$releases/$sha"
  if [ "${SMARTCARE_RELEASE_SMOKE:-false}" != true ]; then
    if [ -s "$bundle/runtime.json" ]; then
      python3 "$here/release-manifest.py" verify "$bundle" "${SMARTCARE_RUNTIME_ROOT:?set the verified Compose checkout}" ||
        die "runtime manifest verification failed"
    elif [ "${CI:-false}" != true ] || [ "${SMARTCARE_VERIFY_TLS:-true}" != false ]; then
      die "bundle is missing the validated runtime manifest"
    fi
  fi
  if [ -e "$target" ]; then
    cmp -s "$bundle/SHA256SUMS" "$target/SHA256SUMS" || die "release $sha already exists with different artifacts"
    ( cd "$target" && sha256sum --check --strict --quiet SHA256SUMS ) || die "archived release is damaged"
    if [ -s "$bundle/runtime.json" ] && [ -s "$target/runtime.json" ] &&
       ! cmp -s "$bundle/runtime.json" "$target/runtime.json"; then
      die "release $sha has a different runtime manifest"
    fi
    if [ -s "$bundle/runtime.json" ] && [ ! -s "$target/runtime.json" ]; then
      cp -- "$bundle/runtime.json" "$target/runtime.json"
      [ ! -s "$bundle/runtime-images.sha256" ] || cp -- "$bundle/runtime-images.sha256" "$target/runtime-images.sha256"
    fi
  else
    staged="$scratch/bundle"
    mkdir "$staged"
    for file in api-1.0.war iam-1.0.war core-1.0.jar SHA256SUMS release.json deploy-stack.tar.gz runtime.json runtime-images.sha256; do
      [ ! -f "$bundle/$file" ] || cp -- "$bundle/$file" "$staged/$file"
    done
    mv -T -- "$staged" "$target"
  fi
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
  expect 404 /iam/api/internal/sessions/introspect '' &&
  expect 404 /iam/api/internal/v1/sessions/introspect '' || return 1
}

install_from() {  # install_from <release-dir-for-api> <release-dir-for-iam> <app>...: IAM first
  local api_dir="$1" iam_dir="$2" app; shift 2
  for app in iam api; do
    [[ " $* " == *" $app "* ]] || continue
    if [ "$app" = api ]; then install_app api "$(war_in "$api_dir" api)"; else install_app iam "$(war_in "$iam_dir" iam)"; fi
  done
  for app in iam api; do
    [[ " $* " == *" $app "* ]] || continue
    wait_deployed "$app" || return 1
  done
}

# --- --reinstall: the running WARs, into the current layout ----------------------------------
if $reinstall; then
  [ -n "$previous_api" ] && [ -n "$previous_iam" ] || die "no current release to reinstall in $releases"
  log "reinstalling api from $(basename "$previous_api") and iam from $(basename "$previous_iam")"
  install_from "$previous_api" "$previous_iam" iam api && verify_release \
    || die "the reinstalled WARs do not pass the checks"
  log "REINSTALL SUCCESS: api $(basename "$previous_api"), iam $(basename "$previous_iam")"
  exit 0
fi

target="$(readlink -f "$target")"

# --- --only: one WAR, only if the other one speaks the same contract version ------------------
if [ -n "$only" ]; then
  other=api; [ "$only" = api ] && other=iam
  other_release=$(previous_of "$other")
  if [ -z "$other_release" ]; then
    log "--only $only: no running $other release; deploying both WARs"
    only=""
  elif [ "$(contract_of "$target")" != "$(contract_of "$other_release")" ]; then
    log "--only $only: contract version $(contract_of "$target") differs from the running $other" \
        "($(contract_of "$other_release"), release $(basename "$other_release")); deploying both WARs together"
    only=""
  else
    log "--only $only: contract version $(contract_of "$target") matches the running $other" \
        "(release $(basename "$other_release")); installing $only only"
  fi
fi
apps=(iam api)
[ -n "$only" ] && apps=("$only")

rollback() {
  trap - ERR
  local app prev dir restore=()
  for app in "${apps[@]}"; do
    prev=$(previous_of "$app")
    if [ -z "$prev" ] || [ -z "$(war_in "$prev" "$app")" ]; then
      log "no previous $app release to restore; removing candidate WARs from the deployment scanner"
      for app in "${apps[@]}"; do
        dir=$(dir_of "$app")
        rm -f "$dir/smartcare-$app.war" "$dir/smartcare-$app.war.dodeploy"
      done
      exit 1
    fi
    [ "$prev" = "$target" ] || restore+=("$app")
  done
  if [ ${#restore[@]} -eq 0 ]; then
    log "the failed release is the one that was running; nothing older to restore"
    exit 1
  fi
  log "restoring:$(for app in "${restore[@]}"; do printf ' %s from %s' "$app" "$(basename "$(previous_of "$app")")"; done)"
  if install_from "$previous_api" "$previous_iam" "${restore[@]}" && verify_release &&
     { [ "${SMARTCARE_RELEASE_SMOKE:-false}" = true ] ||
       { [ "${CI:-false}" = true ] && [ "${SMARTCARE_VERIFY_TLS:-true}" = false ]; } ||
       bash "$here/verify-release-health.sh" "$host"; }; then
    log "ROLLBACK COMPLETE: the previous WARs are serving again"
    printf '%s rollback-from=%s restored=%s\n' "$(date -u +%FT%TZ)" "$sha" \
      "$(for app in "${restore[@]}"; do printf '%s:%s,' "$app" "$(basename "$(previous_of "$app")")"; done)" >> "$releases/history.log"
  else
    log "ROLLBACK FAILED: manual intervention required"
  fi
  exit 1
}

link() { # link <name> <dir>: atomic symlink update
  ln -sfn "$2" "$releases/.$1.new"
  mv -T "$releases/.$1.new" "$releases/$1"
}

# --- 3. Install, verify, activate ---------------------------------------------------------
log "deploying commit $sha: ${apps[*]} (running: api $([ -n "$previous_api" ] && basename "$previous_api" || echo none)," \
    "iam $([ -n "$previous_iam" ] && basename "$previous_iam" || echo none))"
if [ -z "$only" ] && [ "$previous_api" = "$target" ] && [ "$previous_iam" = "$target" ]; then
  for app in api iam; do
    cmp -s "$(dir_of "$app")/smartcare-$app.war" "$(war_in "$target" "$app")" ||
      die "installed $app WAR differs from the current release"
  done
  verify_release
  if [ "${SMARTCARE_RELEASE_SMOKE:-false}" != true ] &&
     { [ "${CI:-false}" != true ] || [ "${SMARTCARE_VERIFY_TLS:-true}" != false ]; }; then
    bash "$here/verify-release-health.sh" "$host"
  fi
  log "RELEASE VERIFIED: $sha"
  exit 0
fi
trap rollback ERR
install_from "$target" "$target" "${apps[@]}"
verify_release
if [ "${SMARTCARE_RELEASE_SMOKE:-false}" != true ] &&
   { [ "${CI:-false}" != true ] || [ "${SMARTCARE_VERIFY_TLS:-true}" != false ]; }; then
  bash "$here/verify-release-health.sh" "$host"
fi

for app in "${apps[@]}"; do link "current-$app" "$target"; done
[ -n "$only" ] || link current "$target"
printf '%s deployed=%s apps=%s\n' "$(date -u +%FT%TZ)" "$sha" "$(IFS=,; echo "${apps[*]}")" >> "$releases/history.log"
trap - ERR

# Keep the five most recent releases, never one that a link points to.
keep=$(for l in current current-api current-iam; do [ -L "$releases/$l" ] && readlink -f "$releases/$l"; done || true)
ls -1dt "$releases"/*/ 2>/dev/null | tail -n +6 | while read -r old; do
  [[ "$old" =~ /[0-9a-f]{40}/$ && "${old%/}" != "$target" && "${old%/}" != "$previous" && ! -L "${old%/}" ]] || continue
  grep -qxF "$(readlink -f "$old")" <<<"$keep" || rm -rf -- "$old"
done
log "DEPLOYMENT SUCCESS: $sha (${apps[*]})"
