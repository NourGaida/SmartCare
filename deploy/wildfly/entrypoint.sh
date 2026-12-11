#!/usr/bin/env bash
# Validates the runtime secrets, makes sure a key store exists, then starts WildFly.
set -euo pipefail

fail() { echo "smartcare-entrypoint: $*" >&2; exit 64; }

[ -n "${SMARTCARE_KEYSTORE_PASSWORD:-}" ] || fail "SMARTCARE_KEYSTORE_PASSWORD is not set"
[ "${#SMARTCARE_KEYSTORE_PASSWORD}" -ge 12 ] || fail "SMARTCARE_KEYSTORE_PASSWORD must be at least 12 characters"
token="${SMARTCARE_SERVICE_TOKEN:-}"
[ "${#token}" -ge 32 ] || fail "SMARTCARE_SERVICE_TOKEN must be at least 32 characters (API -> IAM trust)"
unset token

keystore="${SMARTCARE_KEYSTORE_PATH:-/opt/smartcare/tls/keystore.p12}"
keytool_bin="${JAVA_HOME:+$JAVA_HOME/bin/}keytool"
challenge_dir="${SMARTCARE_ACME_WEBROOT:-/opt/smartcare/acme}/.well-known/acme-challenge"
[ -d "$challenge_dir" ] && [ -r "$challenge_dir" ] && [ -x "$challenge_dir" ] ||
  fail "ACME challenge directory missing or inaccessible: $challenge_dir"
if [ ! -s "$keystore" ]; then
  # First boot only: a short-lived self-signed certificate lets the HTTPS listener start
  # so the ACME HTTP-01 challenge can be answered on port 80. issue-certificate.sh then
  # replaces it and reloads Elytron without a restart.
  host="${SMARTCARE_PUBLIC_HOST:-localhost}"
  echo "smartcare-entrypoint: no key store at $keystore, creating a temporary self-signed one for $host"
  mkdir -p "$(dirname "$keystore")"
  "$keytool_bin" -genkeypair -alias smartcare -keyalg EC -groupname secp256r1 \
    -dname "CN=$host" -ext "SAN=dns:$host" -validity 7 \
    -storetype PKCS12 -keystore "$keystore" -storepass:env SMARTCARE_KEYSTORE_PASSWORD >/dev/null
  chmod 600 "$keystore"
fi
[ -r "$keystore" ] || fail "TLS key store is unreadable by the WildFly user"
"$keytool_bin" -list -alias smartcare -storetype PKCS12 -keystore "$keystore" \
  -storepass:env SMARTCARE_KEYSTORE_PASSWORD >/dev/null || fail "TLS key store or its smartcare alias is invalid"
exec "$@"
