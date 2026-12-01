#!/usr/bin/env bash
# Writes the Mosquitto password file for the service accounts in smartcare.env plus any
# device accounts given as arguments:  mqtt-passwords.sh sc-001:<password> sc-002:<password>
# Device usernames must equal the deviceId (the ACL only lets them publish to their own topic).
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
# shellcheck source=/dev/null
set -a; . "$here/../versions.env"; . "${SMARTCARE_ENV_FILE:-$data/smartcare.env}"; set +a

for var in MQTT_API_PASSWORD MQTT_DETECTOR_PASSWORD MQTT_ML_PASSWORD; do
  [ "${#var}" -gt 0 ] && [ -n "${!var:-}" ] || { echo "$var is not set" >&2; exit 1; }
done

accounts=("smartcare-api:$MQTT_API_PASSWORD" "smartcare-detector:$MQTT_DETECTOR_PASSWORD" "smartcare-ml:$MQTT_ML_PASSWORD" "$@")
mkdir -p "$data/mosquitto"
tmp="$data/mosquitto/passwd.new"
: > "$tmp"
for entry in "${accounts[@]}"; do
  user="${entry%%:*}"; pass="${entry#*:}"
  [[ "$user" =~ ^[A-Za-z0-9._-]{1,64}$ ]] || { echo "invalid MQTT username: $user" >&2; exit 1; }
  [ "${#pass}" -ge 16 ] || { echo "password for $user must be at least 16 characters" >&2; exit 1; }
  docker run --rm -e MQTT_USER="$user" -e MQTT_PASS="$pass" -v "$data/mosquitto:/work" \
    "$MOSQUITTO_IMAGE" sh -c 'mosquitto_passwd -b /work/passwd.new "$MQTT_USER" "$MQTT_PASS"'
done
chmod 0600 "$tmp"
chown 1883:1883 "$tmp" 2>/dev/null || true
mv -f "$tmp" "$data/mosquitto/passwd"
echo "Wrote $data/mosquitto/passwd with ${#accounts[@]} accounts. Restart the broker:"
echo "  docker compose ... restart mosquitto"
