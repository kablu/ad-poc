#!/usr/bin/env bash
# Sets up the running EJBCA container for the lab.
#   ./setup-lab.sh cas     Root CA, Issuing CA, REST certificate API
#   ./setup-lab.sh roles   RA roles and users (after the profiles in README.md exist)
#   ./setup-lab.sh ra-app  Profiles, role and client certificate for the Spring Boot RA
# Safe to run again: anything that already exists is skipped. Takes 1-2 minutes.
set -euo pipefail

CONTAINER=${CONTAINER:-ejbca}
MGMT_CA=ManagementCA
ROOT_CA="Corp Root CA"
ISSUING_CA="Corp Issuing CA"
EE_PROFILE="TLS-Server-EE"
# Git Bash on Windows: do not rewrite container paths, and use C:/... for local ones.
export MSYS_NO_PATHCONV=1
HERE="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
OUT="$HERE/credentials"

# The EJBCA CLI can report an error in its output, so callers check the result.
ejbca() { docker exec "$CONTAINER" /opt/keyfactor/bin/ejbca.sh "$@" 2>&1 | grep -v 'cesecore.audit' || true; }
die() { echo "ERROR: $*" >&2; exit 1; }

ca_exists() { ejbca ca listcas | grep "CA Name: $1\$" >/dev/null; }
ca_id() { ejbca ca info --caname "$1" | sed -n 's/.*(main) CA ID: *//p' | head -1; }

create_ca() { # name keyspec days [signer-id]
  if ca_exists "$1"; then echo "CA exists:   $1"; return; fi
  local extra=() log
  if [ -n "${4:-}" ]; then extra=(--signedby "$4"); fi
  log=$(ejbca ca init --caname "$1" --dn "CN=$1,O=Corp Lab,C=IN" \
    --tokenName "$1 Token" --tokenType soft --tokenPass null \
    --keyspec "$2" --keytype RSA -s SHA256WithRSA -v "$3" --policy null "${extra[@]}")
  ca_exists "$1" || die "could not create $1: $log"
  echo "CA created:  $1"
}

create_role() { # role member-cn rule...
  local role=$1 cn=$2 rule log; shift 2
  if ejbca roles listroles | grep "'$role'" >/dev/null; then echo "Role exists: $role"; return; fi
  ejbca roles addrole --role "$role" >/dev/null
  for rule in "$@"; do
    ejbca roles changerule --name "$role" --rule "$rule" --state ACCEPT >/dev/null
  done
  log=$(ejbca roles listrules --role "$role")
  for rule in "$@"; do grep -F "$rule" <<<"$log" >/dev/null || die "rule $rule was not set on $role"; done
  ejbca roles addrolemember --role "$role" --caname "$MGMT_CA" \
    --with CertificateAuthenticationToken:WITH_COMMONNAME --value "$cn" >/dev/null
  ejbca roles listadmins --role "$role" | grep "$cn" >/dev/null || die "could not add $cn to $role"
  echo "Role created: $role (member: $cn)"
}

create_user() { # cn -> credentials/<cn>.p12 and <cn>.password
  if [ -s "$OUT/$1.p12" ]; then echo "User exists: $1"; return; fi
  local pass; pass=$(openssl rand -hex 12)
  ejbca ra delendentity --username "$1" -force >/dev/null
  ejbca ra addendentity --username "$1" --dn "CN=$1,O=Corp Lab" --caname "$MGMT_CA" \
    --type 1 --token P12 --password "$pass" >/dev/null
  ejbca ra setclearpwd "$1" "$pass" >/dev/null
  ejbca batch --username "$1" -dir /tmp/lab-p12 >/dev/null
  docker cp -q "$CONTAINER:/tmp/lab-p12/$1.p12" "$OUT/$1.p12" || die "no certificate for $1"
  docker exec "$CONTAINER" rm -f "/tmp/lab-p12/$1.p12"
  (umask 077; echo "$pass" > "$OUT/$1.password")
  chmod 600 "$OUT/$1.p12"
  echo "User created: $1"
}

setup_cas() {
  create_ca "$ROOT_CA" 4096 3650
  local root_id; root_id=$(ca_id "$ROOT_CA")
  [ -n "$root_id" ] || die "could not read the ID of $ROOT_CA"
  create_ca "$ISSUING_CA" 3072 1825 "$root_id"
  ejbca config protocols enable --name "REST Certificate Management" | grep -i enabled >/dev/null \
    || die "could not enable the REST certificate API"
  echo "REST certificate API enabled"
}

setup_roles() {
  # Rules name one end entity profile on purpose. Access to all of them would include
  # the built-in EMPTY profile, which issues certificates without any approval.
  local ca="/ca/$ISSUING_CA/" ee="/endentityprofilesrules/$EE_PROFILE" user
  ejbca roles changerule --help | grep "$ee/" >/dev/null \
    || die "end entity profile $EE_PROFILE not found, create it first (README.md, step 4)"

  create_role "RA Officer" ra-officer /administrator/ "$ca" \
    /ca_functionality/view_certificate/ /ra_functionality/view_end_entity/ \
    /ra_functionality/approve_end_entity/ /ra_functionality/revoke_end_entity/ \
    /ra_functionality/view_approvals/ \
    "$ee/view_end_entity/" "$ee/approve_end_entity/" "$ee/revoke_end_entity/"
  create_role "RA Operator" ra-operator /administrator/ "$ca" \
    /ca_functionality/create_certificate/ /ca_functionality/view_certificate/ \
    /ca_functionality/use_approval_request_id/ \
    /ra_functionality/create_end_entity/ /ra_functionality/view_end_entity/ \
    "$ee/view_end_entity/" "$ee/create_end_entity/"
  create_role "RA Auditor" ra-auditor /administrator/ "$ca" \
    /ca_functionality/view_certificate/ /ca_functionality/view_ca/ \
    /ra_functionality/view_end_entity/ /secureaudit/auditor/select/ "$ee/view_end_entity/"

  mkdir -p "$OUT"; chmod 700 "$OUT"
  for user in ra-officer ra-operator ra-auditor; do create_user "$user"; done
  echo "Certificates and passwords are in $OUT"
}

setup_ra_app() {
  ca_exists "$ISSUING_CA" || die "run './setup-lab.sh cas' first"
  local ee="/endentityprofilesrules/RA-User-Auth-EE" dir log
  if ! ejbca roles changerule --help | grep "$ee/" >/dev/null; then
    dir=$(docker exec "$CONTAINER" mktemp -d)
    docker cp -q "$HERE/profiles/." "$CONTAINER:$dir"
    log=$(ejbca ca importprofiles -d "$dir")
    ejbca roles changerule --help | grep "$ee/" >/dev/null || die "could not import the profiles: $log"
    echo "Profiles imported: RA-User-Auth, RA-User-Auth-EE"
  fi

  # This role issues without an EJBCA approval, because the RA application does the approval.
  create_role "RA Application" ra-app /administrator/ "/ca/$ISSUING_CA/" \
    /ca_functionality/create_certificate/ /ca_functionality/view_certificate/ \
    /ra_functionality/create_end_entity/ /ra_functionality/edit_end_entity/ \
    /ra_functionality/view_end_entity/ /ra_functionality/revoke_end_entity/ \
    "$ee/create_end_entity/" "$ee/edit_end_entity/" "$ee/view_end_entity/" "$ee/revoke_end_entity/"

  mkdir -p "$OUT"; chmod 700 "$OUT"
  create_user ra-app
  ejbca ca getcacert --caname "$MGMT_CA" -f /tmp/management-ca.pem >/dev/null
  docker cp -q "$CONTAINER:/tmp/management-ca.pem" "$OUT/management-ca.pem" || die "could not read the $MGMT_CA certificate"
  echo "RA application certificate and password are in $OUT"
}

[ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null)" = true ] || die "container '$CONTAINER' is not running"
ca_exists "$MGMT_CA" || die "EJBCA is still starting, try again in a minute"

case "${1:-}" in
  cas) setup_cas ;;
  roles) setup_roles ;;
  ra-app) setup_ra_app ;;
  *) echo "Usage: $0 cas|roles|ra-app" >&2; exit 2 ;;
esac
