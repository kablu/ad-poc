#!/usr/bin/env bash
# Starts everything the Spring Boot RA needs on this computer: EJBCA, PostgreSQL and a
# Samba Active Directory with test users. Then start the RA with ./run-ra.sh.
# Safe to run again. The first run takes about 5 minutes plus the image downloads.
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")"

die() { echo "ERROR: $*" >&2; exit 1; }
wait_for() { # description command...
  local what=$1 i; shift
  echo "Waiting for $what ..."
  for ((i = 0; i < 100; i++)); do "$@" >/dev/null 2>&1 && return; sleep 3; done
  die "$what did not start, see: docker compose --profile ra logs"
}
docker info >/dev/null 2>&1 || die "Docker is not running, start Docker Desktop first"
command -v curl >/dev/null || die "curl is missing"
command -v openssl >/dev/null || die "openssl is missing (on Windows use Git Bash)"

touch .env; chmod 600 .env
set_default() { grep -q "^$1=" .env || echo "$1=$2" >> .env; }
[ -z "$(tail -c1 .env)" ] || echo >> .env
set_default DB_ROOT_PASSWORD "$(openssl rand -hex 16)"
set_default DB_PASSWORD "$(openssl rand -hex 16)"
set_default EJBCA_TAG 9.6.3
set_default RA_DB_PASSWORD "$(openssl rand -hex 16)"
set_default AD_ADMIN_PASSWORD "Ad-$(openssl rand -hex 12)"
set_default AD_SERVICE_PASSWORD "Svc-$(openssl rand -hex 12)"
set_default JWT_SECRET "$(openssl rand -hex 32)"

docker compose --profile ra up -d
mkdir -p credentials; chmod 700 credentials

ejbca_log() { docker compose logs --no-log-prefix ejbca 2>/dev/null; }
# The log line marks the end of the first-time setup, the health check a running server.
ejbca_ready() {
  ejbca_log | grep "Health check now reports" >/dev/null \
    && curl -sf -m 5 http://localhost:9080/ejbca/publicweb/healthcheck/ejbcahealth | grep ALLOK
}
wait_for EJBCA ejbca_ready
sleep 3
password=$(ejbca_log | sed -n 's/.*Password: *\([^ ]*\) .*/\1/p' | tail -1)
if [ -n "$password" ]; then echo "$password" > credentials/superadmin.password; fi

cas=$(./setup-lab.sh cas); echo "$cas"
./setup-lab.sh ra-app
# EJBCA answers OCSP for a new CA only after its cache is refreshed.
if grep -q "CA created" <<<"$cas"; then docker compose restart ejbca >/dev/null 2>&1; fi

samba() { docker exec ra-lab-ad samba-tool "$@"; }
wait_for "Active Directory" docker exec ra-lab-ad samba-tool domain info 127.0.0.1
add_user() { # name password [group]
  if ! samba user show "$1" >/dev/null 2>&1; then
    samba user create "$1" "$2" --mail-address="$1@corp.local" >/dev/null
  fi
  if [ -n "${3:-}" ]; then
    samba group show "$3" >/dev/null 2>&1 || samba group add "$3" >/dev/null
    samba group listmembers "$3" | tr -d '\r' | grep -x "$1" >/dev/null || samba group addmembers "$3" "$1" >/dev/null
  fi
}
add_user svc-ra "$(sed -n 's/^AD_SERVICE_PASSWORD=//p' .env)"
for entry in alice: officer1:PKI-RA-Officers officer2:PKI-RA-Officers auditor1:PKI-Auditors; do
  user=${entry%%:*}
  [ -s "credentials/ad-$user.password" ] || echo "Lab-$(openssl rand -hex 8)" > "credentials/ad-$user.password"
  add_user "$user" "$(cat "credentials/ad-$user.password")" "${entry#*:}"
  echo "AD user: $user"
done
chmod 600 credentials/*
wait_for "EJBCA again" ejbca_ready
echo
echo "Ready. Passwords are in ejbca/credentials/. Now run: ./run-ra.sh"
