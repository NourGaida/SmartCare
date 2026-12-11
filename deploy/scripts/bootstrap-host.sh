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
install -d -m 0770 -o "$container_uid" -g "$deploy_user" "$data/deployments" "$data/tls"
install -d -m 0755 -o "$deploy_user" -g "$deploy_user" "$data/acme" "$data/acme/.well-known" "$data/acme/.well-known/acme-challenge"
install -d -m 0750 -o 1883 -g "$deploy_user" "$data/mosquitto"
[ -f "$data/smartcare.env" ] || install -m 0600 -o "$deploy_user" -g "$deploy_user" /dev/null "$data/smartcare.env"

# Only SSH, HTTP (ACME + redirect) and HTTPS reach the host. MongoDB, MQTT, the WildFly
# management port (9990) and the old Caddy/Node-RED ports stay closed.
ufw default deny incoming
ufw default allow outgoing
ufw allow OpenSSH
ufw allow 80/tcp
ufw allow 443/tcp
ufw --force enable

echo "Host ready. Next: fill $data/smartcare.env (see deploy/.env.example), run"
echo "deploy/scripts/mqtt-passwords.sh, start the stack, then deploy/scripts/issue-certificate.sh."
echo "Also restrict the Lightsail instance firewall to TCP 22, 80 and 443."
