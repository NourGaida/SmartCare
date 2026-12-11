#!/usr/bin/env bash
# One-time preparation of the Lightsail host (run as root: sudo ./bootstrap-host.sh).
# Installs Docker, Compose and certbot from the Ubuntu archive, creates the SmartCare data
# directories and restricts the host firewall to SSH, HTTP and HTTPS.
set -euo pipefail

data="${SMARTCARE_DATA_DIR:-/srv/smartcare}"
deploy_user="${DEPLOY_USER:-${SUDO_USER:-ubuntu}}"
# The WildFly image runs as "jboss" (uid 1000); on Ubuntu the default user is also uid 1000.
container_uid="${WILDFLY_UID:-1000}"

. /etc/os-release
if [ "${VERSION_ID:-}" != "26.04" ]; then
  echo "WARNING: expected Ubuntu 26.04 LTS, found ${PRETTY_NAME:-unknown}. Continuing." >&2
fi

apt-get update
apt-get install -y --no-install-recommends docker.io docker-compose-v2 certbot openssl curl dnsutils ufw python3
systemctl enable --now docker
usermod -aG docker "$deploy_user"

install -d -m 0750 -o "$deploy_user" -g "$deploy_user" "$data" "$data/releases"
# Two JVMs (ADR-0017): each one scans its own deployments directory. They are siblings of the
# one-JVM deployments/ (WildFly scans subdirectories), which a new host does not need.
install -d -m 0770 -o "$container_uid" -g "$deploy_user" "$data/deployments-api" "$data/deployments-iam" "$data/tls"
install -d -m 0755 -o "$deploy_user" -g "$deploy_user" "$data/acme" "$data/acme/.well-known" "$data/acme/.well-known/acme-challenge"
install -d -m 0750 -o 1883 -g "$deploy_user" "$data/mosquitto"
# Service-token files, one directory per JVM, mounted read-only (rotate-service-token.sh).
install -d -m 0700 -o "$container_uid" -g "$container_uid" "$data/secrets" "$data/secrets/api" "$data/secrets/iam"
[ -f "$data/smartcare.env" ] || install -m 0600 -o "$deploy_user" -g "$deploy_user" /dev/null "$data/smartcare.env"
# One MongoDB account per JVM (ADR-0017): random passwords, written once, never printed.
for name in MONGO_API_PASSWORD MONGO_IAM_PASSWORD; do
  if [ -z "$(sed -n "s/^$name=//p" "$data/smartcare.env" | tail -n1)" ]; then
    sed -i "/^$name=\$/d" "$data/smartcare.env"
    printf '%s=%s\n' "$name" "$(openssl rand -hex 24)" >> "$data/smartcare.env"
    echo "generated $name in $data/smartcare.env"
  fi
done
# Service-token files for both JVMs (from SMARTCARE_SERVICE_TOKEN, or a new random token).
SMARTCARE_DATA_DIR="$data" SMARTCARE_ENV_FILE="$data/smartcare.env" WILDFLY_UID="$container_uid" \
  "$(cd "$(dirname "$0")" && pwd)/rotate-service-token.sh" --init
# A new host starts with two JVMs. A host that already runs the one-JVM stack (WARs directly in
# deployments/) keeps its layout until migrate-to-two-jvms.sh moves it.
if [ ! -f "$data/stack-layout" ] && ! ls "$data"/deployments/smartcare-*.war >/dev/null 2>&1; then
  echo two-jvm > "$data/stack-layout"
  chown "$deploy_user:$deploy_user" "$data/stack-layout"
fi

# Only SSH, HTTP (ACME + redirect) and HTTPS reach the host. MongoDB, MQTT, the WildFly
# management port (9990) and the old Caddy/Node-RED ports stay closed.
ufw default deny incoming
ufw default allow outgoing
ufw allow OpenSSH
ufw allow 80/tcp
ufw allow 443/tcp
ufw --force enable

echo "Host ready. MongoDB passwords and service-token files are in place. Next: fill the rest of"
echo "$data/smartcare.env (see deploy/.env.example), run deploy/scripts/mqtt-passwords.sh,"
echo "start the stack, then deploy/scripts/issue-certificate.sh (deploy/README.md)."
echo "Also restrict the Lightsail instance firewall to TCP 22, 80 and 443."
