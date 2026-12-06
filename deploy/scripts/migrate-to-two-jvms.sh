#!/usr/bin/env bash
# One-time move of a server from the one-JVM stack to the two-JVM stack (TASK 03, ADR-0017).
# The deployment teammate runs it on the server, from the checkout of the release that brings
# the two JVMs, after the steps in deploy/README.md ("Upgrade from one JVM"):
#
#   sudo deploy/scripts/migrate-to-two-jvms.sh --yes
#
# Before: a backup was taken, and the TASK 03 release (contract version 1 or later) is already
# deployed on the one-JVM stack by CD or deploy-release.sh; its WARs run in both layouts.
#
# What it does, in order (each step can be repeated):
#   1. keeps the running one-JVM image as smartcare/wildfly-native:pre-two-jvm (the way back);
#   2. creates deployments-api and deployments-iam next to deployments/ (the WARs are copied,
#      never moved: the one-JVM directory stays as it is for the rollback);
#   3. secrets: generates MONGO_API_PASSWORD and MONGO_IAM_PASSWORD in the environment file when
#      they are missing (never printed), and writes the service-token files from
#      SMARTCARE_SERVICE_TOKEN (rotate-service-token.sh --init);
#   4. creates the per-JVM MongoDB accounts, audit_events and the user_directory view on the
#      running MongoDB (mongo-accounts.sh; additive: smartcare-app stays for the rollback);
#   5. builds the two-JVM image and switches the containers (same project, same volumes);
#   6. waits for both JVMs to boot, then installs the running release into the two
#      directories with deploy-release.sh --reinstall, which checks it through the public listener.
# It changes no MongoDB document. On a failure from step 5 on it runs rollback-to-one-jvm.sh.
set -Eeuo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
env_file="${SMARTCARE_ENV_FILE:-$data/smartcare.env}"
deploy_user="${DEPLOY_USER:-${SUDO_USER:-ubuntu}}"
container_uid="${WILDFLY_UID:-1000}"
legacy_image="smartcare/wildfly-native:${LEGACY_WILDFLY_IMAGE_TAG:-42.0.1.Final-jdk25}"
kept_image="smartcare/wildfly-native:pre-two-jvm"

log() { printf '%s migrate-to-two-jvms: %s\n' "$(date -u +%FT%TZ)" "$*"; }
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

[ "${1:-}" = "--yes" ] || die "read deploy/README.md (Upgrade from one JVM), take the backup, then run with --yes"
[ "$(id -u)" = 0 ] || die "run as root (sudo)"
[ -s "$env_file" ] || die "environment file not found: $env_file"

compose=(docker compose --env-file "$repo/deploy/versions.env" --env-file "$env_file" -f "$repo/deploy/docker-compose.yml")
profiles=()
docker ps --format '{{.Names}}' | grep -qx smartcare-ml-api && profiles=(--profile ml)

# --- preflight: nothing is changed before every check has passed ----------------------------
layout=one-jvm
[ -f "$data/stack-layout" ] && layout=$(tr -d '[:space:]' < "$data/stack-layout")
[ "$layout" = one-jvm ] || die "this server already runs the '$layout' layout"
current="$data/releases/current"
[ -L "$current" ] || die "no current release: deploy the TASK 03 bundle with deploy-release.sh first"
contract=$(sed -n 's/.*"contractVersion" *: *\([0-9][0-9]*\).*/\1/p' "$current/release.json" | head -n1)
[ "${contract:-0}" -ge 1 ] \
  || die "the current release predates TASK 03 (no contractVersion): deploy the TASK 03 bundle on the one-JVM stack first"
docker image inspect "$legacy_image" >/dev/null 2>&1 || docker image inspect "$kept_image" >/dev/null 2>&1 \
  || die "the one-JVM image ($legacy_image) is missing: there would be no way back"
ls "$data"/deployments/smartcare-api.war "$data"/deployments/smartcare-iam.war >/dev/null \
  || die "the one-JVM WARs are not in $data/deployments"
# The one-JVM scanner also reads subdirectories: nothing may be nested in deployments/.
if [ -n "$(find "$data/deployments" -mindepth 1 -type d -print -quit)" ]; then
  die "$data/deployments contains directories; the one-JVM server would deploy what is inside them"
fi
rollback() {
  trap - ERR
  log "FAILED: returning to the one-JVM stack"
  "$here/rollback-to-one-jvm.sh" --yes || log "ROLLBACK FAILED: manual intervention required (deploy/README.md)"
  exit 1
}

# --- 1. the way back ---------------------------------------------------------------------------
if ! docker image inspect "$kept_image" >/dev/null 2>&1; then
  docker tag "$legacy_image" "$kept_image"
fi
log "1/6 one-JVM image kept as $kept_image ($(docker image inspect --format '{{.Id}}' "$kept_image"))"

# --- 2. one deployments directory per JVM ------------------------------------------------------
install -d -m 0770 -o "$container_uid" -g "$deploy_user" "$data/deployments-api" "$data/deployments-iam"
log "2/6 created $data/deployments-api and $data/deployments-iam"

# --- 3. secrets for the two JVMs -----------------------------------------------------------------
ensure_password() { # ensure_password <NAME>: a random value in the environment file if missing
  local name="$1" value
  value=$(sed -n "s/^$name=//p" "$env_file" | tail -n1)
  if [ -z "$value" ]; then
    sed -i "/^$name=$/d" "$env_file"
    value=$(openssl rand -hex 24)
    printf '%s=%s\n' "$name" "$value" >> "$env_file"
    log "   generated $name in $env_file"
  fi
}
ensure_password MONGO_API_PASSWORD
ensure_password MONGO_IAM_PASSWORD
SMARTCARE_DATA_DIR="$data" SMARTCARE_ENV_FILE="$env_file" "$here/rotate-service-token.sh" --init
"${compose[@]}" config --quiet || die "the two-JVM Compose file does not validate with $env_file"
log "3/6 secrets ready (MongoDB passwords in $env_file, token files in $data/secrets)"

# --- 4. MongoDB accounts and deployment-owned objects (additive) -------------------------------
SMARTCARE_DATA_DIR="$data" SMARTCARE_ENV_FILE="$env_file" "$here/mongo-accounts.sh"
log "4/6 MongoDB accounts smartcare-api and smartcare-iam ready"

# --- 5. switch the containers ------------------------------------------------------------------
trap rollback ERR
log "5/6 building the two-JVM image and switching the containers (short outage)"
"${compose[@]}" "${profiles[@]}" build wildfly
echo two-jvm > "$data/stack-layout"
chown "$deploy_user:$deploy_user" "$data/stack-layout"
"${compose[@]}" "${profiles[@]}" up -d --remove-orphans
wait_for_boot smartcare-wildfly-iam smartcare-wildfly

# --- 6. install and check the running release in the new layout -------------------------------
log "6/6 installing the running release into the two JVMs"
runuser -u "$deploy_user" -- env SMARTCARE_DATA_DIR="$data" SMARTCARE_ENV_FILE="$env_file" \
  SMARTCARE_VERIFY_TLS="${SMARTCARE_VERIFY_TLS:-true}" \
  bash -c 'set -a; . "$SMARTCARE_ENV_FILE"; set +a; exec "$0" --reinstall' \
  "$here/deploy-release.sh"
trap - ERR

log "DONE: two JVMs are serving. The one-JVM files and image stay for the rollback:"
log "  sudo $here/rollback-to-one-jvm.sh --yes"
