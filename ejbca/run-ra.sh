#!/usr/bin/env bash
# Runs the Spring Boot RA on http://localhost:8080 against the lab from start-local.sh.
set -euo pipefail
cd "$(dirname "$0")"
[ -s credentials/ra-app.password ] || { echo "ERROR: run ./start-local.sh first" >&2; exit 1; }
value() { sed -n "s/^$1=//p" .env; }

RA_DB_PASSWORD=$(value RA_DB_PASSWORD)
AD_SERVICE_PASSWORD=$(value AD_SERVICE_PASSWORD)
JWT_SECRET=$(value JWT_SECRET)
EJBCA_CLIENT_KEYSTORE_PASSWORD=$(cat credentials/ra-app.password)
export RA_DB_PASSWORD AD_SERVICE_PASSWORD JWT_SECRET EJBCA_CLIENT_KEYSTORE_PASSWORD
export AD_URL=ldap://localhost:389 AD_BASE_DN=DC=corp,DC=local AD_SERVICE_USERNAME=svc-ra@corp.local

cd ..
exec bash ./mvnw spring-boot:run -Dspring-boot.run.main-class=com.company.ra.RAWebApplication
