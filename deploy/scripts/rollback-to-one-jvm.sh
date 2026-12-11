#!/usr/bin/env bash
# Returns a server moved by migrate-to-two-jvms.sh to the one-JVM stack (TASK 03, ADR-0017).
#
#   sudo deploy/scripts/rollback-to-one-jvm.sh --yes
#
# It stops the two-JVM containers, starts deploy/rollback/docker-compose.one-jvm.yml with the
# image kept by the migration (smartcare/wildfly-native:pre-two-jvm), writes the one-jvm
# layout, then installs the running release into the one-JVM deployments directory with
# deploy-release.sh --reinstall, which checks it through the public listener. Same project and volumes:
# no MongoDB document is changed, and sessions stay valid. The one-JVM stack uses the
# smartcare-app MongoDB account, which the migration keeps until the "finalise" step, and the
# SMARTCARE_SERVICE_TOKEN value from the environment file (rotate-service-token.sh keeps it equal
# to the token files). The two-JVM accounts, token files and directories are left in place.
set -Eeuo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
env_file="${SMARTCARE_ENV_FILE:-$data/smartcare.env}"
deploy_user="${DEPLOY_USER:-${SUDO_USER:-ubuntu}}"
kept_image="smartcare/wildfly-native:pre-two-jvm"

log() { printf '%s rollback-to-one-jvm: %s\n' "$(date -u +%FT%TZ)" "$*"; }
die() { log "ERROR: $*"; exit 1; }

wait_for_boot() { # wait_for_boot <container>...: until WildFly has finished starting
  local c logs waited
  for c in "$@"; do
    waited=0
    until logs=$(docker logs "$c" 2>&1) && grep -qE 'WFLYSRV002[56]' <<<"$logs"; do
      if grep -q 'WFLYSRV0056' <<<"$logs"; then log "$c failed to boot"; return 1; fi
      if [ "$waited" -ge 240 ]; then log "$c did not finish booting within 240 s"; return 1; fi
      sleep 3; waited=$((waited + 3))
    done
    log "$c has booted"
  done
}

[ "${1:-}" = "--yes" ] || die "this stops the two-JVM stack; run with --yes"
[ "$(id -u)" = 0 ] || die "run as root (sudo)"
[ -s "$env_file" ] || die "environment file not found: $env_file"
docker image inspect "$kept_image" >/dev/null 2>&1 || die "$kept_image is missing: this server was not migrated by migrate-to-two-jvms.sh"
grep -q '^MONGO_APP_PASSWORD=..*' "$env_file" || die "MONGO_APP_PASSWORD is empty in $env_file: the one-JVM stack needs the smartcare-app account"
[ -L "$data/releases/current" ] || die "no current release in $data/releases"
# The one-JVM scanner also reads subdirectories: nothing may be nested in deployments/.
if [ -d "$data/deployments" ] && [ -n "$(find "$data/deployments" -mindepth 1 -type d -print -quit)" ]; then
  die "$data/deployments contains directories; the one-JVM server would deploy what is inside them"
fi

two_jvm=(docker compose --env-file "$repo/deploy/versions.env" --env-file "$env_file" -f "$repo/deploy/docker-compose.yml")
one_jvm=(docker compose --env-file "$repo/deploy/versions.env" --env-file "$env_file" -f "$repo/deploy/rollback/docker-compose.one-jvm.yml")
profiles=()
docker ps --format '{{.Names}}' | grep -qx smartcare-ml-api && profiles=(--profile ml)
"${one_jvm[@]}" config --quiet || die "the one-JVM Compose file does not validate with $env_file"

log "1/3 stopping the two-JVM containers (volumes are kept)"
"${two_jvm[@]}" --profile ml down --remove-orphans

log "2/3 starting the one-JVM stack with $kept_image"
"${one_jvm[@]}" "${profiles[@]}" up -d --remove-orphans
echo one-jvm > "$data/stack-layout"
chown "$deploy_user:$deploy_user" "$data/stack-layout"
wait_for_boot smartcare-wildfly

log "3/3 installing the running release into the one JVM"
runuser -u "$deploy_user" -- env SMARTCARE_DATA_DIR="$data" SMARTCARE_ENV_FILE="$env_file" \
  SMARTCARE_VERIFY_TLS="${SMARTCARE_VERIFY_TLS:-true}" \
  bash -c 'set -a; . "$SMARTCARE_ENV_FILE"; set +a; exec "$0" --reinstall' \
  "$here/deploy-release.sh"

log "DONE: the one-JVM stack is serving again. deployments-api and deployments-iam are kept;"
log "migrate-to-two-jvms.sh --yes can be run again."
