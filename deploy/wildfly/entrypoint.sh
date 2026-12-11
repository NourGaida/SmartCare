#!/usr/bin/env bash
# Starts one SmartCare WildFly JVM. SMARTCARE_ROLE selects the configuration baked into the
# image (standalone-<role>.xml):
#   edge  the public JVM: TLS on 8443, ACME, security headers, the API WAR, /iam proxied
#   iam   the IAM JVM: 8080 for browser traffic through the edge, 8081 for introspection
# Validates the secrets the role needs, makes sure the edge has a key store, then starts WildFly.
set -euo pipefail

fail() { echo "smartcare-entrypoint: $*" >&2; exit 64; }

role="${SMARTCARE_ROLE:-}"
case "$role" in
  edge|iam) ;;
  *) fail "SMARTCARE_ROLE must be 'edge' or 'iam' (got '${role}')" ;;
esac

# The API -> IAM service token: from SMARTCARE_SERVICE_TOKEN_FILE when set (Compose mounts the
# secret files read-only), otherwise from SMARTCARE_SERVICE_TOKEN. Never printed.
if [ -n "${SMARTCARE_SERVICE_TOKEN_FILE:-}" ]; then
  [ -r "$SMARTCARE_SERVICE_TOKEN_FILE" ] || fail "SMARTCARE_SERVICE_TOKEN_FILE is not readable: $SMARTCARE_SERVICE_TOKEN_FILE"
  token="$(tr -d '[:space:]' < "$SMARTCARE_SERVICE_TOKEN_FILE")"
else
  token="${SMARTCARE_SERVICE_TOKEN:-}"
fi
[ "${#token}" -ge 32 ] || fail "the service token must be at least 32 characters (API -> IAM trust)"
unset token

if [ "$role" = iam ]; then
  # IntrospectionResource only answers on this port, and only to direct (non-proxied) callers.
  export SMARTCARE_IAM_INTERNAL_PORT=8081
else
  [ -n "${SMARTCARE_KEYSTORE_PASSWORD:-}" ] || fail "SMARTCARE_KEYSTORE_PASSWORD is not set"
  [ "${#SMARTCARE_KEYSTORE_PASSWORD}" -ge 12 ] || fail "SMARTCARE_KEYSTORE_PASSWORD must be at least 12 characters"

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
fi

echo "smartcare-entrypoint: starting the $role JVM ($(java -version 2>&1 | head -n1))"
exec "$@" --server-config="standalone-$role.xml"
