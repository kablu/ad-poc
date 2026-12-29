# EJBCA CA + RA Setup

`ejbca/setup.sh` starts EJBCA Community Edition in Docker and configures it as the
Certificate Authority behind the RA web application.

## Run it

Needs Docker with Compose v2, `openssl` and `curl` (on Windows, use WSL2).

```bash
./ejbca/setup.sh
```

```bash
./ejbca/smoke-test.sh
```

The smoke test enrols one certificate of each type, checks the chain and OCSP, revokes one
certificate, and confirms that the RA client cannot use any other CA. Both scripts can be
run again at any time.

## What you get

```
RA web app (Spring Boot, :8080)
   │  REST + client certificate "ra-web-client"
   ▼
EJBCA (:8443 HTTPS, :8081 HTTP) ── MariaDB
   ├─ ManagementCA    admin, RA client and server TLS certificates only
   └─ RA-Root-CA      RSA 4096, 20 years
       └─ RA-Issuing-CA   RSA 4096, 10 years, issues all end entity certificates
```

| Item | Value |
|---|---|
| Admin UI | https://localhost:8443/ejbca/adminweb/ |
| EJBCA's own RA UI | https://localhost:8443/ejbca/ra/ |
| End entity profile | `RA_END_ENTITY` |
| Role of the RA web app | `RA-Web-Service`: enrol, view and revoke, on `RA-Issuing-CA` only |
| CRL | checked every 5 minutes, renewed when close to expiry |

| Certificate type in the RA app | EJBCA certificate profile | Validity |
|---|---|---|
| `USER_AUTHENTICATION` | `RA_USER_AUTHENTICATION` | 365 days |
| `EMAIL_SIGNING` | `RA_EMAIL_SIGNING` | 365 days |
| `DOCUMENT_SIGNING` | `RA_DOCUMENT_SIGNING` | 365 days |
| `CODE_SIGNING` | `RA_CODE_SIGNING` | 365 days |
| `SERVER_AUTHENTICATION` | `RA_SERVER_AUTHENTICATION` | 199 days |

## Open the Admin UI

1. Import `ejbca/certs/superadmin.p12` into your browser. The password is
   `EJBCA_SUPERADMIN_P12_PASSWORD` in `ejbca/.env`.
2. Trust `ejbca/certs/management-ca.pem` as a certificate authority.
3. Restart the browser, open the Admin UI and choose the SuperAdmin certificate.

`ejbca/.env` and `ejbca/certs/` hold passwords and private keys. Git ignores them; keep them private.

## RA web application

`application.yml` (`ca.ejbca.*`) already points to this setup. Start the application from the
repository root, because the paths to `ejbca/.env` and `ejbca/certs/` are relative to it.

EJBCA ties each subject DN to one username, so the application enrols with the AD username. Two
users cannot get certificates with the same subject DN.

## Approve or reject requests

Requests that are not auto-approved wait in `PENDING`. An `RA_OFFICER` or `RA_ADMIN` decides on
them with their login token:

| Call | Body |
|---|---|
| `GET /api/v1/certificates/requests?status=PENDING` | |
| `POST /api/v1/certificates/requests/{requestId}/approve` | optional `{"comments": "..."}` |
| `POST /api/v1/certificates/requests/{requestId}/reject` | `{"reason": "..."}` |

Approving issues the certificate right away. Other results:

| Status | Meaning |
|---|---|
| 403 | Wrong role, or the approver submitted the request |
| 409 | The request was already decided |
| 502 | EJBCA did not issue the certificate; the request is `PENDING` again, so approve it again later |

## Change host or ports

Set these on the first run; they are saved in `ejbca/.env`. The hostname goes into the server
certificate and into the CRL and OCSP URLs of issued certificates.

```bash
EJBCA_HOSTNAME=pki.example.com EJBCA_BIND_ADDRESS=0.0.0.0 ./ejbca/setup.sh
```

## Stop and start

```bash
docker compose --env-file ejbca/.env -f docker-compose-ejbca.yml stop
```

```bash
docker compose --env-file ejbca/.env -f docker-compose-ejbca.yml up -d
```

## Before production

CA keys are software keys in the database, and the root CA is online on the same server. For
production, keep the root offline, put CA keys in an HSM, and back up the database.
