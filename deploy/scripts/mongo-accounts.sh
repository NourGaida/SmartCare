#!/usr/bin/env bash
# Creates or updates the per-JVM MongoDB accounts and the deployment-owned objects
# (audit_events, user_directory) on a running MongoDB container (TASK 03, ADR-0017).
# A new volume gets them from deploy/mongo/02-smartcare-accounts.js at initialisation; a server
# that already has data needs this script once (migrate-to-two-jvms.sh runs it), and again only
# when deploy/mongo/*.json changes. Idempotent; it never removes data or the smartcare-app account.
#
#   sudo deploy/scripts/mongo-accounts.sh
#
# Reads MONGO_API_PASSWORD and MONGO_IAM_PASSWORD from the environment file and passes them to
# the container by name only (never on a command line). The root account is read inside the
# MongoDB container from its own environment; no WildFly container ever receives it.
set -Eeuo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
env_file="${SMARTCARE_ENV_FILE:-$data/smartcare.env}"
container="${SMARTCARE_MONGO_CONTAINER:-smartcare-mongodb}"
staging=/tmp/smartcare-mongo

log() { printf '%s mongo-accounts: %s\n' "$(date -u +%FT%TZ)" "$*"; }
die() { log "ERROR: $*"; exit 1; }

[ -s "$env_file" ] || die "environment file not found: $env_file"
set -a; . "$env_file"; set +a
for name in MONGO_API_PASSWORD MONGO_IAM_PASSWORD; do
  value="${!name:-}"
  [ "${#value}" -ge 16 ] && [[ "$value" =~ ^[A-Za-z0-9]+$ ]] \
    || die "$name in $env_file must be 16+ letters or digits (migrate-to-two-jvms.sh generates it)"
done
docker inspect --format '{{.State.Running}}' "$container" 2>/dev/null | grep -qx true \
  || die "container $container is not running"

docker exec "$container" rm -rf "$staging"
docker exec "$container" mkdir -p "$staging"
for f in 02-smartcare-accounts.js smartcare-roles.json audit-events.json user-directory.json; do
  docker cp "$repo/deploy/mongo/$f" "$container:$staging/$f" >/dev/null
done
log "applying deploy/mongo/02-smartcare-accounts.js to $container"
docker exec -e SMARTCARE_MONGO_AUTH=1 -e SMARTCARE_MONGO_DEFS="$staging" \
  -e MONGO_API_PASSWORD -e MONGO_IAM_PASSWORD \
  "$container" mongosh --quiet "$staging/02-smartcare-accounts.js"
docker exec "$container" rm -rf "$staging"
log "done: smartcare-api and smartcare-iam are ready; audit_events and user_directory are up to date"
