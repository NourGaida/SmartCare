#!/usr/bin/env bash
# The API -> IAM service token as files, rotated without a restart (TASK 03, decision D2, ADR-0017).
#
#   sudo deploy/scripts/rotate-service-token.sh --init     before the first two-JVM start
#   sudo deploy/scripts/rotate-service-token.sh --rotate   any time the stack is running
#
# Files (directories 0700, files 0400, owned by the WildFly container user; mounted read-only):
#   $SMARTCARE_DATA_DIR/secrets/api/service-token            the token the API sends
#   $SMARTCARE_DATA_DIR/secrets/iam/service-token            the token IAM accepts
#   $SMARTCARE_DATA_DIR/secrets/iam/service-token-previous   also accepted during a rotation; empty otherwise
# Both JVMs re-read their files every 5 s (ServiceTokenSource); a missing or invalid file keeps
# the last valid token and logs an error.
#
# --init: writes the files from SMARTCARE_SERVICE_TOKEN in the environment file (so the one-JVM
#   stack, which still reads that variable, keeps working after a rollback), or from a new random
#   value written back to the environment file. Leaves existing files alone.
# --rotate: four steps, each followed by a wait longer than the reload interval and a probe through
#   the edge (a made-up session cookie must get 401 from the API: 503 would mean IAM refused the
#   API's token). Old and new tokens overlap, so no request fails:
#     1. IAM previous <- old;  2. IAM current <- new;  3. API <- new;  4. IAM previous <- empty.
#   A failed probe puts back the files of the step that failed and of the steps before it, then
#   stops. The environment file gets the new value only after the last probe.
# Token values are never printed.
set -Eeuo pipefail

data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
env_file="${SMARTCARE_ENV_FILE:-$data/smartcare.env}"
container_uid="${WILDFLY_UID:-1000}"
edge="${SMARTCARE_EDGE_CONTAINER:-smartcare-wildfly}"
wait_seconds="${SMARTCARE_TOKEN_RELOAD_WAIT:-7}"
secrets="$data/secrets"
api_current="$secrets/api/service-token"
iam_current="$secrets/iam/service-token"
iam_previous="$secrets/iam/service-token-previous"

log() { printf '%s rotate-service-token: %s\n' "$(date -u +%FT%TZ)" "$*"; }
die() { log "ERROR: $*"; exit 1; }

write_secret() { # write_secret <file> <value>: atomic replace (rename), value never on a command line
  local file="$1" tmp
  tmp="$(dirname "$file")/.$(basename "$file").tmp"
  ( umask 077; printf '%s\n' "$2" > "$tmp" )
  chown "$container_uid:$container_uid" "$tmp"
  chmod 0400 "$tmp"
  mv -f "$tmp" "$file"
}

read_secret() { tr -d '[:space:]' < "$1"; }

new_token() { openssl rand -hex 32; }

env_token() { # the SMARTCARE_SERVICE_TOKEN value in the environment file, if any
  sed -n 's/^SMARTCARE_SERVICE_TOKEN=//p' "$env_file" | tail -n1 | tr -d "\"'[:space:]"
}

save_env_token() { # save_env_token <value>: replace or append, keeping the file's owner and mode
  local tmp="$env_file.rotate.$$"
  ( umask 077
    NEW_TOKEN="$1" awk 'BEGIN { done = 0 }
      /^SMARTCARE_SERVICE_TOKEN=/ { print "SMARTCARE_SERVICE_TOKEN=" ENVIRON["NEW_TOKEN"]; done = 1; next }
      { print }
      END { if (!done) print "SMARTCARE_SERVICE_TOKEN=" ENVIRON["NEW_TOKEN"] }' "$env_file" > "$tmp" )
  cat "$tmp" > "$env_file"
  rm -f "$tmp"
}

probe() { # probe <step>: a made-up cookie must reach IAM and come back 401
  local status
  sleep "$wait_seconds"
  status=$(docker exec "$edge" bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 \
      && printf "GET /smartcare/api/patients HTTP/1.0\r\nCookie: SMARTCARE_SESSION=rotation-probe-not-a-session\r\n\r\n" >&3 \
      && head -n1 <&3' 2>/dev/null | awk '{print $2}' || true)
  if [ "$status" = 401 ]; then
    log "$1: probe OK (401 from the API, IAM accepted its token)"
    return 0
  fi
  log "$1: probe FAILED (got ${status:-no answer}, expected 401)"
  return 1
}

[ "$(id -u)" = 0 ] || die "run as root (sudo)"
[ -s "$env_file" ] || die "environment file not found: $env_file"
install -d -m 0700 -o "$container_uid" -g "$container_uid" "$secrets" "$secrets/api" "$secrets/iam"

case "${1:-}" in
  --init)
    if [ -s "$api_current" ] && [ -s "$iam_current" ]; then
      log "token files already exist; nothing to do (use --rotate to change the token)"
      exit 0
    fi
    token="$(env_token)"
    if [ "${#token}" -lt 32 ]; then
      token="$(new_token)"
      save_env_token "$token"
      log "generated a new token and saved it as SMARTCARE_SERVICE_TOKEN in $env_file"
    else
      log "using SMARTCARE_SERVICE_TOKEN from $env_file"
    fi
    write_secret "$api_current" "$token"
    write_secret "$iam_current" "$token"
    write_secret "$iam_previous" ""
    unset token
    log "wrote $api_current, $iam_current and an empty $iam_previous"
    ;;
  --rotate)
    [ -s "$api_current" ] && [ -s "$iam_current" ] || die "no token files: run --init first"
    docker inspect --format '{{.State.Running}}' "$edge" 2>/dev/null | grep -qx true || die "$edge is not running"
    old="$(read_secret "$iam_current")"
    [ "${#old}" -ge 32 ] || die "$iam_current does not hold a valid token"
    [ "$(read_secret "$api_current")" = "$old" ] || die "the API and IAM token files differ: fix them before rotating"
    probe "before rotating" || die "the stack does not answer as expected; nothing was changed"
    new="$(new_token)"

    write_secret "$iam_previous" "$old"
    if ! probe "1/4 IAM accepts the current token as previous"; then
      write_secret "$iam_previous" ""
      die "rotation stopped at step 1; files restored"
    fi
    write_secret "$iam_current" "$new"
    if ! probe "2/4 IAM accepts the new and the previous token"; then
      write_secret "$iam_current" "$old"; write_secret "$iam_previous" ""
      die "rotation stopped at step 2; files restored"
    fi
    write_secret "$api_current" "$new"
    if ! probe "3/4 the API sends the new token"; then
      write_secret "$api_current" "$old"; sleep "$wait_seconds"
      write_secret "$iam_current" "$old"; write_secret "$iam_previous" ""
      die "rotation stopped at step 3; files restored"
    fi
    write_secret "$iam_previous" ""
    if ! probe "4/4 IAM no longer accepts the old token"; then
      write_secret "$iam_previous" "$old"
      die "rotation stopped at step 4; the old token is accepted again as previous. Check the API logs, then run --rotate again"
    fi
    save_env_token "$new"
    unset old new
    log "DONE: the service token was rotated; SMARTCARE_SERVICE_TOKEN in $env_file holds the new value"
    ;;
  *)
    die "usage: rotate-service-token.sh --init | --rotate"
    ;;
esac
