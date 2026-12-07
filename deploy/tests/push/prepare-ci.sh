#!/usr/bin/env bash
# CI-only secrets/certificate preparation. Does not contact a server or start a container.
set +x
set -euo pipefail
umask 077
data="${SMARTCARE_DATA_DIR:?CI data directory required}"
fixture="${PUSH_CI_DIR:?CI fixture directory required}"
[ "${CI:-}" = true ] || { echo 'push-ci: this helper is CI-only' >&2; exit 1; }
case "$(realpath -m "$data")" in "$(realpath "${RUNNER_TEMP:?}")"/*) ;; *) echo 'push-ci: data must be under RUNNER_TEMP' >&2; exit 1;; esac
case "$(realpath -m "$fixture")" in "$(realpath "$RUNNER_TEMP")"/*) ;; *) echo 'push-ci: fixture must be under RUNNER_TEMP' >&2; exit 1;; esac
mkdir -p "$fixture"
bash deploy/scripts/vapid-keys.sh "$data/smartcare.env"
# RFC documentation URI is a fixture claim, not a deployment team contact.
printf '\nVAPID_SUBJECT=https://www.rfc-editor.org/rfc/rfc8292\nPUSH_ENDPOINT_ALLOWLIST=push-ci.smartcare.test\n' >> "$data/smartcare.env"
node deploy/tests/push/fake-push.mjs prepare "$fixture" "$data/smartcare.env"
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -sha256 -days 1 \
  -subj '/CN=push-ci.smartcare.test' -addext 'subjectAltName=DNS:push-ci.smartcare.test' \
  -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,digitalSignature,keyCertSign' \
  -addext 'extendedKeyUsage=serverAuth' -keyout "$fixture/server.key" -out "$fixture/server.crt" 2>/dev/null
# Preserve the JDK's standard roots, adding the throwaway certificate to this CI-only copy.
"${JAVA_HOME:?}/bin/keytool" -importkeystore -noprompt -srckeystore "$JAVA_HOME/lib/security/cacerts" \
  -srcstorepass changeit -destkeystore "$fixture/truststore.p12" -deststoretype PKCS12 \
  -deststorepass push-ci-only >/dev/null 2>&1
"$JAVA_HOME/bin/keytool" -importcert -noprompt -alias push-ci-only -file "$fixture/server.crt" \
  -keystore "$fixture/truststore.p12" -storepass push-ci-only >/dev/null 2>&1
# This store contains public certificates only; allow the unprivileged API user to read it.
chmod 0644 "$fixture/truststore.p12"
printf 'push-ci: generated isolated keys, browser subscription and TLS trust fixture\n'
