#!/usr/bin/env bash
# Only a disposable local stack may use these TLS fixtures.
set -euo pipefail
umask 077
data=$(realpath -m "${SMARTCARE_DATA_DIR:?set smoke data directory}")
tmp=$(realpath -m "${RUNNER_TEMP:?set smoke workspace}")
[[ "${CI:-}" == true && "$data" == "$tmp/"* ]] || exit 1
set -a; . "$data/smartcare.env"; set +a
[ "$SMARTCARE_PUBLIC_HOST" = localhost ] || exit 1
fixture="$data/tls"
cat > "$fixture/leaf.ext" <<'EXTENSIONS'
subjectAltName=DNS:localhost
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature
extendedKeyUsage=serverAuth
subjectKeyIdentifier=hash
authorityKeyIdentifier=keyid,issuer
EXTENSIONS
openssl req -new -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -noenc \
  -days 1 -subj '/CN=SmartCare native smoke CA' -addext 'basicConstraints=critical,CA:TRUE' \
  -addext 'keyUsage=critical,keyCertSign,cRLSign' -addext 'subjectKeyIdentifier=hash' \
  -keyout "$fixture/ca.key" -out "$fixture/ca.crt"
openssl req -new -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -noenc -subj '/CN=localhost' \
  -keyout "$fixture/leaf.key" -out "$fixture/leaf.csr"
openssl x509 -req -in "$fixture/leaf.csr" -CA "$fixture/ca.crt" -CAkey "$fixture/ca.key" \
  -set_serial 1 -days 1 -extfile "$fixture/leaf.ext" -out "$fixture/leaf.crt"
openssl verify -x509_strict -CAfile "$fixture/ca.crt" -verify_hostname localhost "$fixture/leaf.crt"
openssl pkcs12 -export -name smartcare -in "$fixture/leaf.crt" -inkey "$fixture/leaf.key" \
  -certfile "$fixture/ca.crt" -out "$fixture/keystore.p12" -passout env:SMARTCARE_KEYSTORE_PASSWORD
rm -f -- "$fixture"/{ca.key,leaf.key,leaf.csr,leaf.ext}
