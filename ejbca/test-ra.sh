#!/usr/bin/env bash
# Runs one certificate through the RA: alice requests, officer1 approves, alice downloads.
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")"
API=http://localhost:8080/api/v1
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
die() { echo "FAILED: $*" >&2; exit 1; }
field() { sed -n "s/.*\"$1\":\"\([^\"]*\)\".*/\1/p" <<<"$2"; }
call() { curl -sS -H 'Content-Type: application/json' "$@"; }

login() {
  local reply token
  reply=$(call -d "{\"username\":\"$1\",\"password\":\"$(cat "credentials/ad-$1.password")\"}" "$API/auth/login") \
    || die "the RA is not running, start ./run-ra.sh in another window"
  token=$(field token "$reply"); [ -n "$token" ] || die "login of $1: $reply"
  echo "$token"
}
ALICE=$(login alice); OFFICER=$(login officer1); echo "1. Login: alice, officer1"

openssl req -new -newkey rsa:2048 -nodes -keyout "$WORK/key.pem" -out "$WORK/csr.pem" -subj "/CN=alice" 2>/dev/null
csr=$(awk '{ sub(/\r$/, ""); printf "%s\\n", $0 }' "$WORK/csr.pem")
reply=$(call -H "Authorization: Bearer $ALICE" -d "{\"csrPem\":\"$csr\",\"certificateType\":\"USER_AUTHENTICATION\"}" "$API/certificates/requests")
id=$(field requestId "$reply"); [ -n "$id" ] || die "request: $reply"
echo "2. alice sent a request: $id ($(field status "$reply"))"

reply=$(call -X POST -H "Authorization: Bearer $OFFICER" "$API/certificates/requests/$id/approve")
[ "$(field status "$reply")" = ISSUED ] || die "approval: $reply"
echo "3. officer1 approved, EJBCA issued the certificate"

reply=$(call -H "Authorization: Bearer $ALICE" "$API/certificates/requests/$id/certificate")
pem=$(field certificatePem "$reply"); [ -n "$pem" ] || die "download: $reply"
echo "4. alice downloaded it:"
printf '%b' "$pem" | openssl x509 -noout -subject -issuer -enddate
echo "SUCCESS"
