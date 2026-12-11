#!/usr/bin/env bash
# Obtains the Let's Encrypt certificate through WildFly's ACME webroot (HTTP-01 on port 80)
# and installs it into the Elytron key store. certbot remembers the deploy hook, so the
# Ubuntu certbot timer renews and reinstalls it automatically.
#   sudo ACME_EMAIL=you@example.org ./issue-certificate.sh [--staging]
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
# shellcheck source=/dev/null
set -a; . "${SMARTCARE_ENV_FILE:-$data/smartcare.env}"; set +a
: "${SMARTCARE_PUBLIC_HOST:?set in smartcare.env}"
: "${ACME_EMAIL:?set ACME_EMAIL}"

# Certbot parses the executable and calls the hook through a shell.
shell_quote() { printf "'%s'" "${1//\'/\'\\\'\'}"; }
hook="/usr/bin/env $(shell_quote "SMARTCARE_DATA_DIR=$data") $(shell_quote "$here/install-certificate.sh")"

certbot certonly --webroot --webroot-path "$data/acme" \
  --domain "$SMARTCARE_PUBLIC_HOST" --email "$ACME_EMAIL" --agree-tos --non-interactive \
  --key-type ecdsa --elliptic-curve secp256r1 \
  --deploy-hook "$hook" "$@"

# certbot only runs the deploy hook when a certificate was actually issued or renewed.
RENEWED_LINEAGE="/etc/letsencrypt/live/$SMARTCARE_PUBLIC_HOST" "$here/install-certificate.sh"
