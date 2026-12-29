#!/usr/bin/env bash
# Starts EJBCA CE and configures it as the CA behind the RA web application.
# Safe to run again: anything that already exists is left alone.
set -euo pipefail

cd "$(dirname "$0")"
CERTS=certs
ENV_FILE=.env

ROOT_CA=RA-Root-CA
ISSUING_CA=RA-Issuing-CA
ROOT_DN="CN=RA Root CA,O=Company,C=IN"
ISSUING_DN="CN=RA Issuing CA,O=Company,C=IN"
EE_PROFILE=RA_END_ENTITY
RA_ROLE=RA-Web-Service
RA_CLIENT=ra-web-client

step() { printf '\n==> %s\n' "$*"; }
die() { echo "ERROR: $*" >&2; exit 1; }
for tool in docker openssl curl; do command -v "$tool" >/dev/null || die "$tool is required"; done
docker compose version >/dev/null 2>&1 || die "Docker Compose v2 is required"

umask 077
mkdir -p "$CERTS"
if [ ! -f "$ENV_FILE" ]; then
  step "Creating ejbca/.env with random passwords"
  rnd() { openssl rand -hex 16; }
  cat > "$ENV_FILE" <<ENV
EJBCA_HOSTNAME=${EJBCA_HOSTNAME:-localhost}
EJBCA_BIND_ADDRESS=${EJBCA_BIND_ADDRESS:-127.0.0.1}
EJBCA_HTTP_PORT=${EJBCA_HTTP_PORT:-8081}
EJBCA_HTTPS_PORT=${EJBCA_HTTPS_PORT:-8443}
EJBCA_DB_ROOT_PASSWORD=$(rnd)
EJBCA_DB_PASSWORD=$(rnd)
EJBCA_CA_TOKEN_PASSWORD=$(rnd)
EJBCA_SUPERADMIN_P12_PASSWORD=$(rnd)
# Read by the RA web application (application.yml)
EJBCA_CLIENT_P12_PASSWORD=$(rnd)
ENV
fi
set -a; . "./$ENV_FILE"; set +a

compose() { docker compose --env-file "$ENV_FILE" -f ../docker-compose-ejbca.yml "$@"; }
in_ejbca() { compose exec -T ejbca "$@"; }

# Runs an EJBCA CLI command, strips the log prefix and stops on failure.
cli() {
  local out
  if ! out=$(in_ejbca /opt/keyfactor/bin/ejbca.sh "$@" </dev/null 2>&1); then
    echo "$out" >&2
    die "ejbca.sh $1 $2 failed"
  fi
  sed -E 's/^[0-9-]+ [0-9:,+]+ +[A-Z]+ +\[[^]]*\] \([^)]*\) ?//' <<<"$out"
}
ca_exists() { grep -qx "CA Name: $1" <<<"$(cli ca listcas)"; }
ca_id() { awk -v n="CA Name: $1" '$0==n{f=1} f&&/ Id: /{print $2; exit}' <<<"$(cli ca listcas)"; }

step "Starting MariaDB and EJBCA (the first start takes about a minute)"
compose up -d --wait

step "CA hierarchy: $ROOT_CA -> $ISSUING_CA"
if ! ca_exists "$ROOT_CA"; then
  cli ca init --caname "$ROOT_CA" --dn "$ROOT_DN" --tokenType soft --tokenPass "$EJBCA_CA_TOKEN_PASSWORD" \
    --keytype RSA --keyspec 4096 -v 7300 --policy null -s SHA256WithRSA -type x509 >/dev/null
fi
if ! ca_exists "$ISSUING_CA"; then
  cli ca init --caname "$ISSUING_CA" --dn "$ISSUING_DN" --tokenType soft --tokenPass "$EJBCA_CA_TOKEN_PASSWORD" \
    --keytype RSA --keyspec 4096 -v 3650 --policy null -s SHA256WithRSA -type x509 \
    --signedby "$(ca_id "$ROOT_CA")" >/dev/null
fi
ISSUING_ID=$(ca_id "$ISSUING_CA")
[ -n "$ISSUING_ID" ] || die "$ISSUING_CA was not created"

configure_profiles() {
  dn_url=$(sed 's/ /%20/g; s/=/%3D/g; s/,/%2C/g' <<<"$ISSUING_DN")
  public_url="http://${EJBCA_HOSTNAME}:${EJBCA_HTTP_PORT}"
  in_ejbca mkdir -p /tmp/ra-profiles
  for f in profiles/*.xml; do
    sed "s|@CA_ID@|$ISSUING_ID|g; s|@PUBLIC_URL@|$public_url|g; s|@CA_DN_URL@|$dn_url|g" "$f" |
      in_ejbca sh -c "cat > /tmp/ra-profiles/$(basename "$f")"
  done
  # The CLI reports profiles that already exist as errors; those are fine on a rerun.
  local out
  out=$(in_ejbca /opt/keyfactor/bin/ejbca.sh ca importprofiles -d /tmp/ra-profiles </dev/null 2>&1) || true
  if grep -v 'already exist in database' <<<"$out" | grep -E 'ERROR|Exception' >&2; then
    die "importing the profiles failed"
  fi
  if ! grep -qE "profile '$EE_PROFILE'.* (to|in) database" <<<"$out"; then
    die "$EE_PROFILE was not imported: $out"
  fi
}

# Only what the RA web application needs: enrol and revoke on one CA and one profile.
configure_role() {
  if ! grep -q "'$RA_ROLE'" <<<"$(cli roles listroles)"; then
    cli roles addrole --role "$RA_ROLE" >/dev/null
  fi
  for rule in /administrator/ "/ca/$ISSUING_CA/" \
    /ca_functionality/create_certificate/ /ca_functionality/view_certificate/ /ca_functionality/use_username/ \
    /ra_functionality/create_end_entity/ /ra_functionality/edit_end_entity/ \
    /ra_functionality/view_end_entity/ /ra_functionality/revoke_end_entity/ \
    "/endentityprofilesrules/$EE_PROFILE/"; do
    cli roles changerule --name "$RA_ROLE" --rule "$rule" --state ACCEPT >/dev/null
  done
  if ! grep -q "\"$RA_CLIENT\"" <<<"$(cli roles listadmins --role "$RA_ROLE")"; then
    cli roles addrolemember --role "$RA_ROLE" --caname ManagementCA \
      --with CertificateAuthenticationToken:WITH_COMMONNAME --value "$RA_CLIENT" >/dev/null
  fi
}

# issue_p12 <username> <password>: writes certs/<username>.p12
issue_p12() {
  local user=$1 pass=$2
  [ -s "$CERTS/$user.p12" ] && return
  if ! grep -q 'Username: ' <<<"$(cli ra findendentity --username "$user" 2>/dev/null)"; then
    cli ra addendentity --username "$user" --dn "CN=$user" --caname ManagementCA --type 1 --token P12 \
      --password "$pass" >/dev/null
  fi
  cli ra setendentitystatus --username "$user" -S 10 >/dev/null
  cli ra setclearpwd --username "$user" --password "$pass" >/dev/null
  cli batch --username "$user" --keyalg RSA --keyspec 3072 -dir /tmp/ >/dev/null
  in_ejbca sh -c "cat /tmp/$user.p12 && rm /tmp/$user.p12" > "$CERTS/$user.p12.tmp"
  [ -s "$CERTS/$user.p12.tmp" ] || die "no certificate was issued for $user"
  mv "$CERTS/$user.p12.tmp" "$CERTS/$user.p12"
}

configure_crl_updates() {
  if ! grep -q RA-CRL-Update <<<"$(cli service list)"; then
    cli service create RA-CRL-Update "workerClassPath=org.ejbca.core.model.services.workers.CRLUpdateWorker worker.caidstocheck=1 intervalClassPath=org.ejbca.core.model.services.intervals.PeriodicalInterval interval.periodical.unit=MINUTES interval.periodical.value=5 actionClassPath=org.ejbca.core.model.services.actions.NoAction active=true" >/dev/null
  fi
}

export_ca() { in_ejbca sh -c "/opt/keyfactor/bin/ejbca.sh ca getcacert --caname $1 -f /tmp/$2 >/dev/null && cat /tmp/$2 && rm /tmp/$2" </dev/null > "$CERTS/$2"; }
export_cas() {
  export_ca ManagementCA management-ca.pem
  export_ca "$ROOT_CA" root-ca.pem
  export_ca "$ISSUING_CA" issuing-ca.pem
}

step "Profiles, REST API, role $RA_ROLE, client certificates, CRL updates"
# Every CLI call takes about two seconds, so independent parts run side by side.
pids=()
configure_profiles & pids+=($!)
{ cli config protocols enable --name "REST Certificate Management"; configure_crl_updates; } & pids+=($!)
configure_role & pids+=($!)
issue_p12 superadmin "$EJBCA_SUPERADMIN_P12_PASSWORD" & pids+=($!)
issue_p12 "$RA_CLIENT" "$EJBCA_CLIENT_P12_PASSWORD" & pids+=($!)
export_cas & pids+=($!)
failed=0
for pid in "${pids[@]}"; do wait "$pid" || failed=1; done
[ "$failed" = 0 ] || die "setup is incomplete, see the errors above; it is safe to run again"

# OCSP otherwise only notices the new CAs at its next 5 minute refresh. This
# servlet answers to localhost only.
in_ejbca curl -sf -o /dev/null 'http://localhost:8080/ejbca/clearcache/?command=clearcaches'

cat <<DONE

EJBCA is ready.
  Admin UI : https://${EJBCA_HOSTNAME}:${EJBCA_HTTPS_PORT}/ejbca/adminweb/
  RA UI    : https://${EJBCA_HOSTNAME}:${EJBCA_HTTPS_PORT}/ejbca/ra/
  Browser  : import ejbca/certs/superadmin.p12 (password: EJBCA_SUPERADMIN_P12_PASSWORD in ejbca/.env)
  Next     : ./ejbca/smoke-test.sh
DONE
