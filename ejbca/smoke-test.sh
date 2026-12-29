#!/usr/bin/env bash
# Enrols, checks and revokes a certificate through the EJBCA REST API, using the
# same client certificate as the RA web application.
set -euo pipefail
cd "$(dirname "$0")"
set -a; . ./.env; set +a
tmp=$(mktemp -d); trap 'rm -rf "${tmp:?}"' EXIT
base="https://${EJBCA_HOSTNAME}:${EJBCA_HTTPS_PORT}/ejbca/ejbca-rest-api/v1"
ocsp="http://${EJBCA_HOSTNAME}:${EJBCA_HTTP_PORT}/ejbca/publicweb/status/ocsp"

ok() { echo "PASS  $*"; }
fail() { echo "FAIL  $*" >&2; exit 1; }
json() { sed -n "s/.*\"$1\" *: *\"\([^\"]*\)\".*/\1/p"; }

# curl wants PEM; the key stays in a private temp directory
export P12_PASS="$EJBCA_CLIENT_P12_PASSWORD"
(umask 077; openssl pkcs12 -in certs/ra-web-client.p12 -passin env:P12_PASS -nodes -out "$tmp/client.pem" 2>/dev/null ||
  openssl pkcs12 -legacy -in certs/ra-web-client.p12 -passin env:P12_PASS -nodes -out "$tmp/client.pem")
api() { curl -sS --noproxy '*' --cacert certs/management-ca.pem --cert "$tmp/client.pem" -H 'Content-Type: application/json' "$@"; }

# enrol <certificate profile> <end entity profile> <CA> <subject>
enrol() {
  openssl req -new -newkey rsa:2048 -nodes -keyout "$tmp/key.pem" -subj "$4" -out "$tmp/csr.pem" 2>/dev/null
  printf '{"certificate_request":"%s","certificate_profile_name":"%s","end_entity_profile_name":"%s","certificate_authority_name":"%s","username":"ra-smoke-test","password":"%s","include_chain":true}' \
    "$(awk '{printf "%s\\n",$0}' "$tmp/csr.pem")" "$1" "$2" "$3" "$(openssl rand -hex 16)" > "$tmp/req.json"
  api -o "$tmp/resp.json" -w '%{http_code}' -X POST "$base/certificate/pkcs10enroll" --data @"$tmp/req.json"
}
ocsp_status() {
  openssl ocsp -issuer certs/issuing-ca.pem -cert "$tmp/cert.pem" -url "$ocsp" -CAfile certs/root-ca.pem \
    -verify_other certs/issuing-ca.pem -no_nonce 2>&1 | grep -oE ': (good|revoked|unknown)' | head -1
}

# One user, one subject DN, several certificates. EJBCA ties a subject DN to a
# single username, so the username has to stay the same across requests.
for type in USER_AUTHENTICATION EMAIL_SIGNING DOCUMENT_SIGNING CODE_SIGNING SERVER_AUTHENTICATION; do
  code=$(enrol "RA_$type" RA_END_ENTITY RA-Issuing-CA "/C=IN/O=Company/OU=IT/CN=RA Smoke Test/emailAddress=smoke@example.com")
  [ "$code" = 201 ] || fail "enrol $type: HTTP $code $(cat "$tmp/resp.json")"
  { echo "-----BEGIN CERTIFICATE-----"; json certificate < "$tmp/resp.json" | fold -w 64; echo; echo "-----END CERTIFICATE-----"; } > "$tmp/cert.pem"
  openssl verify -CAfile certs/root-ca.pem -untrusted certs/issuing-ca.pem "$tmp/cert.pem" >/dev/null || fail "$type chain"
  ok "enrol $type, chain verifies"
done

serial=$(openssl x509 -in "$tmp/cert.pem" -noout -serial | cut -d= -f2)
issuer=$(openssl x509 -in certs/issuing-ca.pem -noout -subject -nameopt RFC2253 | sed 's/^subject=//; s/ /%20/g; s/,/%2C/g; s/=/%3D/g')
[ "$(ocsp_status)" = ": good" ] || fail "OCSP is not good after issuance"
ok "OCSP good"
code=$(api -o "$tmp/resp.json" -w '%{http_code}' -X PUT "$base/certificate/$issuer/$serial/revoke?reason=SUPERSEDED")
[ "$code" = 200 ] || fail "revoke: HTTP $code $(cat "$tmp/resp.json")"
[ "$(ocsp_status)" = ": revoked" ] || fail "OCSP is not revoked after revocation"
ok "revoke, OCSP revoked"

code=$(enrol ENDUSER EMPTY ManagementCA "/CN=SuperAdmin")
[ "$code" != 201 ] || fail "the RA client could enrol on ManagementCA"
ok "RA client cannot enrol on ManagementCA (HTTP $code)"
code=$(curl -s --noproxy '*' --cacert certs/management-ca.pem -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' \
  -X POST "$base/certificate/pkcs10enroll" --data @"$tmp/req.json" || true)
[ "$code" != 201 ] || fail "enrolment works without a client certificate"
ok "no enrolment without a client certificate (HTTP $code)"
echo "All checks passed"
