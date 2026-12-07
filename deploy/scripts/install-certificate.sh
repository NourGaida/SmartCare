#!/usr/bin/env bash
# certbot deploy hook: converts the Let's Encrypt PEM files into the PKCS#12 key store used
# by Elytron, reloads it in the running WildFly without a restart, verifies the served
# certificate and restores the previous key store if anything goes wrong.
set -euo pipefail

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
  echo | openssl s_client -connect 127.0.0.1:443 -servername "$SMARTCARE_PUBLIC_HOST" 2>/dev/null \
    | openssl x509 -noout -fingerprint -sha256
}

new="$keystore.new"
openssl pkcs12 -export -in "$lineage/fullchain.pem" -inkey "$lineage/privkey.pem" \
  -name smartcare -out "$new" -passout env:SMARTCARE_KEYSTORE_PASSWORD
expected=$(openssl x509 -in "$lineage/cert.pem" -noout -fingerprint -sha256)
chown "$uid" "$new"; chmod 0600 "$new"

had_keystore=false
if [ -s "$keystore" ]; then
  cp -p "$keystore" "$keystore.previous"
  had_keystore=true
fi
mv -f "$new" "$keystore"
if ! reload || [ "$(served_fingerprint)" != "$expected" ]; then
  log "could not verify the new certificate in WildFly; restoring the previous key store"
  if "$had_keystore"; then
    mv -f "$keystore.previous" "$keystore"
    reload
  else
    rm -f "$keystore"
  fi
  exit 1
fi
log "installed $(openssl x509 -in "$lineage/cert.pem" -noout -subject -enddate | tr '\n' ' ')"
