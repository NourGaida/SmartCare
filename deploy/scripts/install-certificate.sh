#!/usr/bin/env bash
# certbot deploy hook: converts the Let's Encrypt PEM files into the PKCS#12 key store used
# by Elytron, reloads it in the running WildFly without a restart, verifies the served
# certificate and restores the previous key store if anything goes wrong.
set -euo pipefail
umask 077

data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
# shellcheck source=/dev/null
set -a; . "${SMARTCARE_ENV_FILE:-$data/smartcare.env}"; set +a
lineage="${RENEWED_LINEAGE:-/etc/letsencrypt/live/${SMARTCARE_PUBLIC_HOST:?}}"
container="${WILDFLY_CONTAINER:-smartcare-wildfly}"
keystore="$data/tls/keystore.p12"
uid="${WILDFLY_UID:-1000}"

log() { echo "install-certificate: $*"; }
reload() {
  docker exec "$container" /opt/jboss/wildfly/bin/jboss-cli.sh --connect \
    --commands="/subsystem=elytron/key-store=smartcareKS:load(),/subsystem=elytron/key-manager=smartcareKM:init()" >/dev/null
}
served_fingerprint() {
  timeout 15 openssl s_client -connect 127.0.0.1:443 -servername "$SMARTCARE_PUBLIC_HOST" \
    -verify_hostname "$SMARTCARE_PUBLIC_HOST" -verify_return_error </dev/null 2>/dev/null \
    | openssl x509 -noout -fingerprint -sha256
}

exec 9>"$data/tls/.certificate.lock"
flock --nonblock 9 || { log "another certificate installation is active"; exit 1; }
openssl verify -purpose sslserver -verify_hostname "$SMARTCARE_PUBLIC_HOST" \
  -untrusted "$lineage/chain.pem" "$lineage/cert.pem" >/dev/null
san=$(openssl x509 -in "$lineage/cert.pem" -noout -ext subjectAltName)
[[ "$san" == *DNS:* ]] || { log "certificate has no DNS subject alternative name"; exit 1; }

new=$(mktemp "$keystore.new.XXXXXX")
trap 'rm -f -- "$new"' EXIT
openssl pkcs12 -export -in "$lineage/fullchain.pem" -inkey "$lineage/privkey.pem" \
  -name smartcare -out "$new" -passout env:SMARTCARE_KEYSTORE_PASSWORD
expected=$(openssl x509 -in "$lineage/cert.pem" -noout -fingerprint -sha256)
packaged=$(openssl pkcs12 -in "$new" -passin env:SMARTCARE_KEYSTORE_PASSWORD -clcerts -nokeys \
  | openssl x509 -noout -fingerprint -sha256)
[ "$packaged" = "$expected" ] || { log "PKCS#12 leaf differs from the verified certificate"; exit 1; }
chown "$uid" "$new"; chmod 0600 "$new"

had_keystore=false
if [ -s "$keystore" ]; then
  cp -p "$keystore" "$keystore.previous"
  had_keystore=true
fi
mv -f "$new" "$keystore"
if ! reload || ! served=$(served_fingerprint) || [ "$served" != "$expected" ]; then
  log "could not verify the new certificate in WildFly; restoring the previous key store"
  if "$had_keystore"; then
    mv -f "$keystore.previous" "$keystore"
    reload || log "previous key store restored on disk; WildFly reload requires operator attention"
  else
    rm -f "$keystore"
  fi
  exit 1
fi
log "installed $(openssl x509 -in "$lineage/cert.pem" -noout -subject -enddate | tr '\n' ' ')"
