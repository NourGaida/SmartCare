#!/usr/bin/env bash
# Read-only checks of the public endpoint, from any machine:  ./verify-public.sh smart-care.example.org
# Confirms that WildFly (not Caddy) terminates TLS, HSTS is sent on every HTTPS response
# class, HTTP redirects to HTTPS, legacy TLS is refused and a CAA policy is published.
set -uo pipefail

host="${1:?usage: verify-public.sh <host>}"
failures=0
pass() { printf '  PASS  %s\n' "$*"; }
fail() { printf '  FAIL  %s\n' "$*"; failures=$((failures + 1)); }

headers() { curl -sS --max-time 15 -o /dev/null -D - "$@" 2>/dev/null | tr -d '\r'; }
status_of() { awk 'toupper($1) ~ /^HTTP/ {code=$2} END {print code}'; }

echo "DNS"
a=$(dig +short "$host" A | tail -n1); [ -n "$a" ] && pass "A $a" || fail "no A record"
caa=""; name="$host"
while [ -n "$name" ]; do  # RFC 8659: the closest CAA record set up the tree applies
  caa=$(dig +short "$name" CAA)
  [ -n "$caa" ] && break
  [[ "$name" == *.* ]] && name="${name#*.}" || name=""
done
if [ -n "$caa" ]; then pass "CAA at $name: $(echo "$caa" | tr '\n' ' ')"; else fail "no CAA record for $host or any parent"; fi

echo "HTTP"
h=$(headers "http://$host/smartcare/frontends/frontoffice/")
code=$(status_of <<<"$h"); loc=$(awk -F': ' 'tolower($1)=="location"{print $2}' <<<"$h")
[[ "$code" =~ ^30[1278]$ && "$loc" == https://* ]] && pass "HTTP $code -> $loc" || fail "HTTP did not redirect to HTTPS (status ${code:-none})"

echo "HTTPS"
for path in /smartcare/frontends/frontoffice/ / /smartcare/api/patients /iam/api/session /no-such-page; do
  h=$(headers "https://$host$path"); code=$(status_of <<<"$h")
  server=$(awk -F': ' 'tolower($1)=="server"{print $2}' <<<"$h")
  hsts=$(awk -F': ' 'tolower($1)=="strict-transport-security"{print $2}' <<<"$h")
  if [ -n "$hsts" ]; then pass "$path HTTP $code HSTS: $hsts"; else fail "$path HTTP ${code:-none} without HSTS"; fi
  [[ "${server,,}" == *caddy* ]] && fail "$path still served by Caddy"
done
h=$(headers "https://$host/iam/api/internal/sessions/introspect" -X POST)
[ "$(status_of <<<"$h")" = "404" ] && pass "private IAM introspection hidden (404)" || fail "introspection endpoint reachable from the Internet"

echo "TLS"
cert=$(echo | openssl s_client -connect "$host:443" -servername "$host" 2>/dev/null)
if [ -n "$cert" ]; then
  pass "$(openssl x509 -noout -issuer <<<"$cert") / $(openssl x509 -noout -enddate <<<"$cert")"
else
  fail "no TLS handshake"
fi
for v in tls1_2 tls1_3; do
  echo | openssl s_client -connect "$host:443" -servername "$host" -"$v" >/dev/null 2>&1 && pass "$v accepted" || fail "$v refused"
done
for v in tls1 tls1_1; do
  echo | openssl s_client -connect "$host:443" -servername "$host" -"$v" >/dev/null 2>&1 && fail "$v accepted" || pass "$v refused"
done

echo
echo "SSL Labs (run a fresh scan): https://www.ssllabs.com/ssltest/analyze.html?d=$host&clearCache=on"
[ "$failures" -eq 0 ] && echo "All checks passed." || echo "$failures check(s) failed."
exit "$failures"
