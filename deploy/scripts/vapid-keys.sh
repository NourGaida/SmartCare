#!/usr/bin/env bash
# Deployment owner runs this explicitly. The optional argument is for local/CI temporary files.
set +x
set -euo pipefail
umask 077

fail() { printf 'vapid-keys: %s\n' "$1" >&2; exit 1; }
env_file="${1:-/srv/smartcare/smartcare.env}"
[ "$#" -le 1 ] || fail 'usage: vapid-keys.sh [environment-file]'
[ -f "$env_file" ] && [ ! -L "$env_file" ] || fail 'an existing regular, non-symlink environment file is required'
command -v openssl >/dev/null || fail 'openssl is required'
lock="${env_file}.vapid-lock"
mkdir -- "$lock" 2>/dev/null || fail 'key generation is locked; another invocation may be active'
work=''
cleanup() {
  if [ -n "$work" ]; then
    rm -f -- "$work/key.pem" "$work/private.der" "$work/public.der"
    rmdir -- "$work"
  fi
  rmdir -- "$lock"
}
trap cleanup EXIT

# Blank template placeholders are allowed. Any nonempty value, even just one half,
# refuses generation. Inspect text without sourcing/executing the environment file.
if awk '
  /^[ \t]*(export[ \t]+)?VAPID_(PUBLIC|PRIVATE)_KEY[ \t]*=/ {
    value=$0; sub(/^[^=]*=/,"",value); sub(/[ \t]*#.*/,"",value)
    gsub(/^[ \t\r]+|[ \t\r]+$/,"",value)
    if (value != "" && value != "\"\"" && value != "\047\047") found=1
  }
  END { exit !found }
' "$env_file"; then
  fail 'existing VAPID key material found; refusing to replace a full or partial pair'
fi

work=$(mktemp -d "$(dirname -- "$env_file")/.vapid.XXXXXXXX")
openssl ecparam -name prime256v1 -genkey -noout -out "$work/key.pem" 2>/dev/null
openssl ec -in "$work/key.pem" -outform DER -out "$work/private.der" 2>/dev/null
openssl ec -in "$work/key.pem" -pubout -conv_form uncompressed -outform DER -out "$work/public.der" 2>/dev/null

# OpenSSL SEC1 ECPrivateKey: SEQUENCE(version=1, OCTET STRING of exactly 32 bytes,
# prime256v1 parameters, uncompressed public point). Reject an unexpected encoding.
prefix=$(od -An -tx1 -N7 "$work/private.der" | tr -d ' \n\r')
[ "$prefix" = '30770201010420' ] || fail 'unexpected OpenSSL P-256 private-key encoding'
private=$(dd if="$work/private.der" bs=1 skip=7 count=32 2>/dev/null | openssl base64 -A | tr '+/' '-_' | tr -d '=')
public=$(tail -c 65 "$work/public.der" | openssl base64 -A | tr '+/' '-_' | tr -d '=')
[ "${#private}" -eq 43 ] && [ "${#public}" -eq 87 ] || fail 'unexpected VAPID key size'

# Set restrictive permissions before appending any key. Neither value is printed.
chmod 0600 -- "$env_file"
printf '\nVAPID_PUBLIC_KEY=%s\nVAPID_PRIVATE_KEY=%s\n' "$public" "$private" >> "$env_file"
unset private public
printf 'vapid-keys: appended a new key pair; environment file restricted to owner access\n'
