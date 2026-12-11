#!/usr/bin/env bash
set -euo pipefail

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
repo=$(cd "$(dirname "$0")/../.." && pwd)
script_dir="$work/deploy scripts'"
export SMARTCARE_DATA_DIR="$work/host data'"
export ACME_EMAIL=operator@example.invalid
export PATH="$work/bin:$PATH"
mkdir -p "$script_dir" "$SMARTCARE_DATA_DIR" "$work/bin" "$work/lineage"
cp "$repo/deploy/scripts/issue-certificate.sh" "$script_dir/"
printf '%s\n' 'SMARTCARE_PUBLIC_HOST=example.invalid' 'SMARTCARE_KEYSTORE_PASSWORD=test-only' \
  > "$SMARTCARE_DATA_DIR/smartcare.env"
export TEST_ROOT="$work"

cat > "$work/bin/certbot" <<'EOF'
#!/bin/sh
set -eu
while [ "$1" != --deploy-hook ]; do shift; done
shift
case "$1" in '/usr/bin/env '*) ;; *) exit 1 ;; esac
env -u SMARTCARE_DATA_DIR RENEWED_LINEAGE="$TEST_ROOT/lineage" sh -c "$1"
EOF
cat > "$script_dir/install-certificate.sh" <<'EOF'
#!/bin/sh
set -eu
printf '%s|%s\n' "$SMARTCARE_DATA_DIR" "$RENEWED_LINEAGE" >> "$TEST_ROOT/hooks"
EOF
chmod +x "$work/bin/certbot" "$script_dir/install-certificate.sh"
bash "$script_dir/issue-certificate.sh"
printf '%s|%s\n' "$SMARTCARE_DATA_DIR" "$work/lineage" \
  "$SMARTCARE_DATA_DIR" /etc/letsencrypt/live/example.invalid > "$work/expected"
diff -u "$work/expected" "$work/hooks"

mkdir "$SMARTCARE_DATA_DIR/tls"
export RENEWED_LINEAGE="$work/lineage"
cat > "$work/bin/openssl" <<'EOF'
#!/bin/sh
set -eu
case "$1 $2" in
  'verify -purpose')
    [ "${TEST_INVALID_CHAIN:-}" != yes ] ;;
  'pkcs12 -export')
    while [ "$1" != -out ]; do shift; done
    printf 'new' > "$2" ;;
  'pkcs12 -in') printf 'certificate\n' ;;
  'x509 -in')
    case "$*" in
      *subjectAltName*) [ "${TEST_NO_SAN:-}" = yes ] || printf 'DNS:example.invalid\n' ;;
      *) printf 'fingerprint\n' ;;
    esac ;;
  's_client -connect') cat >/dev/null; printf 'served\n' ;;
  'x509 -noout')
    input=$(cat)
    case "$input" in
      served) printf '%s\n' "${TEST_FINGERPRINT:-fingerprint}" ;;
      certificate) printf 'fingerprint\n' ;;
      *) exit 1 ;;
    esac ;;
esac
EOF
cat > "$work/bin/docker" <<'EOF'
#!/bin/sh
set -eu
if [ "${TEST_FAIL_RELOAD:-}" = yes ] && [ "$(cat "$SMARTCARE_DATA_DIR/tls/keystore.p12")" = new ]; then
  exit 1
fi
EOF
printf '#!/bin/sh\nexit 0\n' > "$work/bin/chown"
chmod +x "$work/bin/openssl" "$work/bin/docker" "$work/bin/chown"
install="$repo/deploy/scripts/install-certificate.sh"
keystore="$SMARTCARE_DATA_DIR/tls/keystore.p12"
bash "$install"
test "$(cat "$keystore")" = new
for failure in 'TEST_FINGERPRINT=mismatch' 'TEST_FAIL_RELOAD=yes' 'TEST_INVALID_CHAIN=yes' 'TEST_NO_SAN=yes'; do
  printf 'previous' > "$keystore"
  if env "$failure" bash "$install"; then exit 1; fi
  test "$(cat "$keystore")" = previous
done
